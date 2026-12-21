package com.peerlink.app.ui

import android.app.ActivityOptions
import android.content.Context
import android.view.Display
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import com.peerlink.app.godmode.OffscreenRoomProtection
import kotlinx.coroutines.launch

@Composable
internal fun rememberWifiGameLauncher(context: Context): () -> Unit {
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    return open@{
        if (busy) return@open
        val game = context.packageManager.getLaunchIntentForPackage("jp.konami.pesam")
        if (game == null) {
            Toast.makeText(context, "Open eFootball from your home screen", Toast.LENGTH_SHORT).show()
            return@open
        }
        busy = true
        scope.launch {
            try {
                if (activity != null && !OffscreenRoomProtection.beforeLaunch(activity)) return@launch
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
                if (runCatching { context.startActivity(game, options) }.isFailure &&
                    runCatching { context.startActivity(game) }.isFailure) {
                    Toast.makeText(context, "Open eFootball from your home screen", Toast.LENGTH_SHORT).show()
                }
            } finally {
                busy = false
            }
        }
    }
}
