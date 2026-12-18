package com.peerlink.app.ui

import android.app.ActivityOptions
import android.content.Context
import android.view.Display
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.peerlink.app.godmode.OffscreenRoomProtection
import kotlinx.coroutines.launch

/** This tab never touches a game package, starts a service or requests permission. */
@Composable
internal fun PlayPeerLinkPage(onPlayWifi: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(86.dp).background(PL.gold.copy(alpha = 0.1f), CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.SportsSoccer, null, Modifier.size(46.dp), tint = PL.gold)
        }
        Spacer(Modifier.height(24.dp))
        Text("PLAY PEERLINK", color = PL.gold, fontSize = 12.sp, letterSpacing = 1.6.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text("Coming soon", color = PL.ink, fontSize = 32.sp, lineHeight = 38.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text("Solo matches are coming to PeerLink. You can play a friend now on the same Wi-Fi or hotspot.",
            color = PL.muted, fontSize = 16.sp, lineHeight = 24.sp, textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 340.dp))
        Spacer(Modifier.height(28.dp))
        Button(onClick = onPlayWifi, modifier = Modifier.heightIn(min = 52.dp).testTag("back-to-wifi"),
            colors = ButtonDefaults.buttonColors(containerColor = PL.gold, contentColor = PL.paperInk)) {
            Text("Play over Wi-Fi", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Rounded.ArrowForward, null, Modifier.size(20.dp))
        }
    }
}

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
