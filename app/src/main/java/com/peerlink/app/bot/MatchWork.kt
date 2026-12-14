package com.peerlink.app.bot

import android.content.Context

/** The app process reads the setting once for each room. */
internal object MatchWork {
    private const val KEY = "reduce_match_background_work"
    private const val BALANCE = "balance_bot_workers"
    private const val MEDIA = "trim_headless_bot_media"
    private const val SINGLE = "single_match_worker_preview35"
    private const val EXTRA_SETUP = "extra_team_setup_time"

    // Only this independent preview defaults to the new engine startup path.
    fun singleAvailable(context: Context) = EngineBridge.updatedRoomLab(context) &&
        context.packageName == "com.peerlink.app.preview.enginetest" && BotRendering.headless(context)

    private const val LIGHT_GRAPHICS = "light_bot_graphics_preview37"
    fun lightGraphics(context: Context) = prefs(context).getBoolean(LIGHT_GRAPHICS, true)

    fun setLightGraphics(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(LIGHT_GRAPHICS, enabled).apply()
    }

    private const val EFFICIENT = "prefer_efficient_match_cpu"
    fun efficient(context: Context) = android.os.Build.VERSION.SDK_INT >= 35 &&
        singleAvailable(context) && prefs(context).getBoolean(EFFICIENT, false)

    fun setEfficient(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(EFFICIENT, enabled).apply()
    }

    private const val REST = "match_frame_rest_preview36"
    fun frameRest(context: Context) = singleAvailable(context) && prefs(context).getBoolean(REST, true)

    fun setFrameRest(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(REST, enabled).apply()
    }

    fun single(context: Context) = singleAvailable(context) && prefs(context).getBoolean(SINGLE, true)

    fun setSingle(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(SINGLE, enabled).apply()
    }

    fun extraSetupTime(context: Context) = prefs(context).getBoolean(EXTRA_SETUP, false)
    fun setExtraSetupTime(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(EXTRA_SETUP, enabled).apply()
    }

    fun trimMedia(context: Context) = prefs(context).getBoolean(MEDIA, false)
    fun setTrimMedia(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(MEDIA, enabled).apply()
    }

    // Do not change scheduler weights just by upgrading.
    fun balance(context: Context) = prefs(context).getBoolean(BALANCE, false)
    fun setBalance(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(BALANCE, enabled).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE)

    fun reduced(context: Context) = prefs(context).getBoolean(KEY, true)

    fun setReduced(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY, enabled).apply()
    }
}

/** Only the optional startup dump is throttled. The live connection monitor
 * and the checks for a finished round still run on every poll. */
internal class StartupDiagnosticSchedule {
    private var lastAt = -1L
    private var wasPlaying = false

    fun due(now: Long, stablePlay: Boolean): Boolean {
        val leftPlay = wasPlaying && !stablePlay
        wasPlaying = stablePlay
        val interval = if (stablePlay) 30_000L else 5_000L
        if (!leftPlay && lastAt >= 0 && now - lastAt in 0L until interval) return false
        lastAt = now
        return true
    }
}
