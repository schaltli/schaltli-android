package com.schaltli.android.data

/**
 * The battery of the phone the app runs on, as two topics a project can read
 * (the designer's docs/2026-12-29-device-battery.md, device contract §2.18).
 * The percentage is the system's own, not smoothed or rounded as on a board:
 * it has to agree with the phone's status bar.
 */
data class DeviceBattery(val percent: Int?, val charging: Boolean) {

    /** Each device topic with its value; none without a battery, as in a car radio. */
    val values: Map<String, String> =
        if (percent == null) emptyMap() else mapOf(PERCENT_TOPIC to "$percent", CHARGING_TOPIC to "$charging")

    companion object {
        const val PERCENT_TOPIC = "device/battery"
        const val CHARGING_TOPIC = "device/charging"
        val NONE = DeviceBattery(null, false)

        // BatteryManager.BATTERY_STATUS_CHARGING. Full on the cable is a
        // status of its own, and not charging.
        private const val STATUS_CHARGING = 2

        /** From the extras of ACTION_BATTERY_CHANGED. */
        fun of(present: Boolean, level: Int, scale: Int, status: Int): DeviceBattery =
            if (!present || level < 0 || scale <= 0) NONE
            else DeviceBattery((level * 100 / scale).coerceIn(0, 100), status == STATUS_CHARGING)
    }
}
