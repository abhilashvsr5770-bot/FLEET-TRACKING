package com.fleettracking.app

import android.content.Context

class AppPrefs(context: Context) {
    private val sp = context.getSharedPreferences("fleet_tracking_prefs", Context.MODE_PRIVATE)

    var tipperNo: String
        get() = sp.getString("tipper_no", "") ?: ""
        set(v) = sp.edit().putString("tipper_no", v.trim()).apply()

    var contractName: String
        get() = sp.getString("contract_name", "") ?: ""
        set(v) = sp.edit().putString("contract_name", v.trim()).apply()

    var traccarServerUrl: String
        get() = sp.getString("traccar_url", "") ?: ""
        set(v) = sp.edit().putString("traccar_url", v.trim()).apply()

    var traccarWebUrl: String
        get() = sp.getString("traccar_web_url", "") ?: ""
        set(v) = sp.edit().putString("traccar_web_url", v.trim()).apply()

    var idleSpeedThresholdKmh: Double
        get() = sp.getString("idle_speed_kmh", "2.0")?.toDoubleOrNull() ?: 2.0
        set(v) = sp.edit().putString("idle_speed_kmh", v.toString()).apply()

    var idleAlertMinutes: Int
        get() = sp.getInt("idle_alert_min", 5)
        set(v) = sp.edit().putInt("idle_alert_min", v.coerceIn(1, 120)).apply()

    var geofenceEnabled: Boolean
        get() = sp.getBoolean("geo_enabled", false)
        set(v) = sp.edit().putBoolean("geo_enabled", v).apply()

    var geofenceLat: Double
        get() = sp.getString("geo_lat", "0.0")?.toDoubleOrNull() ?: 0.0
        set(v) = sp.edit().putString("geo_lat", v.toString()).apply()

    var geofenceLon: Double
        get() = sp.getString("geo_lon", "0.0")?.toDoubleOrNull() ?: 0.0
        set(v) = sp.edit().putString("geo_lon", v.toString()).apply()

    var geofenceRadiusMeters: Double
        get() = (sp.getString("geo_radius_m", "4000")?.toDoubleOrNull() ?: 4000.0)
            .coerceIn(100.0, 4000.0)
        set(v) = sp.edit().putString("geo_radius_m", v.coerceIn(100.0, 4000.0).toString()).apply()

    var defaultShiftHours: Int
        get() = sp.getInt("shift_hours", 16)
        set(v) = sp.edit().putInt("shift_hours", v.coerceIn(1, 24)).apply()
}
