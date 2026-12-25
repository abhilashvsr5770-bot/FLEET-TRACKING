package com.fleettracking.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ReplayActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var tvInfo: TextView
    private lateinit var seek: SeekBar
    private lateinit var btnPlay: Button
    private lateinit var btnSpeed: Button

    private var trips: List<TripRecord> = emptyList()
    private var selectedTrip: TripRecord? = null
    private var marker: Marker? = null
    private var currentIdx = 0
    private var playing = false
    private val speeds = intArrayOf(1, 2, 5, 10)
    private var speedIdx = 1
    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("dd MMM HH:mm:ss", Locale.US)

    private val tickRunnable = object : Runnable {
        override fun run() {
            val pts = selectedTrip?.points ?: return
            if (!playing || pts.isEmpty()) return
            if (currentIdx < pts.size - 1) {
                currentIdx += speeds[speedIdx]
                if (currentIdx >= pts.size) currentIdx = pts.size - 1
                showFrame(currentIdx)
                handler.postDelayed(this, 400L)
            } else {
                playing = false
                btnPlay.text = "PLAY"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = packageName
        setContentView(R.layout.activity_replay)

        map = findViewById(R.id.replayMap)
        tvInfo = findViewById(R.id.tvReplayInfo)
        seek = findViewById(R.id.seekReplay)
        btnPlay = findViewById(R.id.btnPlayPause)
        btnSpeed = findViewById(R.id.btnReplaySpeed)
        val spinner = findViewById<Spinner>(R.id.spinnerTrips)

        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.controller.setZoom(15.0)

        trips = TripStorage.listTrips(this)
        if (trips.isEmpty()) {
            tvInfo.text = "No trips saved yet."
            return
        }

        val labels = trips.map {
            "${it.tipperNo} | ${String.format(Locale.US, "%.2f", it.distanceKm)} km | ${timeFmt.format(Date(it.startTimeMs))}"
        }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                loadTrip(trips[pos])
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                if (fromUser) { currentIdx = prog; showFrame(prog) }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnPlay.setOnClickListener {
            playing = !playing
            btnPlay.text = if (playing) "PAUSE" else "PLAY"
            if (playing) handler.post(tickRunnable) else handler.removeCallbacks(tickRunnable)
        }
        findViewById<Button>(R.id.btnStepBack).setOnClickListener {
            if (currentIdx > 0) { currentIdx--; showFrame(currentIdx) }
        }
        findViewById<Button>(R.id.btnStepNext).setOnClickListener {
            val sz = selectedTrip?.points?.size ?: 0
            if (currentIdx < sz - 1) { currentIdx++; showFrame(currentIdx) }
        }
        btnSpeed.setOnClickListener {
            speedIdx = (speedIdx + 1) % speeds.size
            btnSpeed.text = "${speeds[speedIdx]}x"
        }
        findViewById<Button>(R.id.btnShareMenu).setOnClickListener { showShareDialog() }
    }

    private fun loadTrip(trip: TripRecord) {
        playing = false
        btnPlay.text = "PLAY"
        handler.removeCallbacks(tickRunnable)
        selectedTrip = trip
        currentIdx = 0
        map.overlays.clear()

        val pts = trip.points
        if (pts.isEmpty()) {
            tvInfo.text = "Trip has no GPS points."
            return
        }
        for (i in 0 until pts.size - 1) {
            val seg = Polyline().apply {
                setPoints(listOf(GeoPoint(pts[i].lat, pts[i].lon), GeoPoint(pts[i + 1].lat, pts[i + 1].lon)))
                outlinePaint.color = if (pts[i].isIdle) Color.parseColor("#F59E0B") else Color.parseColor("#22C55E")
                outlinePaint.strokeWidth = 9f
            }
            map.overlays.add(seg)
        }
        marker = Marker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = trip.tipperNo
        }
        map.overlays.add(marker)
        seek.max = (pts.size - 1).coerceAtLeast(0)
        map.controller.setCenter(GeoPoint(pts.first().lat, pts.first().lon))
        showFrame(0)
    }

    private fun showFrame(idx: Int) {
        val trip = selectedTrip ?: return
        val pts = trip.points
        if (idx !in pts.indices) return
        val p = pts[idx]
        seek.progress = idx
        marker?.position = GeoPoint(p.lat, p.lon)
        map.controller.animateTo(GeoPoint(p.lat, p.lon))
        tvInfo.text = String.format(
            Locale.US,
            "%d/%d | %s | %.1f km/h | %s | Trip Avg: %.1f km/h",
            idx + 1, pts.size, timeFmt.format(Date(p.timestampMs)),
            p.speedKmh, if (p.isIdle) "IDLE" else "MOVING", trip.avgSpeedKmh
        )
        map.invalidate()
    }

    private fun showShareDialog() {
        val trip = selectedTrip ?: run {
            Toast.makeText(this, "No trip selected", Toast.LENGTH_SHORT).show()
            return
        }
        val formats = arrayOf("KML (Google Earth / Maps)", "GPX", "CSV (Excel)", "JSON")
        val keys = arrayOf("kml", "gpx", "csv", "json")
        AlertDialog.Builder(this)
            .setTitle("Export & Share Trip")
            .setItems(formats) { _, idx ->
                val uri = TripStorage.writeTempForShare(this, trip, keys[idx])
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Share ${keys[idx].uppercase(Locale.US)}"))
            }
            .show()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        super.onDestroy()
    }
}
