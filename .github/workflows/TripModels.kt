package com.fleettracking.app

import org.json.JSONArray
import org.json.JSONObject

data class TrackPoint(
    val timestampMs: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double = 0.0,
    val speedKmh: Double = 0.0,
    val bearing: Float = 0f,
    val accuracyM: Float = 0f,
    val isIdle: Boolean = false
)

data class TripRecord(
    val id: String,
    val tipperNo: String,
    val contractName: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val distanceKm: Double,
    val idleSeconds: Long,
    val avgSpeedKmh: Double,
    val movingAvgSpeedKmh: Double,
    val maxSpeedKmh: Double,
    val points: List<TrackPoint>
) {
    fun toJsonString(): String {
        val root = JSONObject().apply {
            put("id", id)
            put("tipperNo", tipperNo)
            put("contractName", contractName)
            put("startTimeMs", startTimeMs)
            put("endTimeMs", endTimeMs)
            put("distanceKm", distanceKm)
            put("idleSeconds", idleSeconds)
            put("avgSpeedKmh", avgSpeedKmh)
            put("movingAvgSpeedKmh", movingAvgSpeedKmh)
            put("maxSpeedKmh", maxSpeedKmh)
            val arr = JSONArray()
            for (p in points) {
                arr.put(JSONObject().apply {
                    put("t", p.timestampMs)
                    put("lat", p.lat)
                    put("lon", p.lon)
                    put("alt", p.altitude)
                    put("spd", p.speedKmh)
                    put("brg", p.bearing.toDouble())
                    put("acc", p.accuracyM.toDouble())
                    put("idle", p.isIdle)
                })
            }
            put("points", arr)
        }
        return root.toString()
    }

    companion object {
        fun fromJsonString(json: String): TripRecord {
            val o = JSONObject(json)
            val arr = o.optJSONArray("points") ?: JSONArray()
            val pts = ArrayList<TrackPoint>(arr.length())
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                pts.add(
                    TrackPoint(
                        timestampMs = p.getLong("t"),
                        lat = p.getDouble("lat"),
                        lon = p.getDouble("lon"),
                        altitude = p.optDouble("alt", 0.0),
                        speedKmh = p.optDouble("spd", 0.0),
                        bearing = p.optDouble("brg", 0.0).toFloat(),
                        accuracyM = p.optDouble("acc", 0.0).toFloat(),
                        isIdle = p.optBoolean("idle", false)
                    )
                )
            }
            return TripRecord(
                id = o.getString("id"),
                tipperNo = o.optString("tipperNo", ""),
                contractName = o.optString("contractName", ""),
                startTimeMs = o.optLong("startTimeMs", 0L),
                endTimeMs = o.optLong("endTimeMs", 0L),
                distanceKm = o.optDouble("distanceKm", 0.0),
                idleSeconds = o.optLong("idleSeconds", 0L),
                avgSpeedKmh = o.optDouble("avgSpeedKmh", 0.0),
                movingAvgSpeedKmh = o.optDouble("movingAvgSpeedKmh", 0.0),
                maxSpeedKmh = o.optDouble("maxSpeedKmh", 0.0),
                points = pts
            )
        }
    }
}
