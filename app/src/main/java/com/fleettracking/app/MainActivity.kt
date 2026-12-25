package com.fleettracking.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.net.URLEncoder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private var mapView: MapView? = null
    private var etTipperNo: EditText? = null
    private var etContractName: EditText? = null
    private var tvStats: TextView? = null
    private var tvStatus: TextView? = null
    private var btnMapType: Button? = null

    private var liveMarker: Marker? = null
    private var liveLine: Polyline? = null
    private var geofenceCircle: Polygon? = null
    private var mapMode = 0
    private var inviteShiftHours = 0
    private var centeredOnce = false

    private val satSource = object : OnlineTileSourceBase(
        "EsriSat", 0, 19, 256, ".jpg",
        arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/")
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            return baseUrl + "${MapTileIndex.getZoom(pMapTileIndex)}/${MapTileIndex.getY(pMapTileIndex)}/${MapTileIndex.getX(pMapTileIndex)}"
        }
    }

    private fun showSafeErrorScreen(msg: String) {
        val tv = TextView(this).apply {
            text = "FLEET TRACKING ERROR (send screenshot to Gemini):\n\n$msg"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0F172A"))
            textSize = 13f
            setPadding(36, 48, 36, 48)
            setTextIsSelectable(true)
        }
        val sv = ScrollView(this).apply { addView(tv) }
        setContentView(sv)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val crashFile = File(filesDir, "last_crash.txt")
        if (crashFile.exists()) {
            val prev = runCatching { crashFile.readText() }.getOrDefault("Unknown")
            crashFile.delete()
            showSafeErrorScreen(prev.take(2000))
            return
        }

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            runCatching { File(filesDir, "last_crash.txt").writeText(throwable.stackTraceToString()) }
            android.os.Process.killProcess(android.os.Process.myPid())
        }

        try {
            val osmConfig = Configuration.getInstance()
            osmConfig.userAgentValue = packageName
            val baseDir = File(filesDir, "osmdroid").apply { mkdirs() }
            val cacheDirOsm = File(cacheDir, "osmdroid/tiles").apply { mkdirs() }
            osmConfig.osmdroidBasePath = baseDir
            osmConfig.osmdroidTileCache = cacheDirOsm
            osmConfig.load(applicationContext, getSharedPreferences("osmdroid", Context.MODE_PRIVATE))

            setContentView(R.layout.activity_main)

            prefs = AppPrefs(this)
            mapView = findViewById(R.id.mapView)
            etTipperNo = findViewById(R.id.etTipperNo)
            etContractName = findViewById(R.id.etContractName)
            tvStats = findViewById(R.id.tvStats)
            tvStatus = findViewById(R.id.tvStatus)
            btnMapType = findViewById(R.id.btnMapType)

            etTipperNo?.setText(prefs.tipperNo)
            etContractName?.setText(prefs.contractName)

            runCatching { setupMap() }.onFailure {
                tvStatus?.text = "Map init warning: ${it.message}"
            }
            handleInviteIntent(intent)
            requestBasicPermissions()

            findViewById<Button>(R.id.btnStartTrip).setOnClickListener { startTripClicked() }
            findViewById<Button>(R.id.btnEndTrip).setOnClickListener { stopTripClicked() }
            findViewById<Button>(R.id.btnReplay).setOnClickListener {
                startActivity(Intent(this, ReplayActivity::class.java))
            }
            findViewById<Button>(R.id.btnSettings).setOnClickListener {
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            findViewById<Button>(R.id.btnOpenGMaps).setOnClickListener { openGoogleMaps() }
            findViewById<Button>(R.id.btnOpenTraccar).setOnClickListener { openTraccarManager() }
            findViewById<Button>(R.id.btnInviteDriver).setOnClickListener { showDriverInviteDialog() }
            findViewById<Button>(R.id.btnExportKml).setOnClickListener { exportLatestKml() }
            btnMapType?.setOnClickListener { cycleMapType() }

            LocationTrackingService.onStateUpdated = { state ->
                runOnUiThread { renderState(state) }
            }
            LocationTrackingService.onTripSaved = { trip ->
                runOnUiThread {
                    Toast.makeText(this, "Saved ${trip.tipperNo} to Documents/FleetTracking", Toast.LENGTH_LONG).show()
                }
            }
        } catch (t: Throwable) {
            showSafeErrorScreen(t.stackTraceToString().take(2000))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleInviteIntent(intent)
    }

    private fun handleInviteIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "fleettrack" && data.host == "invite") {
            val t = data.getQueryParameter("tipper")
            val c = data.getQueryParameter("contract")
            val s = data.getQueryParameter("server")
            val h = data.getQueryParameter("hours")?.toIntOrNull() ?: prefs.defaultShiftHours
            if (!t.isNullOrBlank()) { etTipperNo?.setText(t); prefs.tipperNo = t }
            if (!c.isNullOrBlank()) { etContractName?.setText(c); prefs.contractName = c }
            if (!s.isNullOrBlank()) { prefs.traccarServerUrl = s }
            inviteShiftHours = h.coerceIn(1, 24)
            Toast.makeText(this, "Invite loaded: $inviteShiftHours hr shift. Tap START TRIP.", Toast.LENGTH_LONG).show()
        }
    }

    private fun setupMap() {
        val mv = mapView ?: return
        mv.setTileSource(TileSourceFactory.MAPNIK)
        mv.setMultiTouchControls(true)
        mv.controller.setZoom(15.0)
        mv.controller.setCenter(GeoPoint(15.8, 78.0))
        liveLine = Polyline().apply {
            outlinePaint.color = Color.parseColor("#22C55E")
            outlinePaint.strokeWidth = 8f
        }
        mv.overlays.add(liveLine)
        liveMarker = Marker(mv).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = "Tipper"
        }
        mv.overlays.add(liveMarker)
        drawGeofence()
    }

    private fun cycleMapType() {
        val mv = mapView ?: return
        mapMode = (mapMode + 1) % 3
        when (mapMode) {
            0 -> { mv.setTileSource(TileSourceFactory.MAPNIK); btnMapType?.text = "SAT" }
            1 -> { mv.setTileSource(satSource); btnMapType?.text = "TOPO" }
            2 -> { mv.setTileSource(TileSourceFactory.OpenTopo); btnMapType?.text = "MAP" }
        }
        mv.invalidate()
    }

    private fun drawGeofence() {
        val mv = mapView ?: return
        geofenceCircle?.let { mv.overlays.remove(it) }
        geofenceCircle = null
        if (prefs.geofenceEnabled && prefs.geofenceLat != 0.0 && prefs.geofenceLon != 0.0) {
            val circle = Polygon().apply {
                points = Polygon.pointsAsCircle(
                    GeoPoint(prefs.geofenceLat, prefs.geofenceLon),
                    prefs.geofenceRadiusMeters
                )
                fillPaint.color = Color.argb(40, 56, 189, 248)
                outlinePaint.color = Color.rgb(56, 189, 248)
                outlinePaint.strokeWidth = 4f
            }
            mv.overlays.add(0, circle)
            geofenceCircle = circle
        }
        mv.invalidate()
    }

    private fun startTripClicked() {
        val tipper = etTipperNo?.text?.toString()?.trim().orEmpty()
        val contract = etContractName?.text?.toString()?.trim().orEmpty()
        if (tipper.isBlank()) {
            Toast.makeText(this, "Enter Tipper No. first", Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestBasicPermissions()
            return
        }
        prefs.tipperNo = tipper
        prefs.contractName = contract
        askIgnoreBatteryOptimization()

        val i = Intent(this, LocationTrackingService::class.java).apply {
            action = LocationTrackingService.ACTION_START
            putExtra(LocationTrackingService.EXTRA_TIPPER, tipper)
            putExtra(LocationTrackingService.EXTRA_CONTRACT, contract)
            putExtra(LocationTrackingService.EXTRA_SHIFT_HOURS, inviteShiftHours)
        }
        ContextCompat.startForegroundService(this, i)
        centeredOnce = false
    }

    private fun stopTripClicked() {
        val i = Intent(this, LocationTrackingService::class.java).apply {
            action = LocationTrackingService.ACTION_STOP
        }
        startService(i)
    }

    private fun renderState(s: LiveTrackingState) {
        val idleFmt = String.format(Locale.US, "%02d:%02d", s.idleSeconds / 60, s.idleSeconds % 60)
        tvStats?.text = String.format(
            Locale.US,
            "%s | Spd: %.1f | Avg: %.1f km/h | Dist: %.2f km | Idle: %s",
            if (s.isTracking) "LIVE" else "STOPPED",
            s.speedKmh, s.avgSpeedKmh, s.distanceKm, idleFmt
        )
        val geoText = if (!::prefs.isInitialized || !prefs.geofenceEnabled) "Off" else if (s.outsideGeofence) "OUTSIDE!" else "Inside"
        tvStatus?.text = String.format(
            Locale.US,
            "GPS: ±%.0fm | Geofence: %s | Traccar: %s | Pts: %d",
            s.accuracyM, geoText, s.traccarStatus, s.pointsCount
        )
        val mv = mapView ?: return
        if (s.lat != 0.0 && s.lon != 0.0) {
            val gp = GeoPoint(s.lat, s.lon)
            liveMarker?.position = gp
            liveMarker?.title = "${s.tipperNo} (${String.format(Locale.US, "%.1f", s.speedKmh)} km/h)"
            liveLine?.setPoints(LocationTrackingService.livePoints.map { GeoPoint(it.lat, it.lon) })
            if (!centeredOnce) {
                mv.controller.animateTo(gp)
                centeredOnce = true
            }
            mv.invalidate()
        }
    }

    private fun openGoogleMaps() {
        val s = LocationTrackingService.liveState
        val lat = if (s.lat != 0.0) s.lat else prefs.geofenceLat
        val lon = if (s.lon != 0.0) s.lon else prefs.geofenceLon
        val uri = if (lat != 0.0 && lon != 0.0) {
            Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(etTipperNo?.text?.toString().orEmpty().ifBlank { "Tipper" })})")
        } else {
            Uri.parse("geo:0,0?q=")
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps"))
        }.onFailure {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun openTraccarManager() {
        val launch = packageManager.getLaunchIntentForPackage("org.traccar.manager")
        if (launch != null) {
            startActivity(launch)
        } else if (prefs.traccarWebUrl.isNotBlank()) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(prefs.traccarWebUrl)))
        } else {
            Toast.makeText(this, "Install Traccar Manager or add Traccar Web URL in Settings", Toast.LENGTH_LONG).show()
        }
    }

    private fun showDriverInviteDialog() {
        val tipper = etTipperNo?.text?.toString()?.trim().orEmpty().ifBlank { "TIPPER-01" }
        val contract = etContractName?.text?.toString()?.trim().orEmpty()
        val server = prefs.traccarServerUrl
        val hours = arrayOf("16 Hours Shift", "18 Hours Shift")
        AlertDialog.Builder(this)
            .setTitle("Send Driver Location Invite")
            .setItems(hours) { _, idx ->
                val hrs = if (idx == 0) 16 else 18
                val deepLink = "fleettrack://invite?tipper=${URLEncoder.encode(tipper, "UTF-8")}" +
                    "&contract=${URLEncoder.encode(contract, "UTF-8")}" +
                    "&server=${URLEncoder.encode(server, "UTF-8")}&hours=$hrs"
                val msg = "Fleet Tracking Location Permission ($hrs hrs Shift)\n" +
                    "Tipper: $tipper\n" +
                    "Contract: $contract\n\n" +
                    "1) Tap to open Fleet Tracking & start $hrs hr auto-stop GPS:\n$deepLink\n\n" +
                    "2) Or share live location directly in Google Maps:\nhttps://maps.google.com/?q=location+sharing"
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, msg)
                }
                startActivity(Intent.createChooser(share, "Share Invite via WhatsApp"))
            }
            .show()
    }

    private fun exportLatestKml() {
        val latest = TripStorage.listTrips(this).firstOrNull()
        if (latest == null) {
            Toast.makeText(this, "No saved trips yet", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = TripStorage.writeTempForShare(this, latest, "kml")
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.google-earth.kml+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "Share KML Route"))
    }

    private fun requestBasicPermissions() {
        val list = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = list.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askIgnoreBatteryOptimization() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { mapView?.onResume() }
        if (::prefs.isInitialized) {
            runCatching { drawGeofence() }
            runCatching { renderState(LocationTrackingService.liveState) }
        }
    }

    override fun onPause() {
        runCatching { mapView?.onPause() }
        super.onPause()
    }
}
