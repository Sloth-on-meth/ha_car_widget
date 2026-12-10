package com.sloth.carwidget

import android.content.Context

/** User settings + last known car state, all in one SharedPreferences file. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("car_widget", Context.MODE_PRIVATE)

    /** All settings (not cached car state) as JSON, token included, for sharing a setup. */
    fun exportJson(): String {
        val settings = org.json.JSONObject()
        sp.all.filterKeys { it in SETTING_KEYS }.forEach { (k, v) -> settings.put(k, v) }
        return org.json.JSONObject()
            .put("type", EXPORT_TYPE).put("version", 1).put("settings", settings)
            .toString(2)
    }

    /** Apply an exported config. Returns how many settings were imported; throws if not a config. */
    fun importJson(text: String): Int {
        // Tolerate text around the JSON (e.g. pasted from a chat message).
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        require(start >= 0 && end > start) { "No config found" }
        val root = org.json.JSONObject(text.substring(start, end + 1))
        require(root.optString("type") == EXPORT_TYPE) { "Not a car widget config" }
        val s = root.getJSONObject("settings")
        val e = sp.edit()
        var n = 0
        s.keys().forEach { k ->
            if (k !in SETTING_KEYS) return@forEach
            when (val v = s.get(k)) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Number -> e.putInt(k, v.toInt())
                is String -> e.putString(k, v)
                else -> return@forEach
            }
            n++
        }
        e.remove("s_error")
        e.apply()
        return n
    }

    var baseUrl: String
        get() = sp.getString("base_url", "") ?: ""
        set(v) = sp.edit().putString("base_url", v.trim().trimEnd('/')).apply()

    var token: String
        get() = sp.getString("token", "") ?: ""
        set(v) = sp.edit().putString("token", v.trim()).apply()

    var lockEntity: String
        get() = sp.getString("lock_entity", DEFAULT_LOCK) ?: DEFAULT_LOCK
        set(v) = sp.edit().putString("lock_entity", v.trim()).apply()

    var fuelEntity: String
        get() = sp.getString("fuel_entity", DEFAULT_FUEL) ?: DEFAULT_FUEL
        set(v) = sp.edit().putString("fuel_entity", v.trim()).apply()

    var rangeEntity: String
        get() = sp.getString("range_entity", DEFAULT_RANGE) ?: DEFAULT_RANGE
        set(v) = sp.edit().putString("range_entity", v.trim()).apply()

    var trackerEntity: String
        get() = sp.getString("tracker_entity", DEFAULT_TRACKER) ?: DEFAULT_TRACKER
        set(v) = sp.edit().putString("tracker_entity", v.trim()).apply()
    var warningEntity: String
        get() = sp.getString("warning_entity", DEFAULT_WARNING) ?: DEFAULT_WARNING
        set(v) = sp.edit().putString("warning_entity", v.trim()).apply()
    var healthEntity: String
        get() = sp.getString("health_entity", DEFAULT_HEALTH) ?: DEFAULT_HEALTH
        set(v) = sp.edit().putString("health_entity", v.trim()).apply()
    var drivingEntity: String
        // The car's own driving sensor lags (odometer between polls); migrate to the phone one.
        get() = (sp.getString("driving_entity", DEFAULT_DRIVING) ?: DEFAULT_DRIVING)
            .let { if (it == OLD_DRIVING) DEFAULT_DRIVING else it }
        set(v) = sp.edit().putString("driving_entity", v.trim()).apply()

    /** Switch that buzzes the downstairs door open. Blank = hide the button. */
    var doorEntity: String
        get() = sp.getString("door_entity", DEFAULT_DOOR) ?: DEFAULT_DOOR
        set(v) = sp.edit().putString("door_entity", v.trim()).apply()

    var odometerEntity: String
        get() = sp.getString("odometer_entity", DEFAULT_ODOMETER) ?: DEFAULT_ODOMETER
        set(v) = sp.edit().putString("odometer_entity", v.trim()).apply()

    var tripEntity: String
        get() = sp.getString("trip_entity", DEFAULT_TRIPS) ?: DEFAULT_TRIPS
        set(v) = sp.edit().putString("trip_entity", v.trim()).apply()
    var tripNotify: Boolean
        get() = sp.getBoolean("trip_notify", true)
        set(v) = sp.edit().putBoolean("trip_notify", v).apply()
    /** id of the newest trip we've seen ("" = never looked yet). */
    var lastTripId: String
        get() = sp.getString("s_last_trip", "") ?: ""
        set(v) = sp.edit().putString("s_last_trip", v).apply()

    /** Text sensor shown under the lock while driving ("Driving · 87 km/h"). */
    var liveEntity: String
        get() = sp.getString("live_entity", DEFAULT_LIVE) ?: DEFAULT_LIVE
        set(v) = sp.edit().putString("live_entity", v.trim()).apply()

    /** "lat,lon" of the phone that's driving the car, or "none". */
    var driveLocEntity: String
        get() = sp.getString("drive_loc_entity", DEFAULT_DRIVE_LOC) ?: DEFAULT_DRIVE_LOC
        set(v) = sp.edit().putString("drive_loc_entity", v.trim()).apply()

    /** Waze travel-time sensor from the driving location to home (driving distance + ETA). */
    var routeEntity: String
        get() = sp.getString("route_entity", DEFAULT_ROUTE) ?: DEFAULT_ROUTE
        set(v) = sp.edit().putString("route_entity", v.trim()).apply()

    /** The car's Bluetooth (MAC and/or name), for instant driving start/stop. */
    var carBtMac: String
        get() = sp.getString("car_bt_mac", DEFAULT_BT_MAC) ?: DEFAULT_BT_MAC
        set(v) = sp.edit().putString("car_bt_mac", v.trim()).apply()
    var carBtName: String
        get() = sp.getString("car_bt_name", DEFAULT_BT_NAME) ?: DEFAULT_BT_NAME
        set(v) = sp.edit().putString("car_bt_name", v.trim()).apply()

    var nagEnabled: Boolean
        get() = sp.getBoolean("nag", true)
        set(v) = sp.edit().putBoolean("nag", v).apply()
    var nagMinutes: Int
        get() = sp.getInt("nag_minutes", 10)
        set(v) = sp.edit().putInt("nag_minutes", v).apply()

    /** binary_sensors where "on" means open / unlocked. One per line. */
    var alertEntities: List<String>
        get() = (sp.getString("alert_entities", null) ?: DEFAULT_ALERTS.joinToString("\n"))
            .lines().map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("alert_entities", v.joinToString("\n")).apply()

    var confirmUnlock: Boolean
        get() = sp.getBoolean("confirm_unlock", true)
        set(v) = sp.edit().putBoolean("confirm_unlock", v).apply()

    val isConfigured get() = baseUrl.isNotEmpty() && token.isNotEmpty()

    // ---- cached state shown on the widget ----
    var lockState: String
        get() = sp.getString("s_lock", "") ?: ""
        set(v) = sp.edit().putString("s_lock", v).apply()
    var fuel: String
        get() = sp.getString("s_fuel", "") ?: ""
        set(v) = sp.edit().putString("s_fuel", v).apply()
    var range: String
        get() = sp.getString("s_range", "") ?: ""
        set(v) = sp.edit().putString("s_range", v).apply()
    var alerts: List<String>
        get() = (sp.getString("s_alerts", "") ?: "").split("|").filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("s_alerts", v.joinToString("|")).apply()
    var updatedAt: Long
        get() = sp.getLong("s_updated", 0L)
        set(v) = sp.edit().putLong("s_updated", v).apply()
    var error: String
        get() = sp.getString("s_error", "") ?: ""
        set(v) = sp.edit().putString("s_error", v).apply()
    /** Target state of an in-flight command ("locked"/"unlocked"), or "" when idle. */
    /** Expires on its own, so a deferred/killed worker can never leave a spinner stuck. */
    var pending: String
        get() = if (pendingAge() < PENDING_MAX_MS) rawPending() else ""
        set(v) = sp.edit()
            .putString("s_pending", v)
            .putLong("s_pending_at", if (v.isEmpty()) 0L else System.currentTimeMillis())
            .apply()
    /** Target of a command that timed out without the worker resolving it, else "". */
    val stalePending: String
        get() = if (pendingAge() >= PENDING_MAX_MS) rawPending() else ""
    /** How long ago the stale command was sent. */
    fun pendingAge() = System.currentTimeMillis() - sp.getLong("s_pending_at", 0L)
    private fun rawPending() = sp.getString("s_pending", "") ?: ""
    /** True while a door-open command waits for the switch to confirm. */
    var doorPending: Boolean
        // Auto-expires after 30 s so a killed worker can't leave the spinner stuck.
        get() = System.currentTimeMillis() - sp.getLong("s_door_pending_at", 0L) < 30_000
        set(v) = sp.edit().putLong("s_door_pending_at", if (v) System.currentTimeMillis() else 0L).apply()
    /** Short result message after a command ("Locked ✓"), cleared a few seconds later. */
    var result: String
        get() = if (System.currentTimeMillis() < sp.getLong("s_result_until", 0L)) sp.getString("s_result", "") ?: "" else ""
        set(v) = sp.edit().putString("s_result", v)
            .putLong("s_result_until", System.currentTimeMillis() + RESULT_SHOW_MS).apply()
    var resultOk: Boolean
        get() = sp.getBoolean("s_result_ok", true)
        set(v) = sp.edit().putBoolean("s_result_ok", v).apply()

    /** Car location from the device_tracker, "" if unknown. */
    var lat: String
        get() = sp.getString("s_lat", "") ?: ""
        set(v) = sp.edit().putString("s_lat", v).apply()
    var lon: String
        get() = sp.getString("s_lon", "") ?: ""
        set(v) = sp.edit().putString("s_lon", v).apply()
    var driving: Boolean
        get() = sp.getBoolean("s_driving", false)
        set(v) = sp.edit().putBoolean("s_driving", v).apply()
    /** Live location while driving (from the phone), "" if not driving/unknown. */
    var driveLoc: String
        get() = sp.getString("s_drive_loc", "") ?: ""
        set(v) = sp.edit().putString("s_drive_loc", v).apply()
    /** Until when the "confirmed" ring burst shows around the lock. */
    var burstUntil: Long
        get() = sp.getLong("s_burst_until", 0)
        set(v) = sp.edit().putLong("s_burst_until", v).apply()
    /** Home zone position, for "x km from home" while driving. */
    var homeLat: String
        get() = sp.getString("s_home_lat", "") ?: ""
        set(v) = sp.edit().putString("s_home_lat", v).apply()
    var homeLon: String
        get() = sp.getString("s_home_lon", "") ?: ""
        set(v) = sp.edit().putString("s_home_lon", v).apply()
    /** Town the car is driving through, and where it was looked up. */
    var driveTown: String
        get() = sp.getString("s_drive_town", "") ?: ""
        set(v) = sp.edit().putString("s_drive_town", v).apply()
    var driveTownAt: String
        get() = sp.getString("s_drive_town_at", "") ?: ""
        set(v) = sp.edit().putString("s_drive_town_at", v).apply()
    /** Distance from home in metres (-1 unknown) and whether it's shrinking. */
    var homeDist: Int
        get() = sp.getInt("s_home_dist", -1)
        set(v) = sp.edit().putInt("s_home_dist", v).apply()
    var headingHome: Boolean
        get() = sp.getBoolean("s_heading_home", false)
        set(v) = sp.edit().putBoolean("s_heading_home", v).apply()
    /** Driving distance (km) and minutes to home from the route sensor; -1 = unknown. */
    var routeKm: Float
        get() = sp.getFloat("s_route_km", -1f)
        set(v) = sp.edit().putFloat("s_route_km", v).apply()
    var routeMin: Float
        get() = sp.getFloat("s_route_min", -1f)
        set(v) = sp.edit().putFloat("s_route_min", v).apply()
    /** This phone's live Bluetooth link to the car, and when it last dropped (0 = not recently). */
    var carBtConnected: Boolean
        get() = sp.getBoolean("s_bt_connected", false)
        set(v) = sp.edit().putBoolean("s_bt_connected", v).apply()
    var btJoinedAt: Long
        get() = sp.getLong("s_bt_joined_at", 0)
        set(v) = sp.edit().putLong("s_bt_joined_at", v).apply()
    var btLeftAt: Long
        get() = sp.getLong("s_bt_left_at", 0)
        set(v) = sp.edit().putLong("s_bt_left_at", v).apply()
    var liveStatus: String
        get() = sp.getString("s_live", "") ?: ""
        set(v) = sp.edit().putString("s_live", v).apply()
    var odometer: String
        get() = sp.getString("s_odo", "") ?: ""
        set(v) = sp.edit().putString("s_odo", v).apply()
    /** entity_picture URL of the last downloaded car image. */
    var pictureUrl: String
        get() = sp.getString("s_pic_url", "") ?: ""
        set(v) = sp.edit().putString("s_pic_url", v).apply()
    /** Dashboard warning text ("2 warning lights"), "" when all fine. */
    var warning: String
        get() = sp.getString("s_warning", "") ?: ""
        set(v) = sp.edit().putString("s_warning", v).apply()
    /** When we first saw the car unlocked & parked (0 = not), and whether we already notified. */
    var unlockedSince: Long
        get() = sp.getLong("s_unlocked_since", 0L)
        set(v) = sp.edit().putLong("s_unlocked_since", v).apply()
    var nagged: Boolean
        get() = sp.getBoolean("s_nagged", false)
        set(v) = sp.edit().putBoolean("s_nagged", v).apply()

    /** Also send requests over mobile data when on (possibly bad) Wi-Fi. */
    var useMobileData: Boolean
        get() = sp.getBoolean("mobile_data", true)
        set(v) = sp.edit().putBoolean("mobile_data", v).apply()

    /** Diagnostics shown in settings: "14:02:11 via mobile, 2.1 s" or the error. */
    var lastRun: String
        get() = sp.getString("s_last_run", "") ?: ""
        set(v) = sp.edit().putString("s_last_run", v).apply()

    var sound: Boolean
        get() = sp.getBoolean("sound", true)
        set(v) = sp.edit().putBoolean("sound", v).apply()
    var vibrate: Boolean
        get() = sp.getBoolean("vibrate", true)
        set(v) = sp.edit().putBoolean("vibrate", v).apply()

    companion object {
        const val PENDING_MAX_MS = 150_000L
        const val RESULT_SHOW_MS = 30_000L
        private const val CAR = "speedy_gonyaris"
        const val DEFAULT_LOCK = "lock.${CAR}_door_lock"
        const val DEFAULT_FUEL = "sensor.${CAR}_fuel_level"
        const val DEFAULT_RANGE = "sensor.${CAR}_fuel_range"
        const val DEFAULT_ODOMETER = "sensor.${CAR}_odometer"
        const val DEFAULT_TRIPS = "sensor.${CAR}_recent_trips"
        const val DEFAULT_DOOR = "switch.dooropener_zigbee"
        const val DEFAULT_TRACKER = "device_tracker.${CAR}_parking_location"
        const val DEFAULT_WARNING = "sensor.${CAR}_warning_lights"
        const val DEFAULT_HEALTH = "binary_sensor.${CAR}_vehicle_health"
        const val OLD_DRIVING = "binary_sensor.${CAR}_driving"
        const val DEFAULT_DRIVING = "binary_sensor.sam_driving_phone"
        const val DEFAULT_LIVE = "sensor.yaris_live_status"
        const val DEFAULT_ROUTE = "sensor.waze_yaris_route_home"
        const val DEFAULT_BT_MAC = "C0:C4:F9:3D:51:23"
        const val DEFAULT_BT_NAME = "Speedy GonYaris"
        /** After this phone leaves the car, ignore HA's (laggy) "still driving" for this long. */
        const val BT_OVERRIDE_MS = 5 * 60_000L
        const val BT_JOIN_GRACE_MS = 3 * 60_000L
        const val EXPORT_TYPE = "ha-car-widget-config"
        val SETTING_KEYS = setOf(
            "base_url", "token", "lock_entity", "fuel_entity", "range_entity", "tracker_entity",
            "odometer_entity", "door_entity", "warning_entity", "health_entity", "driving_entity",
            "live_entity", "drive_loc_entity", "route_entity", "car_bt_mac", "car_bt_name", "trip_entity", "alert_entities",
            "confirm_unlock", "mobile_data", "sound", "vibrate", "trip_notify", "nag", "nag_minutes",
        )
        const val DEFAULT_DRIVE_LOC = "sensor.yaris_driving_location"
        val DEFAULT_ALERTS = listOf(
            "binary_sensor.${CAR}_driverseat_door",
            "binary_sensor.${CAR}_passengerseat_door",
            "binary_sensor.${CAR}_leftrearseat_door",
            "binary_sensor.${CAR}_rightrearseat_door",
            "binary_sensor.${CAR}_driverseat_window",
            "binary_sensor.${CAR}_passengerseat_window",
            "binary_sensor.${CAR}_leftrearseat_window",
            "binary_sensor.${CAR}_rightrearseat_window",
            "binary_sensor.${CAR}_trunk",
            "binary_sensor.${CAR}_trunk_lock",
            "binary_sensor.${CAR}_hood",
        )
    }
}
