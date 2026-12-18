package com.peerlink.app.bot

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock

/** Read on the diagnostic worker at the existing policy sample, never on a tick.
 * An unsupported value must not be mistaken for an empty battery or a disabled saver. */
internal object MatchPower {
    internal fun fields(capacity: Int?, charging: Boolean?, saver: Boolean?): String {
        val level = capacity?.takeIf { it in 0..100 }?.toString() ?: "unknown"
        return "batteryPct=$level charging=${charging ?: "unknown"} powerSave=${saver ?: "unknown"}"
    }

    internal fun advice(thermal: Int?, saver: Boolean?): String? = when {
        thermal != null && thermal >= PowerManager.THERMAL_STATUS_CRITICAL ->
            "Your phone is very hot. Let it cool before playing."
        thermal == PowerManager.THERMAL_STATUS_SEVERE ->
            "Android is slowing the phone to manage heat. Let it cool before playing."
        saver == true -> "Power saving is on. Turning it off before playing may reduce stutter."
        else -> null
    }

    fun roomAdvice(context: Context): String? {
        val power = context.getSystemService(PowerManager::class.java) ?: return null
        val thermal = if (android.os.Build.VERSION.SDK_INT >= 29)
            runCatching { power.currentThermalStatus }.getOrNull() else null
        return advice(thermal, runCatching { power.isPowerSaveMode }.getOrNull())
    }

    fun read(context: Context): String {
        val battery = runCatching { context.getSystemService(BatteryManager::class.java) }.getOrNull()
        val level = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull()
        val charging = runCatching { battery?.isCharging }.getOrNull()
        val saver = runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }.getOrNull()
        return "powerBootMs=${SystemClock.elapsedRealtime()} ${fields(level, charging, saver)}"
    }
}
