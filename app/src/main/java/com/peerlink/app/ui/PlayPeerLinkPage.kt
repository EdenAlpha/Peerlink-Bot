package com.peerlink.app.ui

import android.app.ActivityOptions
import android.content.Context
import android.view.Display
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.peerlink.app.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.ui.graphics.Color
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
    Box(Modifier.fillMaxSize().background(PL.bg)) {
        Image(painterResource(R.drawable.match_tunnel), null, Modifier.fillMaxWidth().fillMaxHeight(.65f),
            contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to PL.bg, .29f to Color.Transparent, .56f to PL.bg, 1f to PL.bg)))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f).heightIn(min = 120.dp))
            Text("SOLO MATCHES", color = PL.gold, fontSize = 12.sp, letterSpacing = 1.6.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text("Coming soon", color = PL.ink, fontSize = 46.sp, lineHeight = 50.sp,
                fontFamily = scoreboard, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text("While we prepare solo play, you can challenge a friend on the same Wi-Fi or hotspot.",
                color = PL.inkSoft, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 310.dp))
            Spacer(Modifier.height(24.dp))
            Button(onClick = onPlayWifi, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 52.dp).testTag("back-to-wifi")) {
                Text("Play over Wi-Fi", fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(12.dp))
                Icon(Icons.Rounded.ArrowForward, null, Modifier.size(20.dp))
            }
            Spacer(Modifier.height(22.dp))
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
