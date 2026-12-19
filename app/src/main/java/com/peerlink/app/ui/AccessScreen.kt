package com.peerlink.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.peerlink.app.R

/** Presentation only. The activity owns the timeout and access decisions. */
@Composable
internal fun AccessScreen(
    deviceId: String, time: String, input: String, error: Boolean,
    onChange: (String) -> Unit, onSubmit: () -> Unit,
) {
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().background(PL.bg).systemBarsPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Image(painterResource(R.drawable.ic_peerlink_mark), null, Modifier.size(36.dp))
            Text("PeerLink", fontWeight = FontWeight.Bold, fontSize = 24.sp, letterSpacing = (-1).sp, color = PL.ink)
        }
        Column(Modifier.padding(top = 18.dp)) {
            Text("Unlock PeerLink", color = PL.ink, fontWeight = FontWeight.Bold,
                fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-.7).sp)
            Spacer(Modifier.height(8.dp))
            Text("Enter the access key for this device before the timer runs out. After that, the app will be disabled.",
                color = PL.inkSoft, fontSize = 15.sp, lineHeight = 22.sp)
        }
        Column(Modifier.fillMaxWidth().background(PL.elevated, RoundedCornerShape(14.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Device ID", Modifier.weight(1f), color = PL.muted, fontSize = 14.sp)
                SelectionContainer {
                    Text(deviceId, color = PL.ink, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, fontSize = 18.sp)
                }
            }
            HorizontalDivider(color = PL.line)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, tint = PL.gold, modifier = Modifier.size(18.dp))
                Text("Time left", Modifier.weight(1f).padding(start = 7.dp), fontSize = 14.sp, color = PL.inkSoft)
                Text(time, color = PL.gold, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        }
        OutlinedTextField(value = input, onValueChange = onChange, modifier = Modifier.fillMaxWidth(),
            singleLine = true, isError = error, label = { Text("Access key") },
            supportingText = if (error) ({ Text("That key didn't work. Check it and try again.") }) else null,
            shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
        Button(onClick = { focus.clearFocus(); onSubmit() }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Unlock", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}

@Composable
internal fun AccessExpired() {
    Column(Modifier.fillMaxSize().background(PL.bg).systemBarsPadding()
        .verticalScroll(rememberScrollState()).padding(26.dp), verticalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.ic_peerlink_mark), null, Modifier.size(46.dp))
        Spacer(Modifier.height(24.dp))
        Text("Access expired", color = PL.ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text("The time to enter your access key has passed. PeerLink is disabled on this installation.",
            color = PL.inkSoft, fontSize = 15.sp, lineHeight = 22.sp)
    }
}
