package com.fleettracking.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.location.LocationServices
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = AppPrefs(this)
        val etTraccarUrl = findViewById<EditText>(R.id.etTraccarUrl)
        val etTraccarWeb = findViewById<EditText>(R.id.etTraccarWeb)
        val etIdleSpeed = findViewById<EditText>(R.id.etIdleSpeed)
        val etIdleAlertMin = findViewById<EditText>(R.id.etIdleAlertMin)
        val swGeofence = findViewById<Switch>(R.id.swGeofence)
        val etGeoRadius = findViewById<EditText>(R.id.etGeoRadius)
        val tvGeoCenter = findViewById<TextView>(R.id.tvGeoCenter)
        val etShiftHours = findViewById<EditText>(R.id.etShiftHours)

        etTraccarUrl.setText(prefs.traccarServerUrl)
        etTraccarWeb.setText(prefs.traccarWebUrl)
        etIdleSpeed.setText(prefs.idleSpeedThresholdKmh.toString())
        etIdleAlertMin.setText(prefs.idleAlertMinutes.toString())
        swGeofence.isChecked = prefs.geofenceEnabled
        etGeoRadius.setText(prefs.geofenceRadiusMeters.toInt().toString())
        etShiftHours.setText(prefs.defaultShiftHours.toString())
        if (prefs.geofenceLat != 0.0 && prefs.geofenceLon != 0.0) {
            tvGeoCenter.text = String.format(Locale.US, "Center: %.5f, %.5f", prefs.geofenceLat, prefs.geofenceLon)
        }

        findViewById<Button>(R.id.btnSetGeoCurrent).setOnClickListener {
            val fused = LocationServices.getFusedLocationProviderClient(this)
            fused.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) {
                    prefs.geofenceLat = loc.latitude
                    prefs.geofenceLon = loc.longitude
                    tvGeoCenter.text = String.format(Locale.US, "Center: %.5f, %.5f", loc.latitude, loc.longitude)
                    Toast.makeText(this, "Geofence center updated!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "GPS not ready — turn on Location and try again", Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<Button>(R.id.btnSaveSettings).setOnClickListener {
            prefs.traccarServerUrl = etTraccarUrl.text.toString()
            prefs.traccarWebUrl = etTraccarWeb.text.toString()
            prefs.idleSpeedThresholdKmh = etIdleSpeed.text.toString().toDoubleOrNull() ?: 2.0
            prefs.idleAlertMinutes = etIdleAlertMin.text.toString().toIntOrNull() ?: 5
            prefs.geofenceEnabled = swGeofence.isChecked
            prefs.geofenceRadiusMeters = etGeoRadius.text.toString().toDoubleOrNull() ?: 4000.0
            prefs.defaultShiftHours = etShiftHours.text.toString().toIntOrNull() ?: 16
            Toast.makeText(this, "Settings saved!", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
