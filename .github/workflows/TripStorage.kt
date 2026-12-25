package com.fleettracking.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TripStorage {
    private fun tripsDir(context: Context): File {
        val dir = File(context.filesDir, "trips")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun exportCacheDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "FleetTracking")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun saveTrip(context: Context, trip: TripRecord): File {
        val file = File(tripsDir(context), "${trip.id}.json")
        file.writeText(trip.toJsonString(), Charsets.UTF_8)
        // Also save copy in Documents/FleetTracking inside app storage
        exportAllFormatsToPhone(context, trip)
        return file
    }

    fun listTrips(context: Context): List<TripRecord> {
        val files = tripsDir(context).listFiles { f -> f.extension == "json" } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }
            .mapNotNull { runCatching { TripRecord.fromJsonString(it.readText(Charsets.UTF_8)) }.getOrNull() }
    }

    fun safeFileBase(trip: TripRecord): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
        val t = trip.tipperNo.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "Tipper" }
        return "${t}_${fmt.format(Date(trip.startTimeMs))}"
    }

    fun buildKml(trip: TripRecord): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        sb.append("<name>${esc(trip.tipperNo)} - ${esc(trip.contractName)}</name>\n")
        sb.append("<Style id=\"routeLine\"><LineStyle><color>ff00c853</color><width>5</width></LineStyle></Style>\n")
        sb.append("<Style id=\"idlePin\"><IconStyle><color>ff0088ff</color><scale>0.9</scale></IconStyle></Style>\n")

        if (trip.points.isNotEmpty()) {
            sb.append("<Placemark><name>Trip Route (${String.format(Locale.US, "%.2f", trip.distanceKm)} km)</name>")
            sb.append("<styleUrl>#routeLine</styleUrl><LineString><tessellate>1</tessellate><coordinates>\n")
            for (p in trip.points) {
                sb.append("${p.lon},${p.lat},${p.altitude}\n")
            }
            sb.append("</coordinates></LineString></Placemark>\n")

            val first = trip.points.first()
            val last = trip.points.last()
            sb.append("<Placemark><name>START - ${esc(trip.tipperNo)}</name><Point><coordinates>${first.lon},${first.lat},0</coordinates></Point></Placemark>\n")
            sb.append("<Placemark><name>END - Avg ${String.format(Locale.US, "%.1f", trip.avgSpeedKmh)} km/h</name><Point><coordinates>${last.lon},${last.lat},0</coordinates></Point></Placemark>\n")

            // Mark idle stops > 5 minutes
            var idleStart: TrackPoint? = null
            val df = SimpleDateFormat("HH:mm:ss", Locale.US)
            for (p in trip.points) {
                if (p.isIdle) {
                    if (idleStart == null) idleStart = p
                } else if (idleStart != null) {
                    val durSec = (p.timestampMs - idleStart.timestampMs) / 1000L
                    if (durSec >= 300) {
                        sb.append("<Placemark><name>IDLE ${durSec / 60}m ${durSec % 60}s</name>")
                        sb.append("<description>From ${df.format(Date(idleStart.timestampMs))} to ${df.format(Date(p.timestampMs))}</description>")
                        sb.append("<styleUrl>#idlePin</styleUrl>")
                        sb.append("<Point><coordinates>${idleStart.lon},${idleStart.lat},0</coordinates></Point></Placemark>\n")
                    }
                    idleStart = null
                }
            }
        }
        sb.append("</Document>\n</kml>\n")
        return sb.toString()
    }

    fun buildGpx(trip: TripRecord): String {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"FleetTracking\">\n<trk>")
        sb.append("<name>${esc(trip.tipperNo)} - ${esc(trip.contractName)}</name><trkseg>\n")
        for (p in trip.points) {
            sb.append("<trkpt lat=\"${p.lat}\" lon=\"${p.lon}\"><ele>${p.altitude}</ele>")
            sb.append("<time>${iso.format(Date(p.timestampMs))}</time></trkpt>\n")
        }
        sb.append("</trkseg></trk></gpx>\n")
        return sb.toString()
    }

    fun buildCsv(trip: TripRecord): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("Timestamp,TipperNo,Contract,Latitude,Longitude,Speed_kmh,Altitude_m,Accuracy_m,Idle\n")
        for (p in trip.points) {
            sb.append("${df.format(Date(p.timestampMs))},${csvEsc(trip.tipperNo)},${csvEsc(trip.contractName)},")
            sb.append("${p.lat},${p.lon},${String.format(Locale.US, "%.2f", p.speedKmh)},")
            sb.append("${String.format(Locale.US, "%.1f", p.altitude)},${String.format(Locale.US, "%.1f", p.accuracyM)},${if (p.isIdle) "YES" else "NO"}\n")
        }
        return sb.toString()
    }

    fun exportAllFormatsToPhone(context: Context, trip: TripRecord) {
        val base = safeFileBase(trip)
        val kml = buildKml(trip)
        val gpx = buildGpx(trip)
        val csv = buildCsv(trip)
        val json = trip.toJsonString()
        saveToPublicDocuments(context, "$base.kml", "application/vnd.google-earth.kml+xml", kml)
        saveToPublicDocuments(context, "$base.gpx", "application/gpx+xml", gpx)
        saveToPublicDocuments(context, "$base.csv", "text/csv", csv)
        saveToPublicDocuments(context, "$base.json", "application/json", json)
    }

    fun writeTempForShare(context: Context, trip: TripRecord, format: String): Uri {
        val base = safeFileBase(trip)
        val (ext, content) = when (format.lowercase(Locale.US)) {
            "kml" -> "kml" to buildKml(trip)
            "gpx" -> "gpx" to buildGpx(trip)
            "csv" -> "csv" to buildCsv(trip)
            else -> "json" to trip.toJsonString()
        }
        val file = File(exportCacheDir(context), "$base.$ext")
        file.writeText(content, Charsets.UTF_8)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun saveToPublicDocuments(context: Context, filename: String, mime: String, content: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOCUMENTS}/FleetTracking")
                }
                val uri = context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "FleetTracking")
                if (!dir.exists()) dir.mkdirs()
                File(dir, filename).writeText(content, Charsets.UTF_8)
            }
        }
    }

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun csvEsc(s: String): String =
        if (s.contains(",") || s.contains("\"")) "\"${s.replace("\"", "\"\"")}\"" else s
}
