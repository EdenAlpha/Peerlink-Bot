package com.peerlink.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.peerlink.app.R

private val body = FontFamily(
    Font(R.font.dm_regular, FontWeight.Normal),
    Font(R.font.dm_medium, FontWeight.Medium),
    Font(R.font.dm_semibold, FontWeight.SemiBold),
    Font(R.font.dm_bold, FontWeight.Bold),
)
internal val scoreboard = FontFamily(Font(R.font.barlow_sport))
internal val matchTypography = Typography().let { base ->
    base.copy(
        bodyLarge = base.bodyLarge.copy(fontFamily = body, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontFamily = body, letterSpacing = 0.sp),
        bodySmall = base.bodySmall.copy(fontFamily = body),
        titleLarge = base.titleLarge.copy(fontFamily = body, fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontFamily = body),
        labelLarge = base.labelLarge.copy(fontFamily = body, fontWeight = FontWeight.Bold),
        labelMedium = base.labelMedium.copy(fontFamily = body),
        labelSmall = base.labelSmall.copy(fontFamily = body),
    )
}

@Composable
internal fun MatchNavigation(selected: Int, go: (Int) -> Unit) {
    val labels = listOf("Play", "Activity", "Play PeerLink")
    val icons = listOf(Icons.Outlined.SportsEsports, Icons.Outlined.Leaderboard, Icons.Outlined.Stadium)
    Column(Modifier.background(PL.bg).navigationBarsPadding()) {
        HorizontalDivider(color = PL.line)
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            labels.forEachIndexed { i, label ->
                val current = selected == i
                val color = if (current) PL.gold else PL.muted
                Column(
                    modifier = Modifier.weight(1f).selectable(current, role = Role.Tab) { go(i) }
                        .padding(horizontal = 2.dp).heightIn(min = 68.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(44.dp, 3.dp).background(if (current) color else Color.Transparent))
                    Spacer(Modifier.height(9.dp))
                    Icon(icons[i], null, Modifier.size(24.dp), tint = color)
                    Text(label, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                        lineHeight = 18.sp, color = color, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 3.dp, bottom = 10.dp))
                }
            }
        }
    }
}

/** Four short pitch markings, independent of the device's refresh rate. */
@Composable
internal fun PitchLines(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val tint = PL.gold.copy(alpha = 0.18f)
        val pen = 1.2.dp.toPx()
        val x = size.width * .68f
        val y = size.height * .5f
        val r = size.minDimension * .37f
        val slant = size.height * .22f
        drawLine(tint, Offset(x + slant, 0f), Offset(x - slant, size.height), pen)
        drawCircle(tint, r, Offset(x,y), style = androidx.compose.ui.graphics.drawscope.Stroke(pen))
        drawCircle(PL.gold, 2.4.dp.toPx(), Offset(x,y))
        drawLine(tint, Offset(0f, size.height*.18f), Offset(size.width, size.height*.18f), pen)
    }
}

@Composable
internal fun MatchBanner(title: String, connected: Boolean, elapsed: String, header: @Composable () -> Unit) {
    val compact = LocalDensity.current.fontScale > 1.25f
    Box(Modifier.fillMaxWidth().background(PL.bg)) {
        Image(painterResource(R.drawable.match_stadium), null, Modifier.matchParentSize(),
            contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            0f to Color(0xED080D11), .52f to Color(0x60091419), 1f to Color(0x00091419)
        )))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to PL.bg, .40f to Color.Transparent, .64f to Color.Transparent, 1f to PL.bg
        )))
        Canvas(Modifier.matchParentSize()) {
            // A sweep follows the stadium roof and leads into the pitch.
            val w = size.width
            val h = size.height
            val arc = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * .55f, h * .91f)
                cubicTo(w * .83f, h * .83f, w * 1.09f, h * .53f, w * 1.05f, h * .25f)
                cubicTo(w * 1.16f, h * .52f, w * .87f, h * .85f, w * .55f, h * .91f)
                close()
            }
            drawPath(arc, Brush.horizontalGradient(.5f to Color.Transparent, .95f to PL.gold))
        }
        Column {
            header()
            Column(Modifier.padding(start = 22.dp, end = 18.dp, top = 26.dp, bottom = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(if (connected) Icons.Outlined.Link else Icons.Outlined.Wifi, null,
                        Modifier.size(18.dp), tint = PL.ink)
                    Text(if (connected) "CONNECTED  ·  $elapsed" else "WI-FI / HOTSPOT", color = PL.ink,
                        fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 1.3.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                Text(buildAnnotatedString {
                    append(title.substringBefore('\n'))
                    if ('\n' in title) withStyle(SpanStyle(color = PL.gold)) { append("\n" + title.substringAfter('\n')) }
                }, fontFamily = scoreboard, fontSize = if (compact) 40.sp else 61.sp,
                    lineHeight = if (compact) 36.sp else 54.sp, color = PL.ink,
                    letterSpacing = (-0.6).sp)
            }
        }
    }
}
