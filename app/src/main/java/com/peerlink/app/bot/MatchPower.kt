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

    fun read(context: Context): String {
        val battery = runCatching { context.getSystemService(BatteryManager::class.java) }.getOrNull()
        val level = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull()
        val charging = runCatching { battery?.isCharging }.getOrNull()
        val saver = runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }.getOrNull()
        return "powerBootMs=${SystemClock.elapsedRealtime()} ${fields(level, charging, saver)}"
    }
}
