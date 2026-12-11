package com.peerlink.app.bot

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File

internal object BotRendering {
    private const val SKIP_PITCH = "skip_bot_pitch"

    fun skipPitch(context: Context): Boolean =
        context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE).getBoolean(SKIP_PITCH, true)

    fun setSkipPitch(context: Context, enabled: Boolean) {
        context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE).edit().putBoolean(SKIP_PITCH, enabled).apply()
    }

    /** The debug-only marker permits a normally rendered peer in lab tests. */
    fun headless(context: Context): Boolean {
        val lab = context.packageName.endsWith(".enginetest") &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return !(lab && File(context.filesDir, "early-channel-test/reference-render").isFile)
    }
}
