package com.peerlink.app.ui

import android.content.Context
import com.peerlink.app.godmode.WifiMatchSupport
import com.peerlink.app.godmode.OffscreenRoomProtection
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import com.peerlink.app.BuildConfig
import com.peerlink.app.bot.BotRendering
import com.peerlink.app.bot.MatchWork
import com.peerlink.app.bot.BotHeapRecording
import com.peerlink.app.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.peerlink.app.core.AppState
import com.peerlink.app.core.CrashLogger
import com.peerlink.app.core.LiveMatchState
import com.peerlink.app.core.MatchPhase
import com.peerlink.app.core.MatchRecord
import com.peerlink.app.core.MatchResult
import com.peerlink.app.core.MatchStatRow
import com.peerlink.app.core.MatchStore
import com.peerlink.app.core.MatchTracker
import com.peerlink.app.core.PeerCoinStats
import com.peerlink.app.core.PeerInfo
import com.peerlink.app.core.PeerSessionPhase
import com.peerlink.app.core.PrimeGameplayTracker
import com.peerlink.app.core.formatCents
import com.peerlink.app.godmode.GodModeManager
import com.peerlink.app.godmode.PrimeActionFeedback
import com.peerlink.app.godmode.PrimeActionPhase
import com.peerlink.app.godmode.PrimeArtMode
import com.peerlink.app.godmode.PrimeGraphicsBackend
import com.peerlink.app.godmode.PrimeGraphicsMode
import com.peerlink.app.godmode.PrimeLinkState
import com.peerlink.app.godmode.PrimeClient
import com.peerlink.app.godmode.PrimeMemoryAggression
import com.peerlink.app.bot.BotRoomService
import com.peerlink.app.bot.BotMode
import com.peerlink.app.bot.BotPacketCounts
import com.peerlink.app.bot.PeerSlot
import com.peerlink.app.play.PlayRoomController
import com.peerlink.app.service.CallMonitorService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/* PeerLink: charcoal, warm paper, lime and violet. */
internal object PL {
    val bg        = Color(0xFF0C0F13)
    val elevated  = Color(0xFF171B21)
    val surface   = Color(0xFF1E242B)
    val ink       = Color(0xFFF6F8F6)
    val inkSoft   = Color(0xFFD0D6DE)
    val muted     = Color(0xFFA4ADBA)
    val line      = Color(0xFF292F37)
    val lineSoft  = Color(0xFF484C59)
    val gold      = Color(0xFFC1F764)
    val goldSoft  = Color(0xFFE4F8B4)
    val goldDeep  = Color(0xFF91B750)
    val green     = Color(0xFF85E9B0)
    val greenGlow = Color(0xFFA5EFDA)
    val indigo    = Color(0xFFB5A2FF)
    val indigoGlow= Color(0xFFD5C8FF)
    val red       = Color(0xFFFFA29A)
    val paper     = Color(0xFFF0F2E9)
    val paperInk  = Color(0xFF252B29)
    val paperSoft = Color(0xFF525D55)
}

// Surfaces have tonal separation; outlines are reserved for actual controls.
private fun Modifier.glass(radius: Dp = 20.dp): Modifier = this
    .clip(RoundedCornerShape(radius))
    .background(PL.surface)

// .glass-solid — opaque elevated surface variant.
private fun Modifier.glassSolid(radius: Dp = 20.dp): Modifier = this
    .clip(RoundedCornerShape(radius))
    .background(PL.surface)

class PeerLinkActions(
    val saveName: (String) -> Unit,
    val connectToPeer: (PeerInfo) -> Unit,
    val disconnect: () -> Unit,
    val isAdmin: Boolean = false,
    val tryAdminUnlock: (String) -> Boolean = { false },
    val deviceId: String = "",
    val generateKey: (String) -> String = { "" },
    val onSetupPrimeMode: () -> Unit = {},
    val openBatterySettings: () -> Unit = {},
    val exportMatchLogs: () -> Unit = {},
    val callBlockEnabled: () -> Boolean = { false },
    val setCallBlock: (Boolean) -> Unit = {},
    val startDiscovery: () -> Unit = {},
    val setMatchMarker: (Boolean) -> Unit = {},
)

@Composable
fun PeerLinkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        typography = matchTypography,
        colorScheme = darkColorScheme(
            primary = PL.gold, onPrimary = PL.bg,
            secondary = PL.indigo, onSecondary = PL.bg,
            background = PL.bg, onBackground = PL.ink,
            surface = PL.surface, onSurface = PL.ink,
            surfaceVariant = PL.elevated, outline = PL.line,
            onSurfaceVariant = PL.inkSoft, onError = PL.bg, error = PL.red
        ),
        content = content
    )
}

@Composable
fun PeerLinkScreen(
    ctx: Context,
    peers: List<PeerInfo>,
    discovery: DiscoveryUiState,
    actions: PeerLinkActions,
) {
    val prefs = remember { ctx.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE) }
    val uiScope = rememberCoroutineScope()
    LaunchedEffect(Unit) { prefs.edit().putString("transport_mode", "wifi").apply() }

    var connected by remember { mutableStateOf(AppState.isRunning.get()) }
    var sessionPhase by remember { mutableStateOf(AppState.sessionPhase.get()) }
    var sessionError by remember { mutableStateOf(AppState.sessionError.get()) }
    var tunneled by remember { mutableStateOf(AppState.tunneled.get()) }
    var passed by remember { mutableStateOf(AppState.passedThrough.get()) }
    var botSession by remember { mutableStateOf(BotMode.active) }
    var botTraffic by remember { mutableStateOf(PeerSlot.gameTraffic()) }
    var since by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentActions by rememberUpdatedState(actions)
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                connected = AppState.isRunning.get()
                since = AppState.sessionStartedElapsedMs.get()
                tunneled = AppState.tunneled.get()
                passed = AppState.passedThrough.get()
                botSession = BotMode.active
                botTraffic = PeerSlot.gameTraffic()
                sessionPhase = AppState.sessionPhase.get()
                sessionError = AppState.sessionError.get()
                delay(500L)
            }
        }
    }

    LaunchedEffect(Unit) {
        PlayRoomController.attach(BotRoomService, ctx)
        currentActions.startDiscovery()
    }

    // ── Auto-restart discovery when Wi-Fi connects ─────────────────────
    // Previously, discovery was started once at screen load. If the user
    // opened the app without a Wi-Fi connection, discovery silently failed
    // (no local IP to bind to). When Wi-Fi connected later, discovery wasn't
    // restarted — the user had to clear/force-stop/reopen the app to see
    // peers. This LaunchedEffect registers a NetworkCallback that watches
    // for Wi-Fi becoming available and re-triggers startDiscovery() when it
    // does. It skips the restart if a session is already active.
    LaunchedEffect(Unit) {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return@LaunchedEffect
            val request = android.net.NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    uiScope.launch {
                        if (!AppState.isRunning.get()) {
                            AppState.appendLog("[NET-DISC  ] Wi-Fi path available — reconciling discovery")
                            currentActions.startDiscovery()
                        }
                    }
                }
                override fun onLost(network: android.net.Network) {
                    uiScope.launch {
                        // Let ConnectivityManager promote another Wi-Fi path
                        // before resolving. If none remains, the UI moves to
                        // WAITING_FOR_WIFI instead of falsely saying "scanning".
                        delay(250L)
                        if (!AppState.isRunning.get()) currentActions.startDiscovery()
                    }
                }
            }
            cm.registerNetworkCallback(request, callback)
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        } catch (_: Throwable) {
            // If we can't register the callback, the original one-shot
            // startDiscovery() above still ran — discovery just won't
            // auto-restart on Wi-Fi connect. Not fatal.
        }
    }

    var name by rememberSaveable { mutableStateOf(prefs.getString("username", "") ?: "") }
    var adminOpen by remember { mutableStateOf(false) }
    var adminUnlockOpen by remember { mutableStateOf(false) }
    var showGeneralSettings by rememberSaveable { mutableStateOf(false) }


    val primeState by GodModeManager.state.collectAsStateWithLifecycle()
    val primeSetup by GodModeManager.setupSnapshot.collectAsStateWithLifecycle()
    // isPaired now requires PRIME_MODE_ACTIVE — previously it was true during
    // DISCOVERING, PAIRING, and PAIRED_IDLE (which includes "Bootstrap pending"),
    // making all Prime tools clickable long before PrimeServer was actually
    // running. The user reported "all the prime mode buttons turn on fully
    // clickable and am wondering did it connect or not?" — this fixes that.
    // Unpaired shortcuts open setup. Paired tools retain their individual rules.
    val primeActive = primeState == GodModeManager.State.PRIME_MODE_ACTIVE
    val primeReady = primeSetup.bootstrapped || primeSetup.pairedTrusted

    fun primeToast() = Toast.makeText(
        ctx,
        if (primeReady) "Activate Prime Mode first" else "Set up Prime Mode first",
        Toast.LENGTH_SHORT,
    ).show()

    val pager = rememberPagerState(pageCount = { 3 })
    val savedData = if (BuildConfig.DEBUG) {
        LaunchedEffect(ctx) { BotDataSelection.load(ctx) }
        BotDataSelection.state.collectAsStateWithLifecycle().value
    } else BotDataState()
    val dataPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (BuildConfig.DEBUG && uri != null) BotDataSelection.import(ctx, uri)
    }
    val matchFilesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (BuildConfig.UPDATED_ENGINE_ROOM_LAB && uri != null) BotDataSelection.importMatchFiles(ctx, uri)
    }
    BackHandler(adminOpen) { adminOpen = false }
    BackHandler(showGeneralSettings) { showGeneralSettings = false }

    Box(Modifier.fillMaxSize().background(PL.bg)) {
        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_peerlink_mark), null, Modifier.size(34.dp))
                Spacer(Modifier.width(9.dp))
                Text("PeerLink", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = PL.ink,
                    letterSpacing = (-1).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).pointerInput(actions.isAdmin) {
                        detectTapGestures(onLongPress = { if (!actions.isAdmin) adminUnlockOpen = true })
                    })
                if (pager.currentPage != 0 && connected) {
                    Icon(Icons.Outlined.Link, "Connected", tint = PL.gold)
                }
                IconButton(onClick = { showGeneralSettings = true }) {
                    Icon(Icons.Outlined.Settings, "Settings", tint = PL.ink, modifier = Modifier.size(24.dp))
                }
            }

        }
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { page ->
                if (page == 0) MainPage(
                    name, { name = it; actions.saveName(it) },
                    connected, sessionPhase, sessionError, peers, discovery, tunneled, passed, since, primeActive, primeReady, botSession, botTraffic,
                    onTapPeer = { p ->
                        if (!connected && (sessionPhase == PeerSessionPhase.IDLE || sessionPhase == PeerSessionPhase.ERROR)) {
                            actions.connectToPeer(p)
                        }
                    },
                    onDisconnect = { if (botSession) PlayRoomController.endSession() else actions.disconnect() },
                    onRetryDiscovery = actions.startDiscovery,
                    onToolToggle = { key, want ->
                        if (!primeReady) { primeToast(); false }
                        else if (primeActive && key != "calls") {
                            Toast.makeText(ctx, "Deactivate Prime Mode before changing this setting", Toast.LENGTH_SHORT).show()
                            false
                        }
                        else {
                            when (key) {
                                "shield" -> GodModeManager.setAirplaneShieldEnabled(want)
                                "calls" -> actions.setCallBlock(want)
                            }; true
                        }
                    },
                    header = header, onPrime = actions.onSetupPrimeMode,
                    callBlockOn = actions.callBlockEnabled(),
                    ctx = ctx
                ) else Column(Modifier.fillMaxSize()) {
                    header()
                    if (page == 1) CoinPage() else PlayPeerLinkPage(
                    ctx = ctx,
                    primeReady = primeReady,
                    primeActive = primeActive,
                    botSession = botSession,
                    traffic = botTraffic,
                    onExportLogs = actions.exportMatchLogs,
                    data = savedData,
                    onChooseUpdate = { dataPicker.launch(arrayOf("*/*")) },
                    onChooseMatchFiles = { matchFilesPicker.launch(arrayOf("application/zip", "application/octet-stream")) },
                    onUseInstalled = { BotDataSelection.useInstalled(ctx) },
                    onOpenPrime = actions.onSetupPrimeMode,
                )
                }
            }
            MatchNavigation(pager.currentPage) { page -> uiScope.launch { pager.animateScrollToPage(page) } }
        }

        if (adminOpen) Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable(
            indication = null, interactionSource = null) { adminOpen = false })

        SidePanel(adminOpen, false, { adminOpen = false }) { AdminMenu(ctx, actions, onOpenGeneralSettings = { adminOpen = false; showGeneralSettings = true }) }

        if (adminUnlockOpen) AdminUnlockDialog(onClose = { adminUnlockOpen = false }) { entered ->
            if (actions.tryAdminUnlock(entered)) {
                adminUnlockOpen = false; Toast.makeText(ctx, "Admin unlocked", Toast.LENGTH_SHORT).show(); true
            } else false
        }

        if (showGeneralSettings) {
            GeneralSettingsOverlay(
                primeReady = primeReady,
                primeActive = primeActive,
                onBack = { showGeneralSettings = false },
                onSetupPrime = actions.onSetupPrimeMode,
                onBatterySettings = actions.openBatterySettings,
                onExportLogs = actions.exportMatchLogs,
                onOpenDiagnostics = { showGeneralSettings = false; adminOpen = true },
                onMatchMarker = actions.setMatchMarker,
                ctx = ctx,
            )
        }

    }
}

@Composable
private fun MainPage(
    name: String, onName: (String) -> Unit,
    connected: Boolean, sessionPhase: PeerSessionPhase, sessionError: String?,
    peers: List<PeerInfo>, discovery: DiscoveryUiState,
    tunneled: Long, passed: Long,
    since: Long, primeActive: Boolean, primeReady: Boolean,
    botSession: Boolean, botTraffic: BotPacketCounts,
    onTapPeer: (PeerInfo) -> Unit, onDisconnect: () -> Unit,
    onRetryDiscovery: () -> Unit, onPrime: () -> Unit, header: @Composable () -> Unit,
    onToolToggle: (String, Boolean) -> Boolean, callBlockOn: Boolean,
    ctx: Context,
) {
    val openGame = rememberWifiGameLauncher(ctx)
    val displayStatus by OffscreenRoomProtection.status.collectAsStateWithLifecycle()
    val liveMatch by MatchTracker.state.collectAsStateWithLifecycle()
    val connectionPending = sessionPhase == PeerSessionPhase.PAIRING ||
        sessionPhase == PeerSessionPhase.STARTING_TUNNEL ||
        sessionPhase == PeerSessionPhase.VERIFYING_PATH ||
        sessionPhase == PeerSessionPhase.STOPPING
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("home-list"),
        contentPadding = PaddingValues(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "connection") {
            ConnectionCore(connected, sessionPhase, sessionError, since, openGame, header, botSession)
            if (!connected && !connectionPending) Column(Modifier.padding(horizontal = 22.dp)) { NameRow(name, onName) }
            if (connected && primeActive && displayStatus.isNotBlank()) {
                Text(displayStatus, color = PL.muted, fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp).testTag("wifi-display-status"))
            }
        }
        if (connected) {
            item(key = "traffic") {
                if (botSession) BotTrafficCard(botTraffic) else Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard(Modifier.weight(1f), "Game packets", tunneled, PL.green)
                    StatCard(Modifier.weight(1f), "Other packets", passed, PL.gold)
                }
            }
            item(key = "disconnect") {
                Box(Modifier.padding(horizontal = 22.dp)) { DisconnectCard(AppState.connectedPeerName.ifBlank { "Player" }, onDisconnect) }
            }
        } else if (connectionPending) {
            item(key = "progress") { Box(Modifier.padding(horizontal = 22.dp)) { ConnectionProgressCard(sessionPhase, onDisconnect) } }
        } else {
            item(key = "players-title") {
                Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 18.dp, top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Nearby players", color = PL.ink, fontSize = 20.sp, letterSpacing = (-0.55).sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetryDiscovery, contentPadding = PaddingValues(3.dp)) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Refresh")
                    }
                }
            }
            if (peers.isEmpty()) item(key = "no-players") { EmptyPeers(discovery) }
            items(peers.distinctBy { it.ip }, key = { "peer:${it.ip}" }) { peer ->
                PeerRow(peer, onTap = { onTapPeer(peer) })
            }
        }
        if (liveMatch.phase == MatchPhase.LIVE) {
            item(key = "match") { Box(Modifier.padding(horizontal = 22.dp)) { LiveScoreStrip(liveMatch) } }
        }
        item(key = "prime") {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp, start = 22.dp, end = 22.dp)) {
                HorizontalDivider(color = PL.line)
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onPrime)
                    .padding(vertical = 17.dp).testTag("home-prime"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bolt, null, tint = PL.gold, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Prime Mode", color = PL.ink, fontSize = 18.sp, letterSpacing = (-0.45).sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(if (primeActive) "Active" else if (primeReady) "Manage" else "Set up",
                        color = if (primeActive) PL.green else PL.inkSoft, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Icon(Icons.Rounded.ChevronRight, null, tint = PL.muted, modifier = Modifier.size(19.dp))
                }
                PrimeDeck(primeReady, primeActive, callBlockOn, onToolToggle, onPrime,
                    canClear = !connected && !connectionPending)
            }
        }
    }
}

@Composable
private fun DisconnectCard(peerName: String, onDisconnect: () -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Playing with", color = PL.muted, fontSize = 12.sp)
            Text(peerName, color = PL.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = { confirm = true }) { Text("Disconnect", color = PL.red) }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("End this connection?") },
        text = { Text("Disconnecting during a match can interrupt the game for both players.") },
        confirmButton = { TextButton(onClick = { confirm = false; onDisconnect() }) { Text("Disconnect", color = PL.red) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep playing") } },
    )
}

/* ─── Components ─── */
@Composable private fun DarkCard(modifier: Modifier = Modifier, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = modifier.glass(20.dp).padding(padding), content = content)
}

@Composable private fun SectionTitle(t: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = PL.muted, letterSpacing = 1.8.sp, modifier = Modifier.padding(start = 4.dp))
        Box(Modifier.weight(1f).height(1.dp).background(Brush.horizontalGradient(listOf(PL.line, Color.Transparent))))
    }
}

@Composable private fun NameRow(name: String, onSave: (String) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(name) { mutableStateOf(name) }
    BackHandler(enabled = editing) { editing = false }
    if (editing) {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= 18) draft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Player name") },
                supportingText = { Text("Visible to nearby players  ·  ${draft.length}/18") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
            )
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { editing = false }) { Text("Cancel") }
                Button(enabled = draft.isNotBlank(), onClick = { onSave(draft.trim()); editing = false },
                    shape = RoundedCornerShape(10.dp)) { Text("Save") }
            }
        }
        HorizontalDivider(color = PL.line)
        return
    }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Edit player name") {
        draft = name
        editing = true
    }.heightIn(min = 56.dp).padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.PersonOutline, null, tint = PL.muted, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        Text("Playing as", fontSize = 14.sp, color = PL.muted, lineHeight = 19.sp)
        Spacer(Modifier.width(6.dp))
        Text(name.ifBlank { "Choose name" }, fontSize = 14.sp, color = PL.ink,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(9.dp))
        Icon(Icons.Outlined.Edit, "Edit player name", tint = PL.muted, modifier = Modifier.size(16.dp))
    }
    HorizontalDivider(color = PL.line)

}

@Composable private fun ConnectionCore(
    connected: Boolean, phase: PeerSessionPhase, error: String?,
    since: Long,
    onOpenGame: () -> Unit, header: @Composable () -> Unit, botSession: Boolean,
) {
    val owner = LocalLifecycleOwner.current
    var elapsed by remember { mutableStateOf("00:00") }
    LaunchedEffect(since, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (since > 0L) {
                val seconds = ((android.os.SystemClock.elapsedRealtime() - since).coerceAtLeast(0L) / 1000L)
                elapsed = "%02d:%02d".format(seconds / 60L, seconds % 60L)
                delay(1_000L)
            }
            elapsed = "00:00"
        }
    }
    val title = if (botSession && connected) "BOT\nROOM" else when (phase) {
        PeerSessionPhase.IDLE -> "LOCAL\nMATCH"
        PeerSessionPhase.PAIRING -> "PAIRING"
        PeerSessionPhase.STARTING_TUNNEL -> "SETTING UP"
        PeerSessionPhase.VERIFYING_PATH -> "CHECKING\nLINK"
        PeerSessionPhase.ACTIVE -> "MATCH\nREADY"
        PeerSessionPhase.STOPPING -> "CLOSING"
        PeerSessionPhase.ERROR -> "LINK FAILED"
    }
    MatchBanner(title, connected, elapsed, header)
    val message = when (phase) {
        PeerSessionPhase.ERROR -> error?.takeIf { it.isNotBlank() } ?: "Check both phones are on the same Wi-Fi or hotspot and try again."
        PeerSessionPhase.STARTING_TUNNEL -> "Allow the VPN request on both phones."
        PeerSessionPhase.ACTIVE -> if (botSession) "Open Play PeerLink for your room number." else "Start a friend match in eFootball on both phones."
        else -> null
    }
    if (message != null) Text(message, color = if (phase == PeerSessionPhase.ERROR) PL.red else PL.inkSoft,
        fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp))
    if (connected && phase == PeerSessionPhase.ACTIVE) {
        Button(onClick = onOpenGame, shape = CircleShape,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp).heightIn(min = 54.dp)) {
            Text("Open eFootball", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Icon(Icons.Rounded.NorthEast, null, Modifier.size(19.dp))
        }
    }
}

@Composable private fun StatCard(modifier: Modifier, label: String, value: Long, color: Color) {
    Column(modifier.padding(vertical = 4.dp, horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, color = PL.inkSoft)
        Text("%,d".format(value), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = color,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable private fun ConnectionProgressCard(phase: PeerSessionPhase, onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), color = PL.gold, strokeWidth = 2.dp)
        Text(if (phase == PeerSessionPhase.STOPPING) "Closing your session…" else "Keep both phones nearby…",
            color = PL.inkSoft, fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (phase != PeerSessionPhase.STOPPING) TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable private fun EmptyPeers(discovery: DiscoveryUiState) {
    val (icon, title) = when (discovery.phase) {
        DiscoveryPhase.WAITING_FOR_WIFI -> Icons.Outlined.WifiOff to "Join a Wi-Fi network"
        DiscoveryPhase.WAITING_FOR_PERMISSION -> Icons.Outlined.Lock to "Allow nearby discovery"
        DiscoveryPhase.ERROR -> Icons.Outlined.ErrorOutline to "Discovery interrupted"
        DiscoveryPhase.PAUSED -> Icons.Outlined.Pause to "Discovery paused"
        else -> Icons.Outlined.Radar to "Looking for players…"
    }
    val detail = if (discovery.canRetry && discovery.message.isNotBlank()) discovery.message
        else "Open PeerLink on both phones using the same Wi-Fi or hotspot."
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, tint = PL.gold, modifier = Modifier.size(32.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = PL.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = PL.muted, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable private fun PeerRow(peer: PeerInfo, onTap: () -> Unit) {
    val name = peer.name.ifBlank { "Nearby player" }
    Row(Modifier.fillMaxWidth()
        .clickable(role = Role.Button, onClickLabel = "Connect to $name", onClick = onTap)
        .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(50.dp).background(Brush.linearGradient(listOf(Color(0xFF40405E), Color(0xFF272636))), CircleShape)
            .border(1.dp, PL.indigo.copy(alpha = .42f), CircleShape),
            contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), fontSize = 19.sp, color = PL.indigoGlow, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(name, color = PL.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.dp).background(PL.green, CircleShape))
                Text("Available", color = PL.muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
        if (LocalDensity.current.fontScale <= 1.35f) {
            Text("Connect", fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold,
                color = PL.bg, modifier = Modifier.background(PL.gold, CircleShape)
                    .padding(horizontal = 21.dp, vertical = 11.dp))
        } else Icon(Icons.Rounded.ArrowForward, "Connect", tint = PL.gold)
    }
}

@Composable private fun PrimeDeck(
    primeReady: Boolean,
    primeActive: Boolean,
    callBlockOn: Boolean,
    onToggle: (String, Boolean) -> Boolean,
    onPrime: () -> Unit,
    canClear: Boolean,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var shield by remember(primeReady, primeActive) { mutableStateOf(GodModeManager.isAirplaneShieldEnabled()) }
    var calls by remember(callBlockOn) { mutableStateOf(callBlockOn) }
    fun clearRam() {
        if (busy || !canClear) return
        busy = true
        feedback = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { GodModeManager.clearWifiRam() }
                feedback = result.output.trim().takeLast(130).ifBlank { "Prime could not confirm the RAM check." }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = "Prime could not clear cached apps."
            } finally {
                busy = false
            }
        }
    }
    val tools = buildList {
        if (canClear) add(Tool("memory", if (busy) "Clearing…" else "Clear RAM", Icons.Outlined.Memory))
        add(Tool("shield", "Shield", Icons.Outlined.Shield))
        add(Tool("calls", "No calls", Icons.Outlined.PhoneDisabled))
    }
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tool in tools) {
            val memory = tool.key == "memory"
            val selected = if (tool.key == "calls") calls else !memory && shield
            val on = primeReady && selected && (primeActive || tool.key == "calls")
            val lit = on || (primeReady && memory)
            val action = when {
                !primeReady -> Modifier.clickable(role = Role.Button, onClickLabel = "Set up Prime Mode", onClick = onPrime)
                memory -> Modifier.clickable(role = Role.Button, enabled = !busy, onClick = ::clearRam)
                else -> Modifier.toggleable(value = selected, enabled = tool.key == "calls" || !primeActive, role = Role.Switch) { want ->
                    if (onToggle(tool.key, want)) {
                        if (tool.key == "calls") calls = want else shield = want
                    }
                }
            }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).then(action)
                .then(if (memory && primeReady) Modifier.testTag("wifi-clear-ram") else Modifier)
                .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(56.dp).background(if (lit) PL.gold.copy(alpha = .1f) else PL.elevated, CircleShape)
                    .border(1.dp, if (lit) PL.gold.copy(alpha = .4f) else PL.line, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(tool.icon, null, tint = if (lit) PL.gold else PL.inkSoft, modifier = Modifier.size(25.dp))
                }
                Spacer(Modifier.height(9.dp))
                Text(tool.label, color = PL.ink, fontSize = 13.sp, lineHeight = 18.sp,
                    textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
                if (primeReady && !memory) Text(if (on) "On" else if (selected) "Ready" else "Off",
                    fontSize = 12.sp, lineHeight = 17.sp, color = if (on) PL.gold else PL.muted)
            }
        }
    }
    if (primeReady && canClear && feedback.isNotEmpty()) Text(feedback, color = PL.muted,
        fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 8.dp))
}

private data class Tool(val key: String, val label: String, val icon: ImageVector)

/* ─── PeerCoin ledger ─── */
@Composable private fun CoinPage() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val live by MatchTracker.state.collectAsStateWithLifecycle()
    var stats by remember { mutableStateOf(PeerCoinStats(emptyList())) }
    LaunchedEffect(live.lastCompleted?.id) {
        stats = withContext(Dispatchers.IO) {
            runCatching { MatchStore.stats(context) }.getOrDefault(stats)
        }
    }
    val me = remember {
        context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE)
            .getString("username", "")?.trim().orEmpty().ifBlank { "You" }
    }
    val history = remember(stats.records) { stats.records.sortedByDescending { it.endedAtMs } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Your activity", color = PL.ink, fontSize = 25.sp, lineHeight = 32.sp,
            fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
        MatchHeroCard(live, me, history.firstOrNull())
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth()) {
                PitchLines(Modifier.matchParentSize().padding(start = 90.dp))
                Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                    listOf(PL.bg, PL.bg.copy(alpha = .8f), Color.Transparent))))
                Column(Modifier.padding(vertical = 18.dp)) {
                    Text("PEERCOINS", fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold,
                        color = PL.gold, letterSpacing = 1.3.sp)
                    Text(formatCents(stats.balanceCents), fontFamily = scoreboard, fontSize = 46.sp,
                        lineHeight = 50.sp, color = PL.ink)
                }
            }
            HorizontalDivider(color = PL.line)
            Row(Modifier.fillMaxWidth()) {
                CoinTile(Modifier.weight(1f), "Played", stats.matchCount.toString(), PL.ink)
                CoinTile(Modifier.weight(1f), "Won", stats.wins.toString(), PL.gold)
                CoinTile(Modifier.weight(1f), "Drawn", stats.draws.toString(), PL.ink)
                CoinTile(Modifier.weight(1f), "Lost", stats.losses.toString(), PL.ink)
            }
        }
        Text("Only verified eFootball results count toward your record and PeerCoin balance.",
            fontSize = 13.sp, color = PL.muted, lineHeight = 19.sp)
        HorizontalDivider(color = PL.line)
        Text("Match history", color = PL.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
        if (history.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 15.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.ReceiptLong, null, tint = PL.muted, modifier = Modifier.size(32.dp))
                Spacer(Modifier.height(12.dp))
                Text("No matches yet", color = PL.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text("Your results will appear here after your first match.", color = PL.muted,
                    textAlign = TextAlign.Center, fontSize = 14.sp, lineHeight = 21.sp)
            }
        }
        history.take(8).forEach { match ->
            MatchHistoryCard(match)
        }
    }
}

/* ─── Match hero: live or latest completed match, stats pinned ─── */
@Composable private fun MatchHeroCard(live: LiveMatchState, me: String, lastMatch: MatchRecord?) {
    val liveActive = live.phase != MatchPhase.NO_MATCH
    if (!liveActive && lastMatch == null) return
    var expanded by rememberSaveable { mutableStateOf(false) }

    val opponent = (if (liveActive) live.opponentName else lastMatch?.opponentName.orEmpty()).ifBlank { "Opponent" }
    val home = if (liveActive) live.myGoals else lastMatch?.myGoals ?: 0
    val away = if (liveActive) live.opponentGoals else lastMatch?.opponentGoals ?: 0
    val rows = if (liveActive) live.stats?.rows ?: live.lastCompleted?.stats?.rows else lastMatch?.stats?.rows
    val finished = !liveActive && lastMatch != null

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(PL.elevated)
            .padding(20.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (liveActive) LivePhaseBadge(live.phase) else if (lastMatch != null) ResultPill(lastMatch.result)
            Spacer(Modifier.weight(1f))
            Text(
                if (liveActive) live.statusNote.ifBlank { "In progress" }
                else java.text.SimpleDateFormat("MMM d · HH:mm", java.util.Locale.getDefault()).format(java.util.Date(lastMatch!!.endedAtMs)),
                fontSize = 11.sp, color = PL.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        // Names sit on their own line above the score, so a long name can no
        // longer squeeze the scoreboard into an unreadable sliver.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(me, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = PL.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(opponent, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = PL.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(3.dp))
        Row(Modifier.fillMaxWidth()) {
            Text("YOU", fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = PL.indigoGlow,
                letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
            Text("OPPONENT", fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = PL.gold,
                letterSpacing = 1.2.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(16.dp))
        // Score gets the full width to itself — nothing competes for the space.
        Crossfade(targetState = "$home – $away", label = "heroScore") { score ->
            Text(score, fontSize = 52.sp, lineHeight = 56.sp, fontFamily = scoreboard, color = PL.ink,
                letterSpacing = (-2).sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
        if (finished && lastMatch != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = when (lastMatch.result) {
                    MatchResult.WIN -> "Victory — nice one"
                    MatchResult.LOSS -> "Defeat — take the rematch"
                    MatchResult.DRAW -> "All square"
                } + (if (lastMatch.settledReward.totalCents != 0L) "  ·  " +
                    (if (lastMatch.settledReward.totalCents > 0) "+" else "") +
                    formatCents(lastMatch.settledReward.totalCents) else ""),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = when (lastMatch.result) { MatchResult.WIN -> PL.green; MatchResult.LOSS -> PL.red; MatchResult.DRAW -> PL.gold },
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
        if (!rows.isNullOrEmpty()) {
            Spacer(Modifier.height(12.dp))
            val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "heroChevron")
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { expanded = !expanded }.padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Match statistics", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = PL.inkSoft)
                Spacer(Modifier.weight(1f))
                Icon(Icons.Rounded.ExpandMore, null, tint = PL.muted, modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rotation })
            }
            AnimatedVisibility(visible = expanded) { StatsTable(rows) }
        }
    }
}

@Composable private fun LivePhaseBadge(phase: MatchPhase) {
    val label = when (phase) { MatchPhase.LIVE -> "LIVE"; MatchPhase.SEALED -> "SEALED"; else -> "WAITING" }
    val color = if (phase == MatchPhase.LIVE) PL.green else PL.gold
    val pulse = rememberInfiniteTransition(label = "livePulse")
    val alpha by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "liveAlpha")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(color.copy(alpha = alpha), CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = color, letterSpacing = 1.4.sp)
    }
}

@Composable private fun ResultPill(result: MatchResult) {
    val (label, color) = when (result) {
        MatchResult.WIN -> "WIN" to PL.green
        MatchResult.LOSS -> "LOSS" to PL.red
        MatchResult.DRAW -> "DRAW" to PL.gold
    }
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) { Text(label, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = color, letterSpacing = 1.2.sp) }
}

/* ─── Stats with comparison bars — pinned, they never vanish ─── */
@Composable private fun StatsTable(rows: List<MatchStatRow>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        if (rows.size < 13) Text("${rows.size} of 13 stats read", color = PL.muted, fontSize = 11.sp)
        rows.forEach { row ->
            val total = (row.home + row.away).coerceAtLeast(1)
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${row.home}", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = if (row.home >= row.away) PL.indigoGlow else PL.muted, modifier = Modifier.widthIn(min = 30.dp))
                    Text(statLabel(row.name), fontSize = 11.sp, color = PL.inkSoft, modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${row.away}", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = if (row.away >= row.home) PL.gold else PL.muted, modifier = Modifier.widthIn(min = 30.dp), textAlign = TextAlign.End)
                }
                Spacer(Modifier.height(3.dp))
                Row(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(PL.bg)) {
                    val homeW = row.home.toFloat() / total
                    if (homeW > 0f) Box(Modifier.weight(homeW.coerceIn(0.02f, 1f)).fillMaxHeight().background(PL.indigo))
                    if (homeW < 1f) Box(Modifier.weight((1f - homeW).coerceIn(0.02f, 1f)).fillMaxHeight().background(PL.gold.copy(alpha = 0.55f)))
                }
            }
        }
        Text("Left = home side · right = away side", fontSize = 9.sp, color = PL.muted,
            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}

/* ─── Match history cards: names, score, result, tap for stats ─── */
@Composable private fun MatchHistoryCard(match: MatchRecord) {
    var expanded by rememberSaveable(match.id) { mutableStateOf(false) }
    val rows = match.stats?.rows
    DarkCard(padding = 14.dp) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { expanded = !expanded }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ResultPill(match.result)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("vs ${match.opponentName.ifBlank { "Opponent" }}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = PL.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    // Date and settlement status get one line each, so neither
                    // phrase is ever broken in half by the column width.
                    Text(
                        java.text.SimpleDateFormat("MMM d · HH:mm", java.util.Locale.getDefault()).format(java.util.Date(match.endedAtMs)),
                        fontSize = 11.sp, color = PL.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (match.confirmed) "Verified and settled" else (match.settlementNote ?: "Unverified — no coins"),
                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        color = if (match.confirmed) PL.green else PL.gold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text("${match.myGoals} – ${match.opponentGoals}", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = PL.ink)
                    if (match.settledReward.totalCents != 0L) {
                        Text(
                            (if (match.settledReward.totalCents > 0) "+" else "") + formatCents(match.settledReward.totalCents),
                            fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            color = if (match.settledReward.totalCents > 0) PL.green else PL.red,
                        )
                    }
                }
            }
            AnimatedVisibility(visible = expanded) {
                if (!rows.isNullOrEmpty()) {
                    Column { Spacer(Modifier.height(10.dp)); StatsTable(rows) }
                } else {
                    Text("No stats captured for this match.", fontSize = 11.sp, color = PL.muted, modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
    }
}

private fun statLabel(name: String): String = when (name) {
    "Possession" -> "Possession"
    "TotalShots" -> "Total shots"
    "ShotsOnTarget" -> "Shots on target"
    "Fouls" -> "Fouls"
    "Offsides" -> "Offsides"
    "CornerKicks" -> "Corners"
    "FreeKicks" -> "Free kicks"
    "Passes" -> "Passes"
    "SuccessfulPasses" -> "Successful passes"
    "Crosses" -> "Crosses"
    "Interceptions" -> "Interceptions"
    "Tackles" -> "Tackles"
    "Saves" -> "Saves"
    else -> name
}

@Composable private fun LiveScoreStrip(state: LiveMatchState) {
    LiveScoreContent(
        state,
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(PL.green.copy(alpha = 0.08f))
            .border(1.dp, PL.green.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
    )
}

@Composable private fun LiveScoreContent(state: LiveMatchState, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (state.phase) {
                MatchPhase.LIVE -> "LIVE"
                MatchPhase.SEALED -> "SEALED"
                else -> "WAITING"
            },
            fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = PL.green
        )
        Spacer(Modifier.weight(1f))
        val score = "You ${state.myGoals} – ${state.opponentGoals}"
        Text("$score ${state.opponentName.ifBlank { "Opponent" }}", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = PL.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable private fun CoinTile(m: Modifier, label: String, value: String, c: Color) {
    Column(m.padding(vertical = 12.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text(value, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = c)
            Text(label, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = PL.muted)
        }
    }
}



@Composable private fun SidePanel(open: Boolean, fromLeft: Boolean, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(open, enter = slideInHorizontally(tween(360)) { if (fromLeft) -it else it },
        exit = slideOutHorizontally(tween(300)) { if (fromLeft) -it else it }, modifier = Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            if (!fromLeft) Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxHeight().fillMaxWidth(0.92f).statusBarsPadding()
                .shadow(30.dp, if (fromLeft) RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp) else RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp), clip = false)
                .clip(if (fromLeft) RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp) else RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp))
                .background(PL.elevated)
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.06f),
                    shape = if (fromLeft) RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp) else RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
                )
            ) {
                Column(Modifier.navigationBarsPadding().padding(20.dp).verticalScroll(rememberScrollState())) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close panel", tint = PL.inkSoft) }
                    }
                    content()
                }
            }
            if (fromLeft) Spacer(Modifier.weight(1f))
        }
    }
}
/* ─── General Settings: the settings page, opened from the gear panel ─── */
@Composable
private fun GeneralSettingsOverlay(
    primeReady: Boolean,
    primeActive: Boolean,
    onBack: () -> Unit,
    onSetupPrime: () -> Unit,
    onBatterySettings: () -> Unit,
    onExportLogs: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onMatchMarker: (Boolean) -> Unit,
    ctx: Context,
) {
    Box(Modifier.fillMaxSize().background(PL.bg)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("settings-screen"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back", tint = PL.ink) }
                Text("Settings", color = PL.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.weight(1f)) {
                SettingsPage(
                    primeReady = primeReady,
                    primeActive = primeActive,
                    onSetupPrime = onSetupPrime,
                    onBatterySettings = onBatterySettings,
                    onExportLogs = onExportLogs,
                    onOpenDiagnostics = onOpenDiagnostics,
                    onMatchMarker = onMatchMarker,
                    ctx = ctx,
                )
            }
        }
    }
}

@Composable
private fun SettingsPage(
    primeReady: Boolean,
    primeActive: Boolean,
    onSetupPrime: () -> Unit,
    onBatterySettings: () -> Unit,
    onExportLogs: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onMatchMarker: (Boolean) -> Unit,
    ctx: Context,
) {
    var markerEnabled by remember { mutableStateOf(false) }
    val sustainedMatchSupported = remember(ctx) {
        ctx.getSystemService(android.os.PowerManager::class.java)?.isSustainedPerformanceModeSupported == true
    }
    val roomPrefs = remember(ctx) { ctx.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE) }
    val autoSideKey = com.peerlink.app.service.OpeningRoles.ENABLED
    val networkSideKey = com.peerlink.app.service.OpeningRoles.NETWORK_ONLY
    var autoSides by remember {
        mutableStateOf(roomPrefs.getBoolean(autoSideKey, false) && !roomPrefs.getBoolean(networkSideKey, false))
    }
    var wifiDisplay by remember(ctx) { mutableStateOf(roomPrefs.getBoolean(OffscreenRoomProtection.ENABLED, true)) }
    var recordPackets by remember(ctx) { mutableStateOf(roomPrefs.getBoolean(WifiMatchSupport.CAPTURE, false)) }
    val sustainedKey = com.peerlink.app.godmode.RoomDisplayActivity.SUSTAINED_MATCH_PREF
    var sustainedMatch by remember(ctx) { mutableStateOf(roomPrefs.getBoolean(sustainedKey, false)) }
    var skipBotPitch by remember { mutableStateOf(BotRendering.skipPitch(ctx)) }
    var reducedMatchWork by remember(ctx) { mutableStateOf(MatchWork.reduced(ctx)) }
    val showSingleWorker = remember(ctx) { MatchWork.singleAvailable(ctx) }
    var lightGraphics by remember(ctx) { mutableStateOf(MatchWork.lightGraphics(ctx)) }
    var efficient by remember(ctx) { mutableStateOf(MatchWork.efficient(ctx)) }
    var frameRest by remember(ctx) { mutableStateOf(MatchWork.frameRest(ctx)) }
    var singleWorker by remember(ctx) { mutableStateOf(MatchWork.single(ctx)) }
    var balanceWorkers by remember(ctx) { mutableStateOf(MatchWork.balance(ctx)) }
    var extraSetupTime by remember(ctx) { mutableStateOf(MatchWork.extraSetupTime(ctx)) }
    var trimBotMedia by remember(ctx) { mutableStateOf(MatchWork.trimMedia(ctx)) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            markerEnabled = ctx.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE)
                .getBoolean("match_marker_enabled", true) && android.provider.Settings.canDrawOverlays(ctx)
        }
    }
    var whistleOpen by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize().testTag("settings-list"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "prime") {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(Icons.Rounded.Bolt, null, tint = PL.gold, modifier = Modifier.size(24.dp))
                    Text("Prime Mode", fontSize = 20.sp, color = PL.ink, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f), letterSpacing = (-0.5).sp)
                    Text(if (primeActive) "Active" else if (primeReady) "Paired" else "Optional",
                        color = if (primeActive) PL.green else PL.muted, fontSize = 12.sp)
                }
                Text("Manage RAM, limit interruptions and keep your Wi-Fi session active during play.",
                    color = PL.inkSoft, fontSize = 14.sp, lineHeight = 20.sp)
                Button(onClick = onSetupPrime, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("settings-prime"),
                    shape = CircleShape) {
                    Text(if (primeReady || primeActive) "Open Prime Mode" else "Set up Prime Mode",
                        Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp))
                }
            }
        }
        item(key = "phone-label") { SettingsSectionLabel("ON YOUR PHONE") }
        item(key = "phone") {
            SettingsGroup {
                SettingsActionRow(Icons.Rounded.BatterySaver, "Battery settings", "Help PeerLink stay available in the background", onBatterySettings)
                HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 34.dp))
                MatchSetting(Icons.Rounded.SwapHoriz, "Automatic screen reader",
                    "With Prime Mode, read Home and Away, the clock and final stats from eFootball on screen. Images stay on this phone. Enable on both phones before connecting over Wi-Fi.", autoSides) {
                    autoSides = it
                    roomPrefs.edit().putBoolean(autoSideKey, it).remove(networkSideKey).apply()
                }
                HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 34.dp))
                Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    SettingsRowIcon(Icons.Rounded.SportsSoccer)
                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                        Text("Match markers", color = PL.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Show manual side and full-time controls", color = PL.muted, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    Switch(checked = markerEnabled, onCheckedChange = {
                        markerEnabled = it && android.provider.Settings.canDrawOverlays(ctx)
                        onMatchMarker(it)
                    })
                }
            }
        }
        item(key = "match-label") { SettingsSectionLabel("MATCH EXPERIENCE") }
        item(key = "match") {
            SettingsGroup {
                MatchSetting(Icons.Rounded.Wifi, "Wi-Fi background protection",
                    "Use Prime’s off-screen display the next time you connect.", wifiDisplay) {
                    wifiDisplay = it
                    roomPrefs.edit().putBoolean(OffscreenRoomProtection.ENABLED, it).apply()
                }
                HorizontalDivider(color = PL.line)
                if (com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB) {
                    PrimeSwitchRow(
                        "Extra team setup time",
                        "Leave off for a quick start. Turn on to allow up to 95 seconds for lineup changes.",
                        extraSetupTime,
                    ) {
                        extraSetupTime = it
                        MatchWork.setExtraSetupTime(ctx, it)
                    }
                    HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                    PrimeSwitchRow("Reduce match CPU use", "Group timing logs and check background apps less often when stable. Prime may take longer to spot a new app. Applies from the next room.", reducedMatchWork) {
                        reducedMatchWork = it
                        MatchWork.setReduced(ctx, it)
                    }
                    HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                    if (showSingleWorker) {
                        PrimeSwitchRow("Rest between updates", "Let the bot sleep closer to its next update. It switches back if it wakes late repeatedly. Applies from the next room.", frameRest) {
                            frameRest = it
                            MatchWork.setFrameRest(ctx, it)
                        }
                        HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                        if (android.os.Build.VERSION.SDK_INT >= 35) {
                            PrimeSwitchRow(
                                "Prefer lower power during play",
                                "Experimental. On supported phones the bot asks Android to save power while updates are on time. Starts next room.",
                                efficient,
                            ) {
                                efficient = it
                                MatchWork.setEfficient(ctx, it)
                            }
                            HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                        }
                        if (singleWorker && skipBotPitch) {
                            PrimeSwitchRow("Lighter bot graphics", "Use fewer graphics threads while the bot plays. This keeps match videos running on the normal clock. Applies to the next room.", lightGraphics) {
                                lightGraphics = it
                                MatchWork.setLightGraphics(ctx, it)
                            }
                            HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                        }
                        PrimeSwitchRow("One match worker", "Experimental. Start the bot with one worker for match calculations. Heavy plays may take longer. Replaces worker balancing and the media test. Close the room and start a new one to apply.", singleWorker) {
                            singleWorker = it
                            MatchWork.setSingle(ctx, it)
                        }
                        HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                    }
                    if (!singleWorker) {
                        PrimeSwitchRow("Trim bot audio and video", "Experimental. Compare CPU use with and without lighter media processing during play. Applies from the next room.", trimBotMedia) {
                            trimBotMedia = it
                            MatchWork.setTrimMedia(ctx, it)
                        }
                        HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                        PrimeSwitchRow("Balance bot workers", "Experimental. When play falls behind, try matching eight workers to the match thread’s priority. Reverts if timing fails to improve.", balanceWorkers) {
                            balanceWorkers = it
                            MatchWork.setBalance(ctx, it)
                        }
                        if (trimBotMedia && balanceWorkers) {
                            Text("Worker balancing can start once PeerLink switches the media settings back after an unsuccessful test.", color = PL.muted, fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
                        }
                        HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                    }
                    if (sustainedMatchSupported) {
                        PrimeSwitchRow("Sustained match performance", "Let Android balance speed and heat while the Prime room display is active. Applies from the next room.", sustainedMatch) {
                            sustainedMatch = it
                            roomPrefs.edit().putBoolean(sustainedKey, it).apply()
                        }
                        HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                    }
                    PrimeSwitchRow("Skip bot pitch drawing", "Skip drawing the bot’s hidden pitch during play. Applies to the next match.", skipBotPitch) {
                        skipBotPitch = it
                        BotRendering.setSkipPitch(ctx, it)
                    }
                    HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 62.dp))
                }
                HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 34.dp))
                MatchSetting(Icons.Rounded.Description, "Detailed packet recording",
                    "Save packet contents for diagnostics on future connections. May include sensitive data and use extra storage.", recordPackets) {
                    recordPackets = it
                    roomPrefs.edit().putBoolean(WifiMatchSupport.CAPTURE, it).apply()
                }
                HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 34.dp))
                SettingsActionRow(Icons.Rounded.GraphicEq, "Whistle sounds", "Record and listen to a test", { whistleOpen = !whistleOpen },
                    if (whistleOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore)
                AnimatedVisibility(whistleOpen) {
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { WhistleSoundsBody(ctx) }
                }
                HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 34.dp))
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
                    SettingsRowIcon(Icons.Rounded.Star)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("PeerCoins", color = PL.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Earn coins from matches verified on the eFootball result screen.", color = PL.muted, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        }
        item(key = "help-label") { SettingsSectionLabel("HELP & DIAGNOSTICS") }
        item(key = "help") {
            SettingsGroup {
                SettingsActionRow(Icons.Rounded.Download, "Export match logs", "Save a copy to share when you need help", onExportLogs)
                HorizontalDivider(color = PL.line, modifier = Modifier.padding(start = 34.dp))
                SettingsActionRow(Icons.Rounded.Description, "Crash logs & advanced", "View crash reports and additional tools", onOpenDiagnostics)
            }
        }
    }
}

@Composable private fun SettingsSectionLabel(label: String) {
    Text(label, color = PL.gold, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 1.3.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), content = content)
}

@Composable private fun SettingsRowIcon(icon: ImageVector) {
    Icon(icon, null, tint = PL.inkSoft, modifier = Modifier.size(22.dp))
}

@Composable private fun MatchSetting(
    icon: ImageVector, title: String, detail: String, selected: Boolean, onToggle: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().toggleable(selected, role = Role.Switch, onValueChange = onToggle)
        .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsRowIcon(icon)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, color = PL.ink, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = PL.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Switch(checked = selected, onCheckedChange = null,
            colors = SwitchDefaults.colors(checkedThumbColor = PL.paperInk, checkedTrackColor = PL.gold))
    }
}

@Composable private fun SettingsActionRow(
    icon: ImageVector, title: String, detail: String, onClick: () -> Unit,
    trailing: ImageVector = Icons.Rounded.ArrowForward,
) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SettingsRowIcon(icon)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, color = PL.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = PL.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Icon(trailing, null, tint = PL.muted, modifier = Modifier.size(18.dp))
    }
}

private fun whistleDir(ctx: Context): java.io.File =
    java.io.File(ctx.filesDir, "whistle").apply { mkdirs() }

private fun whistleFiles(ctx: Context): List<java.io.File> =
    whistleDir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".wav") }
        ?.sortedByDescending { it.name } ?: emptyList()

/**
 * Settings → Whistle sounds.
 *
 * Runs the popup-free Prime audio probe (shell loop-back tap, no microphone,
 * no MediaProjection dialog), saves what was heard as a WAV so the user can
 * play it back with their own ears and confirm the export zip contains a
 * real whistle — not silence. Auto-tries three capture variants and keeps
 * the first one that carries an audible signal.
 */
@Composable private fun WhistleSoundsBody(ctx: Context) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Ready — open eFootball with sound on, then record.") }
    var busy by remember { mutableStateOf(false) }
    var playingName by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf(whistleFiles(ctx)) }
    val player = remember { mutableStateOf<android.media.MediaPlayer?>(null) }

    fun stopPlayback() {
        player.value?.let { mp ->
            try { mp.stop() } catch (_: Throwable) { }
            mp.release()
        }
        player.value = null
        playingName = null
    }

    Para("Listens to the app's own audio wire inside the phone \u2014 not the microphone \u2014 so sounds from the room, the TV or another app can never pass for the referee's whistle. Nothing is recorded unless you press the button.")
    Spacer(Modifier.height(6.dp))
    Para("How to test: open eFootball so sound is playing, press Record, and leave it for 10 seconds. Then press \u25B6 on the saved line to hear exactly what was captured.")
    Spacer(Modifier.height(8.dp))
    GhostBtn(if (busy) "Recording\u2026" else "Record 10-second test", Icons.Rounded.FiberManualRecord) {
        if (busy) return@GhostBtn
        busy = true
        status = "Recording 10 seconds\u2026"
        scope.launch {
            try {
                status = withContext(Dispatchers.IO) { runWhistleProbeChain(ctx) }
            } catch (t: Throwable) {
                status = "Failed: ${t.message}"
                AppState.appendLog("[WHISTLE] probe crashed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                busy = false
                files = whistleFiles(ctx)
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(status, color = PL.inkSoft, fontSize = 12.sp, lineHeight = 16.sp)
    Spacer(Modifier.height(4.dp))
    if (files.isEmpty()) {
        Text("No recordings yet", color = PL.muted, fontSize = 12.sp)
    }
    files.forEach { f ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    f.name,
                    color = PL.ink,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = FontFamily.Monospace,
                )
                Text("${f.length() / 1024} KB", color = PL.muted, fontSize = 10.5.sp)
            }
            IconButton(onClick = {
                if (playingName == f.name) {
                    stopPlayback()
                } else {
                    stopPlayback()
                    try {
                        val mp = android.media.MediaPlayer()
                        mp.setDataSource(f.absolutePath)
                        mp.setOnCompletionListener { done ->
                            runCatching { done.release() }
                            if (player.value === done) {
                                player.value = null
                                playingName = null
                            }
                        }
                        mp.prepare()
                        mp.start()
                        player.value = mp
                        playingName = f.name
                    } catch (t: Throwable) {
                        AppState.appendLog("[WHISTLE] play failed: ${t.message}")
                    }
                }
            }) {
                Icon(
                    if (playingName == f.name) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (playingName == f.name) "Stop" else "Play",
                    tint = PL.ink,
                )
            }
            IconButton(onClick = {
                if (playingName == f.name) stopPlayback()
                f.delete()
                files = whistleFiles(ctx)
            }) {
                Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = PL.muted)
            }
        }
    }
}

/**
 * Try capture variants in order — plain usage mix, privileged usage mix,
 * game-uid-only mix — and keep the first result that carries real audio.
 * Returns the status line shown under the button.
 */
private fun runWhistleProbeChain(ctx: Context): String {
    val variants = listOf(
        "usage" to "game + media audio",
        "usage_priv" to "privileged mix",
        "uid" to "eFootball audio only",
    )
    var lastError = ""
    for ((variant, label) in variants) {
        val probe = PrimeClient.audioProbe(10, variant)
            ?: return "Prime not reachable \u2014 activate Prime Mode first"
        val h = probe.header
        val sdk = h.optInt("sdk", -1)
        // audioRoutingPerm is only computed after the system context opens;
        // before that point "false" would lie — show n/a instead.
        val perm = if (h.has("audioRoutingPerm")) {
            h.optBoolean("audioRoutingPerm", false).toString()
        } else {
            "n/a"
        }
        if (!h.optBoolean("ok", false)) {
            val err = h.optString("error", "?") + " " + h.optString("detail", "")
            lastError = err
            AppState.appendLog("[WHISTLE] probe variant=$variant failed: $err (sdk=$sdk perm=$perm)")
            if (h.optString("error") == "sdk_below_13") {
                return "Needs Android 13 or newer \u2014 this phone reports $sdk"
            }
            continue
        }
        val silent = h.optBoolean("silent", true)
        AppState.appendLog(
            "[WHISTLE] probe variant=$variant ok bytes=${probe.wav.size} peak=${h.optInt("peak")} " +
                "silent=$silent sdk=$sdk perm=$perm uid=${h.optInt("uid")}",
        )
        if (!silent && probe.wav.isNotEmpty()) {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val name = "tap_${stamp}_$variant.wav"
            runCatching { java.io.File(whistleDir(ctx), name).writeBytes(probe.wav) }
                .onFailure { return "Could not save recording: ${it.message}" }
            return "Recorded ($label) \u2014 press \u25B6 to hear it"
        }
    }
    if (lastError.contains("no_system_context")) {
        return "Prime could not start the audio tap: ${lastError.trim()}"
    }
    if (lastError.contains("no_audio_routing_permission")) {
        return "Shell audio permission missing \u2014 re-activate Prime Mode"
    }
    return "Tap opened but only silence came through \u2014 make sure game sound is on while recording"
}

@Composable private fun AdminMenu(ctx: Context, actions: PeerLinkActions, onOpenGeneralSettings: () -> Unit = {}) {
    var open by remember { mutableStateOf(0) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp, start = 4.dp)) {
        Text("Admin", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = PL.ink)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.clip(RoundedCornerShape(50)).background(PL.gold.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp)) {
            Text("PRIVATE", fontSize = 8.sp, fontWeight = FontWeight.ExtraBold, color = PL.gold, letterSpacing = 1.2.sp)
        }
    }
    var devId by remember { mutableStateOf(TextFieldValue("")) }
    var key by remember { mutableStateOf("") }
    val clip = remember { ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }

    Acc(0, open, "Key Generator", "Issue an access key", Icons.Rounded.VpnKey, { open = if (open == 0) -1 else 0 }) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PL.surface).padding(12.dp)) {
            Column {
                Text("THIS DEVICE ID", fontSize = 8.5.sp, color = PL.muted, letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
                Text(actions.deviceId.ifBlank { "\u2014" }, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = PL.gold, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(PL.surface).border(1.dp, PL.line, RoundedCornerShape(11.dp)).padding(10.dp, 9.dp)) {
            BasicTextField(devId, { devId = it.copy(text = it.text.uppercase()); key = "" }, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(PL.ink, 15.sp, FontWeight.SemiBold, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(PL.gold), modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner -> Box { if (devId.text.isEmpty()) Text("Enter device ID", color = PL.muted, fontSize = 15.sp); inner() } })
        }
        Spacer(Modifier.height(10.dp))
        GhostBtn("Generate key", Icons.Rounded.Bolt) { if (devId.text.isNotBlank()) key = actions.generateKey(devId.text.trim()) }
        if (key.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PL.surface).border(1.dp, PL.gold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .clickable { clip.setPrimaryClip(android.content.ClipData.newPlainText("key", key)); Toast.makeText(ctx, "Key copied", Toast.LENGTH_SHORT).show() }
                .padding(12.dp), contentAlignment = Alignment.Center) {
                Text(key, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = PL.gold, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
            }
        }
    }

    var crashCount by remember { mutableStateOf(CrashLogger.getCrashCount(ctx)) }
    var report by remember { mutableStateOf<String?>(null) }
    Acc(1, open, "Crash Logs", "Diagnostics", Icons.Rounded.Warning, { open = if (open == 1) -1 else 1 }) {
        Text(if (crashCount > 0) "$crashCount crash${if (crashCount != 1) "es" else ""} recorded" else "No crashes recorded", fontSize = 12.5.sp, color = PL.inkSoft, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostBtn(if (report == null) "View" else "Hide", Icons.Rounded.Visibility, Modifier.weight(1f)) { report = if (report == null) (CrashLogger.getLastReport(ctx) ?: "No report") else null }
            GhostBtn("Copy", Icons.Rounded.ContentCopy, Modifier.weight(1f)) {
                val r = CrashLogger.getLastReport(ctx)
                if (r.isNullOrBlank()) Toast.makeText(ctx, "No crash report to copy", Toast.LENGTH_SHORT).show()
                else {
                    clip.setPrimaryClip(android.content.ClipData.newPlainText("crash", r))
                    Toast.makeText(ctx, "Crash log copied", Toast.LENGTH_SHORT).show()
                }
            }
            GhostBtn("Clear", Icons.Rounded.Delete, Modifier.weight(1f)) { CrashLogger.clearReport(ctx); crashCount = 0; report = null }
        }
        if (report != null) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(RoundedCornerShape(10.dp)).background(PL.surface).verticalScroll(rememberScrollState()).padding(10.dp)) {
                Text(report ?: "", fontSize = 10.sp, color = PL.inkSoft, fontFamily = FontFamily.Monospace)
            }
        }
    }

    Acc(2, open, "Match Logs", "Save & export records", Icons.Rounded.Description, { open = if (open == 2) -1 else 2 }) {
        Para("Match diagnostics are saved automatically while a session is active. Exporting does not pause the tunnel.")
        GhostBtn("Export match logs", Icons.Rounded.FileDownload) { actions.exportMatchLogs(); Toast.makeText(ctx, "Exporting\u2026", Toast.LENGTH_SHORT).show() }
    }

    Spacer(Modifier.height(4.dp))
    GhostBtn("General Settings", Icons.Rounded.Tune) { onOpenGeneralSettings() }
}

@Composable private fun AdminUnlockDialog(onClose: () -> Unit, onSubmit: (String) -> Boolean) {
    var k by remember { mutableStateOf(TextFieldValue("")) }
    var err by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose,
        title = { Text("Admin access", fontWeight = FontWeight.Bold, color = PL.ink) },
        text = { Column {
            Text("Enter the master key to unlock admin tools.", fontSize = 13.sp, color = PL.inkSoft)
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(PL.surface).border(1.5.dp, if (err) PL.red else PL.line, RoundedCornerShape(11.dp)).padding(10.dp, 9.dp)) {
                BasicTextField(k, { k = it; err = false }, singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(PL.ink, 16.sp, FontWeight.SemiBold, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(PL.gold), modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner -> Box { if (k.text.isEmpty()) Text("MASTER KEY", color = PL.muted, fontSize = 15.sp, letterSpacing = 1.sp); inner() } })
            }
            if (err) { Spacer(Modifier.height(6.dp)); Text("Incorrect key", color = PL.red, fontSize = 11.sp) }
        } },
        confirmButton = { TextButton({ if (!onSubmit(k.text)) err = true }) { Text("Unlock", color = PL.gold, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClose) { Text("Cancel", color = PL.muted) } }, containerColor = PL.surface)
}

@Composable private fun Acc(idx: Int, open: Int, title: String, sub: String, icon: ImageVector, onClick: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)
        .clip(RoundedCornerShape(16.dp)).background(PL.surface).border(1.dp, PL.line, RoundedCornerShape(16.dp))
    ) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(PL.gold.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = PL.gold, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = PL.ink)
                Text(sub, fontSize = 11.sp, color = PL.muted)
            }
            Icon(if (open == idx) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = PL.muted)
        }
        AnimatedVisibility(open == idx) { Column(Modifier.padding(15.dp, 0.dp, 15.dp, 14.dp), content = body) }
    }
}

@Composable private fun GhostBtn(label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.fillMaxWidth().clip(CircleShape)
        .background(Brush.linearGradient(listOf(PL.gold.copy(alpha = 0.16f), PL.gold.copy(alpha = 0.07f))))
        .border(1.dp, PL.gold.copy(alpha = 0.3f), CircleShape)
        .heightIn(min = 48.dp).alpha(if (enabled) 1f else 0.5f).clickable(enabled = enabled, onClick = onClick).padding(12.dp), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, tint = PL.gold, modifier = Modifier.size(16.dp))
            Text(label, color = PL.gold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

@Composable private fun Para(t: String) = Text(t, fontSize = 12.5.sp, color = PL.inkSoft, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 10.dp))
@Composable private fun Feat(t: String, d: String) = Column(Modifier.padding(bottom = 9.dp)) {
    Text(t, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = PL.ink)
    Text(d, fontSize = 11.5.sp, color = PL.muted, lineHeight = 16.sp)
}
/* ───────────── Prime Mode setup — real GodMode backend ───────────── */
@Composable
fun PrimeSetupScreen(
    ctx: Context,
    onBack: () -> Unit,
    onStartPairing: () -> Unit,
) {
    val state by GodModeManager.state.collectAsStateWithLifecycle()
    val status by GodModeManager.status.collectAsStateWithLifecycle()
    val snap by GodModeManager.setupSnapshot.collectAsStateWithLifecycle()
    val wirelessDebugAvailable by GodModeManager.wirelessDebugOn.collectAsStateWithLifecycle()
    val capabilities by GodModeManager.capabilities.collectAsStateWithLifecycle()
    val memory by GodModeManager.memorySnapshot.collectAsStateWithLifecycle()
    val frames by GodModeManager.frameStats.collectAsStateWithLifecycle()
    val primeLinkState by GodModeManager.primeLinkState.collectAsStateWithLifecycle()
    val actionFeedback by GodModeManager.actionFeedback.collectAsStateWithLifecycle()
    val gameplay by PrimeGameplayTracker.snapshot.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { GodModeManager.refreshSetupState() }
    BackHandler(onBack = onBack)

    // Only durable evidence means paired. DISCOVERING/PAIRING/ERROR are work
    // states, not proof. The old `state != NOT_PAIRED` test hid all setup
    // controls the instant the user tapped Start pairing.
    val isPaired = snap.bootstrapped || snap.pairedTrusted
    val isActive = state == GodModeManager.State.PRIME_MODE_ACTIVE
    val pairingBusy = state == GodModeManager.State.PAIRING || state == GodModeManager.State.DISCOVERING
    val activationBusy = state == GodModeManager.State.CONNECTING || state == GodModeManager.State.BOOTSTRAPPING
    val isBusy = pairingBusy || activationBusy
    var master by remember { mutableStateOf(GodModeManager.isApexMasterEnabled()) }
    var detailedRoomRecording by remember { mutableStateOf(BotHeapRecording.enabledForRooms(ctx)) }
    var instantVault by remember { mutableStateOf(GodModeManager.isInstantVaultEnabled()) }
    var memoryAggression by remember { mutableStateOf(GodModeManager.getMemoryAggression()) }
    var matchInternetHold by remember { mutableStateOf(GodModeManager.isMatchInternetHoldEnabled()) }
    var graphicsMode by remember { mutableStateOf(GodModeManager.getGraphicsMode()) }
    var renderScale by remember { mutableStateOf(GodModeManager.getRenderScale()) }
    var targetFps by remember { mutableIntStateOf(GodModeManager.getTargetFps()) }
    var artMode by remember { mutableStateOf(GodModeManager.getArtMode()) }
    var cpuGameMode by remember { mutableStateOf(GodModeManager.isCpuGameModeEnabled()) }
    var autoTuner by remember { mutableStateOf(GodModeManager.isAutoTunerEnabled()) }
    LaunchedEffect(actionFeedback.changedAtMs) {
        if (actionFeedback.changedAtMs == 0L) return@LaunchedEffect
        if (actionFeedback.action == "graphics_scale" && actionFeedback.phase == PrimeActionPhase.ERROR) {
            renderScale = GodModeManager.getRenderScale()
        }
        if (actionFeedback.phase == PrimeActionPhase.SUCCESS || actionFeedback.phase == PrimeActionPhase.ERROR) {
            val stamp = actionFeedback.changedAtMs
            delay(3_800L)
            if (GodModeManager.actionFeedback.value.changedAtMs == stamp) GodModeManager.clearActionFeedback()
        }
    }
    var showForgetConfirm by remember { mutableStateOf(false) }
    var showPairingHelp by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var shellInput by remember { mutableStateOf(TextFieldValue("")) }
    var shellOutput by remember { mutableStateOf("") }
    var shellOk by remember { mutableStateOf<Boolean?>(null) }
    var shellBusy by remember { mutableStateOf(false) }
    var ramReport by remember { mutableStateOf(GodModeManager.lastRamReport()) }
    var systemReclaim by remember { mutableStateOf(GodModeManager.lastSystemReclaim()) }
    var ramReportError by remember { mutableStateOf("") }
    var readingRam by remember { mutableStateOf(false) }
    var reclaimingSystem by remember { mutableStateOf(false) }
    val shellScope = rememberCoroutineScope()

    fun checkRam(system: Boolean) {
        if (readingRam || reclaimingSystem) return
        readingRam = !system
        reclaimingSystem = system
        ramReportError = ""
        shellScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (system) GodModeManager.trySystemReclaim() else GodModeManager.readRamReport()
                }
                if (!result.ok) ramReportError = result.output.ifBlank { "Prime could not get a response from Android." }
                else if (system) systemReclaim = result.output
                else ramReport = result.output
            } finally {
                readingRam = false
                reclaimingSystem = false
            }
        }
    }
    val (heroLabel, heroColor) = when {
        isActive && !snap.primeServerAlive -> "Prime engine offline" to PL.gold
        isActive -> "Prime Mode Active" to PL.green
        state == GodModeManager.State.PAIRED_IDLE && snap.restorePending -> "Phone settings awaiting restore" to PL.gold
        state == GodModeManager.State.PAIRED_IDLE && snap.bootstrapped -> if (snap.primeServerAlive)
            "Prime Mode Ready" to PL.green else "Prime engine offline" to PL.gold
        state == GodModeManager.State.PAIRED_IDLE -> "Paired — bootstrap pending" to PL.gold
        pairingBusy -> "Pairing in progress" to PL.indigo
        activationBusy -> "Starting Prime Mode" to PL.indigo
        state == GodModeManager.State.ERROR -> "Prime Mode Error" to PL.red
        else -> "Not set up" to PL.muted
    }

    Column(Modifier.fillMaxSize().background(PL.bg).systemBarsPadding().verticalScroll(rememberScrollState()).testTag("prime-setup-screen")) {
        Row(Modifier.fillMaxWidth().padding(12.dp, 8.dp, 16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back", tint = PL.ink) }
            Text("Prime Mode", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = PL.ink)
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {

            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.size(7.dp).background(heroColor, CircleShape))
                    Text(heroLabel, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = heroColor)
                }
                Text(if (isActive && snap.primeServerAlive) "Ready for play" else if (snap.restorePending) "Restore phone settings"
                    else if (isPaired) "Prime controls" else "Pair your phone",
                    color = PL.ink, fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                Text(if (!isPaired && !isBusy && state != GodModeManager.State.ERROR)
                    "Pair once to manage memory and limit interruptions during matches."
                    else status.ifBlank { "Check your connection to the Prime service." },
                    fontSize = 14.sp, color = PL.inkSoft, lineHeight = 20.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimeStatusIndicator(Modifier.weight(1f), "PAIRED", snap.pairedTrusted && !snap.pairingNeedsAttention)
                    PrimeStatusIndicator(Modifier.weight(1f), "GRANT", snap.bootstrapped)
                    PrimeStatusIndicator(Modifier.weight(1f), "ENGINE", snap.primeServerAlive)
                }
            }

            if (isPaired && !isBusy) {
                TextButton(onClick = { showPairingHelp = !showPairingHelp }) {
                    Text(if (showPairingHelp) "Hide pairing help" else "Pairing help", color = PL.indigoGlow)
                }
            }
            if (!isPaired || pairingBusy || showPairingHelp || snap.pairingNeedsAttention) {
                HorizontalDivider(color = PL.line)
                PrimeSetupStep(
                    "1", "Start pairing",
                    "Start PeerLink's pairing notification first. Allow notifications if Android asks.",
                ) {
                    GhostBtn(
                        when (state) {
                            GodModeManager.State.PAIRING -> "Pairing…"
                            GodModeManager.State.DISCOVERING -> "Restart pairing"
                            else -> "Start pairing"
                        }, Icons.Rounded.Notifications,
                        enabled = !activationBusy && !isActive && state != GodModeManager.State.PAIRING,
                        onClick = onStartPairing,
                    )
                    Spacer(Modifier.height(7.dp))
                    Text(when {
                        GodModeManager.isPairingPortReady -> "Enter the 6-digit code in the PeerLink notification."
                        pairingBusy -> "PeerLink is waiting for the pairing code."
                        else -> "Start here, then open Wireless Debugging."
                    }, fontSize = 11.sp, color = if (pairingBusy) PL.green else PL.muted, lineHeight = 16.sp)
                }
                PrimeSetupStep(
                    "2", "Open Wireless Debugging",
                    "Turn it on, choose “Pair device with pairing code”, then enter the 6-digit code in the PeerLink notification.",
                ) {
                    GhostBtn("Open Developer Options", Icons.Rounded.Settings) { GodModeManager.openWirelessDebuggingSettings(ctx) }
                    Spacer(Modifier.height(7.dp))
                    Text(when {
                        wirelessDebugAvailable -> "Wireless debugging detected."
                        android.os.Build.VERSION.SDK_INT < 30 -> "Wireless debugging requires Android 11 or later."
                        else -> "Connect to Wi-Fi and keep Wireless debugging on during setup."
                    }, fontSize = 11.sp,
                        color = if (wirelessDebugAvailable) PL.green else PL.muted, lineHeight = 16.sp)
                }
            }

            if (isPaired) {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Column {
                        Text("Master switch", fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = PL.muted, letterSpacing = 1.5.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Prime Master", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = PL.ink)
                                Text("Applies the selected verified controls for your session", fontSize = 11.sp, color = PL.muted)
                            }
                            Switch(
                                checked = master,
                                onCheckedChange = { master = it; GodModeManager.setApexMasterEnabled(it) },
                                enabled = !pairingBusy && !snap.restorePending,
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = PL.gold),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        when {
                            isActive -> PrimeActionButton("deactivate", "Deactivate Prime Mode", Icons.Rounded.FlashOff, actionFeedback) { GodModeManager.deactivateGodMode() }
                            snap.restorePending -> PrimeActionButton(
                                "deactivate", if (snap.primeServerAlive) "Restore phone settings" else "Reconnect and restore", Icons.Rounded.Restore, actionFeedback,
                                enabled = !isBusy,
                            ) { GodModeManager.deactivateGodMode() }
                            else -> PrimeActionButton(
                                actionId = "activate",
                                label = when {
                                    activationBusy -> "Connecting…"
                                    !master -> "Enable and activate Prime"
                                    else -> "Activate Now"
                                },
                                icon = Icons.Rounded.FlashOn,
                                feedback = actionFeedback,
                                enabled = !isBusy,
                            ) {
                                if (!master) {
                                    GodModeManager.setApexMasterEnabled(true)
                                    master = true
                                }
                                GodModeManager.activateGodMode()
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(
                                "Forget pairing",
                                color = PL.muted,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !isBusy && !isActive && !snap.restorePending) { showForgetConfirm = true }
                                    .alpha(if (!isBusy && !isActive && !snap.restorePending) 1f else 0.45f)
                                    .padding(10.dp),
                            )
                        }
                    }
                }
            }

            if (isPaired) {
                PrimeEngineStrip(primeLinkState, snap.primeServerAlive)

                SettingsGroup {
                    SettingsActionRow(Icons.Rounded.Tune, "Advanced controls", "Memory, graphics, CPU and shell",
                        { showAdvanced = !showAdvanced },
                        if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore)
                }
                AnimatedVisibility(showAdvanced) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {

                PrimeControlCard(
                    title = "Prime Shell",
                    subtitle = "Run one privileged command. Prime engine must be alive.",
                    icon = Icons.Rounded.Terminal,
                ) {
                    BasicTextField(
                        value = shellInput,
                        onValueChange = { shellInput = it },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = PL.ink,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                        cursorBrush = SolidColor(PL.gold),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            Box(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(PL.elevated)
                                    .border(1.dp, PL.line, RoundedCornerShape(10.dp))
                                    .padding(12.dp),
                            ) {
                                if (shellInput.text.isEmpty()) {
                                    Text("Enter a command", color = PL.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                }
                                inner()
                            }
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    GhostBtn(
                        if (shellBusy) "Running…" else "Run command",
                        Icons.Rounded.PlayArrow,
                        enabled = !shellBusy && snap.primeServerAlive && shellInput.text.isNotBlank(),
                    ) {
                        val cmd = shellInput.text
                        shellBusy = true
                        shellScope.launch {
                            val result = withContext(Dispatchers.IO) { GodModeManager.runUserShell(cmd) }
                            shellOutput = buildString {
                                if (result.output.isNotBlank()) append(result.output.trim()).append('\n')
                                append("exit ").append(result.exitCode)
                            }
                            shellOk = result.ok
                            shellBusy = false
                        }
                    }
                    if (!snap.primeServerAlive) {
                        Spacer(Modifier.height(8.dp))
                        Text("Activate Prime first so the engine can run pm.", fontSize = 11.sp, color = PL.muted)
                    }
                    if (shellOutput.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            shellOutput,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (shellOk == true) PL.green else PL.red,
                            lineHeight = 15.sp,
                        )
                    }
                }

                Text(
                    "PRIME CONTROL CENTER · ANDROID ${capabilities.sdk}",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = PL.gold,
                    letterSpacing = 1.4.sp,
                    modifier = Modifier.padding(top = 3.dp, start = 2.dp),
                )

                PrimeControlCard(
                    title = "Prime Memory",
                    subtitle = "See what uses RAM and manage memory during play",
                    icon = Icons.Rounded.Memory,
                ) {
                    GhostBtn(
                        if (readingRam) "Reading RAM use…" else "Check RAM use",
                        Icons.Rounded.Memory, Modifier.testTag("prime-ram-report"),
                        enabled = snap.primeServerAlive && !readingRam && !reclaimingSystem,
                    ) { checkRam(false) }
                    Spacer(Modifier.height(6.dp))
                    GhostBtn(
                        if (reclaimingSystem) "Measuring system reclaim…" else "Try system memory reclaim",
                        Icons.Rounded.Tune, Modifier.testTag("prime-system-reclaim"),
                        enabled = snap.primeServerAlive && !readingRam && !reclaimingSystem && !gameplay.matchActive,
                    ) { checkRam(true) }
                    Text("Use before a room to measure how much RAM Android can reclaim from system processes.", fontSize = 12.sp, color = PL.muted)
                    if (!snap.primeServerAlive) Text("Start the Prime engine to check RAM use.", fontSize = 12.sp, color = PL.muted)
                    if (ramReportError.isNotBlank()) Text(ramReportError, fontSize = 12.sp, color = PL.red)
                    if (systemReclaim.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer { Text(systemReclaim, fontSize = 12.sp, lineHeight = 17.sp, color = PL.inkSoft) }
                    }
                    if (ramReport.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Text(ramReport, fontSize = 12.sp, lineHeight = 17.sp, color = PL.inkSoft)
                        }
                    }
                    Spacer(Modifier.height(11.dp))
                    if (BuildConfig.DEBUG) {
                        PrimeSwitchRow("Detailed room recording", "Save packet contents and CPU traces for the next room. Clear RAM and create room also records allocations.", detailedRoomRecording) {
                            detailedRoomRecording = it
                            BotHeapRecording.setEnabledForRooms(ctx, it)
                        }
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        PrimeSwitchRow("Match-only internet", "Pause other apps’ internet after the bot confirms Ready in team setup.", matchInternetHold) {
                            matchInternetHold = it
                            GodModeManager.setMatchInternetHoldEnabled(it)
                        }
                    }
                    if (capabilities.processFreeze) {
                        PrimeSwitchRow(
                            title = "Instant Vault",
                            desc = "Freeze eFootball immediately when you leave it — only when no live P2P match is protected.",
                            checked = instantVault,
                        ) {
                            instantVault = it
                            GodModeManager.setInstantVaultEnabled(it)
                        }
                    } else {
                        PrimeUnavailable("Instant Vault is hidden because this Android/OEM shell does not expose safe process freezing.")
                    }

                    Spacer(Modifier.height(11.dp))
                    Text("MEMORY CANNON", fontSize = 9.sp, color = PL.muted, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                    Spacer(Modifier.height(7.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimeChoice("Balanced", memoryAggression == PrimeMemoryAggression.BALANCED, Modifier.weight(1f)) {
                            memoryAggression = PrimeMemoryAggression.BALANCED
                            GodModeManager.setMemoryAggression(memoryAggression)
                        }
                        PrimeChoice("Aggressive", memoryAggression == PrimeMemoryAggression.AGGRESSIVE, Modifier.weight(1f)) {
                            memoryAggression = PrimeMemoryAggression.AGGRESSIVE
                            GodModeManager.setMemoryAggression(memoryAggression)
                        }
                    }
                    if (memoryAggression == PrimeMemoryAggression.AGGRESSIVE) {
                        Text("During play, Prime also tries to pause the main Google Play services process and the voice assistant. Requests to them may wait until the match ends.",
                            fontSize = 12.sp, color = PL.muted)
                    }
                    Spacer(Modifier.height(10.dp))
                    if (capabilities.processCompact) {
                        val memStatus = if (memory.running) {
                            "${memory.pressure} · ${memory.availableMb} MB available · reserve ${memory.reserveMb} MB"
                        } else "Starts when Prime Mode becomes active"
                        PrimeInfoLine("Memory", memStatus)
                        PrimeInfoLine("Match shield", if (gameplay.matchActive || memory.matchProtected) "ACTIVE · ${gameplay.outboundPps}/${gameplay.inboundPps} pps" else "Waiting for sustained P2P gameplay")
                        if (memory.zramRatio > 0f) PrimeInfoLine("ZRAM", "${String.format("%.2f", memory.zramRatio)}× effective compression")
                        if (memory.gameVaulted) PrimeInfoLine("Vault", "eFootball frozen safely in background")
                        if (memory.protectedForeground.isNotBlank()) PrimeInfoLine("Also protected", memory.protectedForeground)
                        if (memory.lastAction != "None") PrimeInfoLine("Last action", memory.lastAction)
                    } else {
                        PrimeUnavailable("Adaptive compaction is unavailable here; Prime still keeps its normal game/Doze priority controls.")
                    }
                }

                PrimeControlCard(
                    title = "Prime Graphics",
                    subtitle = "User-controlled render load. Auto recommends; you can override it.",
                    icon = Icons.Rounded.Speed,
                ) {
                    if (capabilities.gameDownscale) {
                        PrimeInfoLine(
                            "Verified backend",
                            capabilities.graphicsBackend.name.replace('_', ' ').lowercase()
                                .replaceFirstChar { it.uppercase() },
                        )
                        Text("CONTROL", fontSize = 9.sp, color = PL.muted, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                        Spacer(Modifier.height(7.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimeChoice("Auto", graphicsMode == PrimeGraphicsMode.AUTO, Modifier.weight(1f)) {
                                graphicsMode = PrimeGraphicsMode.AUTO
                                GodModeManager.setGraphicsMode(graphicsMode)
                            }
                            PrimeChoice("Manual", graphicsMode == PrimeGraphicsMode.MANUAL, Modifier.weight(1f)) {
                                graphicsMode = PrimeGraphicsMode.MANUAL
                                GodModeManager.setGraphicsMode(graphicsMode)
                            }
                        }
                        Spacer(Modifier.height(11.dp))
                        Text("EFOOTBALL FPS TARGET", fontSize = 9.sp, color = PL.muted, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                        Spacer(Modifier.height(7.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimeChoice("30 FPS", targetFps == 30, Modifier.weight(1f)) {
                                targetFps = 30; GodModeManager.setTargetFps(30)
                            }
                            PrimeChoice("60 FPS", targetFps == 60, Modifier.weight(1f)) {
                                targetFps = 60; GodModeManager.setTargetFps(60)
                            }
                        }
                        Text("Match this to the FPS you selected inside eFootball.", fontSize = 10.sp, color = PL.muted, modifier = Modifier.padding(top = 6.dp))
                        Spacer(Modifier.height(11.dp))
                        Text("RENDER SCALE", fontSize = 9.sp, color = PL.muted, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                        Spacer(Modifier.height(7.dp))
                        val scales = listOf("1.00" to "Native", "0.90" to "90%", "0.85" to "85%", "0.80" to "80%", "0.75" to "75%", "0.70" to "70%")
                        PrimePicker(
                            selectedKey = renderScale,
                            options = scales,
                            enabled = !(actionFeedback.action == "graphics_scale" && actionFeedback.phase == PrimeActionPhase.WORKING),
                        ) { scale ->
                            renderScale = scale
                            GodModeManager.setRenderScale(scale)
                        }
                        PrimeInlineFeedback("graphics_scale", actionFeedback)
                        Text(
                            if (graphicsMode == PrimeGraphicsMode.AUTO) "Auto starts from your chosen scale and only steps lower after repeated GPU-side jank."
                            else "Manual means Prime never changes your render scale automatically.",
                            fontSize = 10.sp, color = PL.inkSoft, lineHeight = 14.sp,
                        )
                        Text("Render-scale changes take effect after restarting eFootball.", fontSize = 10.sp, color = PL.gold, modifier = Modifier.padding(top = 5.dp))
                        if (frames.totalFrames > 0) {
                            Spacer(Modifier.height(9.dp))
                            PrimeInfoLine("Measured", "${String.format("%.1f", frames.averageFps)} FPS · ${frames.jankyFrames}/${frames.totalFrames} janky frames")
                            PrimeInfoLine("Auto Tuner", frames.note)
                        }
                    } else {
                        val pendingGraphics = capabilities.graphicsBackend == PrimeGraphicsBackend.PENDING
                        PrimeUnavailable(
                            if (pendingGraphics) {
                                "Graphics compatibility has not been verified yet. Prime will test safe Android backends outside live gameplay."
                            } else {
                                "No backbuffer route has passed readback verification on this phone. ${capabilities.graphicsProbeDetail}"
                            }
                        )
                        if (snap.primeServerAlive && !gameplay.matchActive) {
                            Spacer(Modifier.height(8.dp))
                            PrimeActionButton(
                                actionId = "capability_recheck",
                                label = "Recheck graphics compatibility",
                                icon = Icons.Rounded.Autorenew,
                                feedback = actionFeedback,
                                enabled = !activationBusy,
                            ) { GodModeManager.recheckPerformanceCapabilities() }
                        }
                    }
                }

                PrimeControlCard(
                    title = "Prime CPU",
                    subtitle = "Only CPU/runtime controls this phone actually exposes",
                    icon = Icons.Rounded.DeveloperBoard,
                ) {
                    if (capabilities.gamePerformanceMode) {
                        PrimeSwitchRow(
                            title = "Performance Game Mode",
                            desc = "Use the OEM's eFootball performance profile on the next Prime activation.",
                            checked = cpuGameMode,
                        ) { cpuGameMode = it; GodModeManager.setCpuGameModeEnabled(it) }
                    } else {
                        PrimeUnavailable("This phone does not report a Performance Game Mode for eFootball.")
                    }

                    if (capabilities.artCompile) {
                        Spacer(Modifier.height(11.dp))
                        Text("ART RUNTIME", fontSize = 9.sp, color = PL.muted, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                        Spacer(Modifier.height(7.dp))
                        PrimePicker(
                            selectedKey = artMode.name,
                            options = listOf("DEFAULT" to "Default", "PROFILE" to "Profile", "FULL" to "Full"),
                        ) { selected ->
                            artMode = PrimeArtMode.valueOf(selected)
                            GodModeManager.setArtMode(artMode)
                        }
                        Text("Profile is the safe default. Full AOT compiles more DEX code but uses more storage/time.", fontSize = 10.sp, color = PL.muted, lineHeight = 14.sp, modifier = Modifier.padding(top = 6.dp))
                        Spacer(Modifier.height(8.dp))
                        PrimeActionButton(
                            actionId = "art_optimize",
                            label = "Optimize eFootball runtime now",
                            icon = Icons.Rounded.Bolt,
                            feedback = actionFeedback,
                            enabled = snap.primeServerAlive && artMode != PrimeArtMode.DEFAULT && !activationBusy,
                        ) { GodModeManager.runArtOptimizationNow() }
                    }
                }

                PrimeControlCard(
                    title = "Prime Auto Tuner",
                    subtitle = "Measures the phone instead of assuming every device behaves the same",
                    icon = Icons.Rounded.AutoAwesome,
                ) {
                    PrimeSwitchRow(
                        title = "Adaptive tuning",
                        desc = "Uses real eFootball frame data and the selected FPS target. Manual Graphics mode is always respected.",
                        checked = autoTuner,
                    ) { autoTuner = it; GodModeManager.setAutoTunerEnabled(it) }
                    Spacer(Modifier.height(9.dp))
                    PrimeInfoLine("Rule #1", "PeerLink packet path stays protected")
                    PrimeInfoLine("Rule #2", "Meet 30/60 FPS smoothly before reducing quality")
                }
                    }
                }
            }

            // what it unlocks
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Column {
                    HorizontalDivider(color = PL.line)
                    SettingsSectionLabel("PRIME MODE FEATURES")
                    Spacer(Modifier.height(8.dp))
                    Feat("Connection controls", "Optional protections for your connection while you play.")
                    Feat("Memory", "Supported controls help keep your game and PeerLink available.")
                    Feat("Call protection", "Choose whether calls are blocked during a match.")
                    Feat("Performance", "Use the tuning controls your phone supports.")
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showForgetConfirm) {
        AlertDialog(
            onDismissRequest = { showForgetConfirm = false },
            title = { Text("Forget Prime pairing?", color = PL.ink, fontWeight = FontWeight.Bold) },
            text = { Text("You will need Wireless Debugging and a new pairing code before Prime Mode can run again.", color = PL.inkSoft) },
            confirmButton = {
                TextButton({
                    showForgetConfirm = false
                    GodModeManager.forgetPairing()
                }) { Text("Forget", color = PL.red, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton({ showForgetConfirm = false }) { Text("Cancel", color = PL.muted) }
            },
            containerColor = PL.surface,
        )
    }
}

@Composable
private fun PrimeControlCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PL.surface)
            .border(1.dp, PL.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 15.dp, vertical = 14.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(PL.elevated), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = PL.inkSoft, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = PL.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, color = PL.muted, fontSize = 10.5.sp, lineHeight = 14.5.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun PrimeSwitchRow(title: String, desc: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = PL.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            Text(desc, color = PL.muted, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
        }
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = PL.gold),
        )
    }
}

@Composable
private fun PrimeChoice(label: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "primeChoicePress")
    val bg by animateColorAsState(if (selected) PL.gold.copy(alpha = 0.13f) else PL.elevated, label = "primeChoiceBg")
    val stroke by animateColorAsState(if (selected) PL.gold.copy(alpha = 0.65f) else PL.line, label = "primeChoiceStroke")
    Box(
        modifier
            .height(38.dp)
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .border(1.dp, stroke, RoundedCornerShape(9.dp))
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, interactionSource = interaction, indication = LocalIndication.current, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (selected) Icon(Icons.Rounded.Check, null, tint = PL.goldSoft, modifier = Modifier.size(13.dp))
            Text(label, color = if (selected) PL.goldSoft else PL.inkSoft, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PrimeInfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = PL.muted, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(92.dp))
        Text(value, color = PL.inkSoft, fontSize = 9.5.sp, lineHeight = 13.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PrimeUnavailable(text: String) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(PL.elevated).padding(11.dp)) {
        Text(text, color = PL.muted, fontSize = 10.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun PrimeEngineStrip(link: PrimeLinkState, serverAlive: Boolean) {
    val (title, detail, tint) = when (link) {
        PrimeLinkState.CONNECTED -> Triple("Engine online", "Privileged controls are available", PL.green)
        PrimeLinkState.RECOVERING -> Triple("Recovering engine", "PeerLink is reconnecting automatically", PL.gold)
        PrimeLinkState.DEGRADED -> Triple("Engine interrupted", "Prime remains protected; automatic retry is pending", PL.red)
        PrimeLinkState.IDLE -> if (serverAlive) Triple("Engine ready", "Prime server is standing by", PL.green)
            else Triple("Engine idle", "Starts when Prime needs privileged controls", PL.muted)
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PL.elevated)
            .border(1.dp, PL.line, RoundedCornerShape(12.dp)).padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (link == PrimeLinkState.RECOVERING) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 1.8.dp, color = tint)
        } else {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, color = PL.ink, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = PL.muted, fontSize = 9.5.sp, lineHeight = 13.sp)
        }
    }
}

@Composable
private fun PrimePicker(
    selectedKey: String,
    options: List<Pair<String, String>>,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selectedKey }?.second ?: selectedKey
    Box {
        Row(
            Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp)).background(PL.elevated)
                .border(1.dp, if (expanded) PL.gold.copy(alpha = 0.55f) else PL.line, RoundedCornerShape(10.dp))
                .alpha(if (enabled) 1f else 0.5f)
                .clickable(enabled = enabled) { expanded = true }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(selectedLabel, color = PL.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = PL.muted, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = PL.surface,
        ) {
            options.forEach { (key, label) ->
                DropdownMenuItem(
                    text = { Text(label, color = PL.ink, fontSize = 12.sp) },
                    leadingIcon = if (key == selectedKey) ({ Icon(Icons.Rounded.Check, null, tint = PL.gold, modifier = Modifier.size(16.dp)) }) else null,
                    onClick = {
                        expanded = false
                        if (key != selectedKey) onSelect(key)
                    },
                )
            }
        }
    }
}

@Composable
private fun PrimeInlineFeedback(actionId: String, feedback: PrimeActionFeedback) {
    if (feedback.action != actionId || feedback.phase == PrimeActionPhase.IDLE) return
    val tint = when (feedback.phase) {
        PrimeActionPhase.SUCCESS -> PL.green
        PrimeActionPhase.ERROR -> PL.red
        PrimeActionPhase.WORKING -> PL.gold
        else -> PL.muted
    }
    Row(Modifier.fillMaxWidth().padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        if (feedback.phase == PrimeActionPhase.WORKING) {
            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp, color = tint)
        } else {
            Icon(
                if (feedback.phase == PrimeActionPhase.SUCCESS) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                null, tint = tint, modifier = Modifier.size(14.dp)
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(feedback.message, color = tint, fontSize = 9.5.sp, lineHeight = 13.sp)
    }
}

@Composable
private fun PrimeActionButton(
    actionId: String,
    label: String,
    icon: ImageVector,
    feedback: PrimeActionFeedback,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val thisAction = feedback.action == actionId
    val working = thisAction && feedback.phase == PrimeActionPhase.WORKING
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.985f else 1f, label = "primeActionPress")
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp).graphicsLayer { scaleX = pressScale; scaleY = pressScale }
                .clip(RoundedCornerShape(10.dp)).background(if (working) PL.gold.copy(alpha = 0.12f) else PL.elevated)
                .border(1.dp, if (working) PL.gold.copy(alpha = 0.55f) else PL.line, RoundedCornerShape(10.dp))
                .alpha(if (enabled && !working) 1f else if (working) 0.92f else 0.45f)
                .clickable(enabled = enabled && !working, interactionSource = interaction, indication = LocalIndication.current, onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (working) CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 1.8.dp, color = PL.gold)
            else Icon(icon, null, tint = PL.inkSoft, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(9.dp))
            Text(if (working && feedback.message.isNotBlank()) feedback.message else label, color = PL.ink, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (thisAction && feedback.phase == PrimeActionPhase.SUCCESS) Icon(Icons.Rounded.CheckCircle, null, tint = PL.green, modifier = Modifier.size(17.dp))
            if (thisAction && feedback.phase == PrimeActionPhase.ERROR) Icon(Icons.Rounded.ErrorOutline, null, tint = PL.red, modifier = Modifier.size(17.dp))
        }
        if (thisAction && (feedback.phase == PrimeActionPhase.SUCCESS || feedback.phase == PrimeActionPhase.ERROR)) {
            Text(
                feedback.message,
                color = if (feedback.phase == PrimeActionPhase.SUCCESS) PL.green else PL.red,
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
                modifier = Modifier.padding(top = 5.dp, start = 2.dp),
            )
        }
    }
}

@Composable private fun PrimeStatusIndicator(modifier: Modifier, label: String, on: Boolean) =
    Box(modifier.padding(vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(if (on) PL.green else PL.muted))
            Text(label, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold, color = if (on) PL.green else PL.muted, letterSpacing = 1.sp)
        }
    }

@Composable private fun PrimeSetupStep(num: String, title: String, desc: String, action: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(PL.gold.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    Text(num, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = PL.gold)
                }
                Spacer(Modifier.width(10.dp))
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = PL.ink)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                desc,
                fontSize = 13.sp,
                color = PL.inkSoft,
                lineHeight = 19.sp,
                modifier = Modifier.padding(start = 40.dp, bottom = 10.dp),
            )
            // IMPORTANT: setup actions contain multiple children (button, status,
            // input, etc.). A Box stacks children at the same origin, which caused
            // the overlap visible on real phones. A Column gives each child its own
            // measured vertical space and remains safe with larger font/display scales.
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 40.dp),
                content = action,
            )
        }
    }
}
