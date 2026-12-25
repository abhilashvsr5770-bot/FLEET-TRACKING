package com.fleettracking.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors

data class LiveTrackingState(
    val isTracking: Boolean = false,
    val tipperNo: String = "",
    val contractName: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val speedKmh: Double = 0.0,
    val avgSpeedKmh: Double = 0.0,
    val movingAvgSpeedKmh: Double = 0.0,
    val distanceKm: Double = 0.0,
    val idleSeconds: Long = 0L,
    val currentIdleStopSeconds: Long = 0L,
    val accuracyM: Float = 0f,
    val outsideGeofence: Boolean = false,
    val shiftEndsAtMs: Long = 0L,
    val traccarStatus: String = "Off",
    val pointsCount: Int = 0
)

class LocationTrackingService : Service() {

    companion object {
        const val ACTION_START = "com.fleettracking.app.START"
        const val ACTION_STOP = "com.fleettracking.app.STOP"
        const val EXTRA_TIPPER = "tipper"
        const val EXTRA_CONTRACT = "contract"
        const val EXTRA_SHIFT_HOURS = "shift_hours"

        private const val CH_TRACK = "fleet_track_channel"
        private const val CH_ALERT = "fleet_alert_channel"
        private const val NOTIF_TRACK_ID = 1001
        private const val NOTIF_IDLE_ID = 2001
        private const val NOTIF_GEO_ID = 2002

        @Volatile
        var liveState = LiveTrackingState()

        @Volatile
        var livePoints: MutableList<TrackPoint> = mutableListOf()

        var onStateUpdated: ((LiveTrackingState) -> Unit)? = null
        var onTripSaved: ((TripRecord) -> Unit)? = null
    }

    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var prefs: AppPrefs
    private var wakeLock: PowerManager.WakeLock? = null
    private val networkExec = Executors.newSingleThreadExecutor()

    private var tripId = ""
    private var tipperNo = ""
    private var contractName = ""
    private var startTimeMs = 0L
    private var shiftEndsAtMs = 0L
    private var lastLocation: Location? = null
    private var lastTimestampMs = 0L
    private var totalDistanceM = 0.0
    private var totalIdleMs = 0L
    private var totalMovingMs = 0L
    private var currentIdleStartMs = 0L
    private var maxSpeedKmh = 0.0
    private var idleAlertFired = false
    private var lastGeoAlertMs = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (loc in result.locations) {
                handleLocation(loc)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        prefs = AppPrefs(this)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTripAndSave()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                if (!liveState.isTracking) {
                    tipperNo = intent?.getStringExtra(EXTRA_TIPPER) ?: prefs.tipperNo
                    contractName = intent?.getStringExtra(EXTRA_CONTRACT) ?: prefs.contractName
                    val hours = intent?.getIntExtra(EXTRA_SHIFT_HOURS, 0) ?: 0
                    startTrip(hours)
                }
            }
        }
        return START_STICKY
    }

    private fun startTrip(shiftHours: Int) {
        startTimeMs = System.currentTimeMillis()
        tripId = "trip_$startTimeMs"
        shiftEndsAtMs = if (shiftHours > 0) startTimeMs + shiftHours * 3600_000L else 0L
        lastLocation = null
        lastTimestampMs = 0L
        totalDistanceM = 0.0
        totalIdleMs = 0L
        totalMovingMs = 0L
        currentIdleStartMs = 0L
        maxSpeedKmh = 0.0
        idleAlertFired = false
        lastGeoAlertMs = 0L
        livePoints = mutableListOf()

        acquireWakeLock()
        val notif = buildTrackingNotification("Waiting for GPS…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_TRACK_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_TRACK_ID, notif)
        }
        requestLocationUpdates()
        liveState = LiveTrackingState(
            isTracking = true,
            tipperNo = tipperNo,
            contractName = contractName,
            shiftEndsAtMs = shiftEndsAtMs,
            traccarStatus = if (prefs.traccarServerUrl.isNotBlank()) "Connecting" else "Off"
        )
        onStateUpdated?.invoke(liveState)
    }

    @SuppressLint("MissingPermission")
    private fun requestLocationUpdates() {
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 3000L)
            .setMinUpdateIntervalMillis(2000L)
            .build()
        runCatching {
            fusedClient.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
        }
    }

    private fun handleLocation(loc: Location) {
        val now = System.currentTimeMillis()

        // Auto-stop when 16-18h driver shift expires
        if (shiftEndsAtMs > 0 && now >= shiftEndsAtMs) {
            stopTripAndSave()
            stopSelf()
            return
        }

        val speedKmh = if (loc.hasSpeed()) (loc.speed * 3.6) else 0.0
        val isIdle = speedKmh < prefs.idleSpeedThresholdKmh
        if (speedKmh > maxSpeedKmh) maxSpeedKmh = speedKmh

        val prevLoc = lastLocation
        if (prevLoc != null && lastTimestampMs > 0) {
            val dtMs = (now - lastTimestampMs).coerceAtLeast(0L)
            val dM = prevLoc.distanceTo(loc).toDouble()
            if (dM >= 2.0 && loc.accuracy <= 60f) {
                totalDistanceM += dM
            }
            if (isIdle) totalIdleMs += dtMs else totalMovingMs += dtMs
        }

        // Track continuous idle stop for > 5 min alert
        var currentIdleStopSec = 0L
        if (isIdle) {
            if (currentIdleStartMs == 0L) currentIdleStartMs = now
            currentIdleStopSec = (now - currentIdleStartMs) / 1000L
            if (!idleAlertFired && currentIdleStopSec >= prefs.idleAlertMinutes * 60L) {
                idleAlertFired = true
                fireAlert(
                    NOTIF_IDLE_ID,
                    "Idle Alert: $tipperNo",
                    "Tipper idle for more than ${prefs.idleAlertMinutes} min at ${String.format(Locale.US, "%.5f", loc.latitude)}, ${String.format(Locale.US, "%.5f", loc.longitude)}"
                )
            }
        } else {
            currentIdleStartMs = 0L
            idleAlertFired = false
        }

        // Geofence check (up to 4 km)
        var outsideGeo = false
        if (prefs.geofenceEnabled && prefs.geofenceLat != 0.0 && prefs.geofenceLon != 0.0) {
            val dist = FloatArray(1)
            Location.distanceBetween(
                prefs.geofenceLat, prefs.geofenceLon,
                loc.latitude, loc.longitude,
                dist
            )
            outsideGeo = dist[0] > prefs.geofenceRadiusMeters
            if (outsideGeo && (now - lastGeoAlertMs > 60_000L)) {
                lastGeoAlertMs = now
                fireAlert(
                    NOTIF_GEO_ID,
                    "Geofence Alert: $tipperNo",
                    "Tipper left ${String.format(Locale.US, "%.2f", prefs.geofenceRadiusMeters / 1000.0)} km zone (${String.format(Locale.US, "%.2f", dist[0] / 1000.0)} km away)"
                )
            }
        }

        val pt = TrackPoint(
            timestampMs = now,
            lat = loc.latitude,
            lon = loc.longitude,
            altitude = loc.altitude,
            speedKmh = speedKmh,
            bearing = loc.bearing,
            accuracyM = loc.accuracy,
            isIdle = isIdle
        )
        livePoints.add(pt)
        lastLocation = loc
        lastTimestampMs = now

        val totalHours = ((now - startTimeMs) / 3600_000.0).coerceAtLeast(1.0 / 3600.0)
        val movingHours = (totalMovingMs / 3600_000.0).coerceAtLeast(1.0 / 3600.0)
        val distKm = totalDistanceM / 1000.0
        val avgKmh = distKm / totalHours
        val movAvgKmh = if (totalMovingMs > 5000L) distKm / movingHours else 0.0

        val traccarUrl = prefs.traccarServerUrl
        if (traccarUrl.isNotBlank()) {
            sendToTraccar(traccarUrl, loc, isIdle)
        }

        liveState = LiveTrackingState(
            isTracking = true,
            tipperNo = tipperNo,
            contractName = contractName,
            lat = loc.latitude,
            lon = loc.longitude,
            speedKmh = speedKmh,
            avgSpeedKmh = avgKmh,
            movingAvgSpeedKmh = movAvgKmh,
            distanceKm = distKm,
            idleSeconds = totalIdleMs / 1000L,
            currentIdleStopSeconds = currentIdleStopSec,
            accuracyM = loc.accuracy,
            outsideGeofence = outsideGeo,
            shiftEndsAtMs = shiftEndsAtMs,
            traccarStatus = if (traccarUrl.isBlank()) "Off" else liveState.traccarStatus,
            pointsCount = livePoints.size
        )
        onStateUpdated?.invoke(liveState)

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val summary = "${String.format(Locale.US, "%.1f", speedKmh)} km/h | ${String.format(Locale.US, "%.2f", distKm)} km | Idle ${formatSec(totalIdleMs / 1000L)}"
        nm.notify(NOTIF_TRACK_ID, buildTrackingNotification(summary))
    }

    private fun sendToTraccar(baseUrl: String, loc: Location, isIdle: Boolean) {
        networkExec.execute {
            runCatching {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val batt = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val deviceId = URLEncoder.encode(tipperNo.ifBlank { "FLEET_DEVICE" }, "UTF-8")
                val knots = loc.speed * 1.943844
                val sep = if (baseUrl.contains("?")) "&" else "?"
                val full = "$baseUrl${sep}id=$deviceId&lat=${loc.latitude}&lon=${loc.longitude}" +
                    "&timestamp=${loc.time / 1000L}&speed=${String.format(Locale.US, "%.2f", knots)}" +
                    "&bearing=${loc.bearing}&altitude=${loc.altitude}&batt=$batt&idle=$isIdle"
                val conn = (URL(full).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                val code = conn.responseCode
                conn.disconnect()
                liveState = liveState.copy(traccarStatus = if (code in 200..299) "Online ($code)" else "HTTP $code")
            }.onFailure {
                liveState = liveState.copy(traccarStatus = "Offline")
            }
        }
    }

    private fun stopTripAndSave() {
        runCatching { fusedClient.removeLocationUpdates(locationCallback) }
        releaseWakeLock()
        val endMs = System.currentTimeMillis()
        if (livePoints.isNotEmpty()) {
            val trip = TripRecord(
                id = tripId,
                tipperNo = tipperNo,
                contractName = contractName,
                startTimeMs = startTimeMs,
                endTimeMs = endMs,
                distanceKm = totalDistanceM / 1000.0,
                idleSeconds = totalIdleMs / 1000L,
                avgSpeedKmh = liveState.avgSpeedKmh,
                movingAvgSpeedKmh = liveState.movingAvgSpeedKmh,
                maxSpeedKmh = maxSpeedKmh,
                points = livePoints.toList()
            )
            TripStorage.saveTrip(this, trip)
            onTripSaved?.invoke(trip)
        }
        liveState = LiveTrackingState(isTracking = false)
        onStateUpdated?.invoke(liveState)
    }

    private fun fireAlert(notifId: Int, title: String, message: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val notif = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(soundUri)
            .setAutoCancel(true)
            .build()
        nm.notify(notifId, notif)

        runCatching {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(700, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(700)
            }
        }
    }

    private fun buildTrackingNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CH_TRACK)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Fleet Tracking: ${tipperNo.ifBlank { "Active" }}")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CH_TRACK, "Live GPS Tracking", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_ALERT, "Idle & Geofence Alerts", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FleetTracking::GpsLock").apply {
            acquire(20 * 60 * 60 * 1000L) // up to 20 hours
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun formatSec(sec: Long): String {
        val m = sec / 60
        val s = sec % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    override fun onDestroy() {
        if (liveState.isTracking) {
            stopTripAndSave()
        }
        networkExec.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
