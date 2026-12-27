package com.peerlink.app.bot

import android.content.Context
import android.content.Intent
import com.peerlink.app.core.AppState
import com.peerlink.app.play.BotRoomBackend
import com.peerlink.app.service.PeerBotService
import com.peerlink.app.service.PeerLinkVpnService
import com.peerlink.app.ui.MainActivity

/**
 * The bot's room service -- the per-session gate flow in the proven order
 * (bundle: RUN.txt + room1/room2), now in BOT MODE addressing (locked
 * 2026-10-15):
 *
 *   fixed fabricated pair (game .53.1 / bot .53.2) + bot T7 beats
 *   -> CMD_LOGIN (bot account)
 *   -> quality ladder: CMD_GET_GAMERELAY_QUALITYCHECK_LIST -> measure the
 *      UDP echo regions -> CMD_SET_GAMERELAY_QUALITY (BotRelayQuality; the
 *      capture blocks 35/38-40 form -- the ready is refused ERR_EMPTY
 *      without it)
 *   -> CMD_CREATEJOIN_ROOM -> room number for the user's own eFootball.
 *
 * The declared endpoint is translated (real LAN host / fabricated .53.2
 * reflexive): no measurement of the bot's own NAT, and no empty-address
 * path (KgsGate.createRoom refuses a blank endpoint outright). Fails
 * honestly when a step has no real data (no bot account). Never invents a
 * room number.
 */
object BotRoomService : BotRoomBackend {

    // Local file support and a working online room are separate capabilities.
    internal fun requireRoomBuild(context: Context): EngineBridge.GameInstallation {
        val installation = EngineBridge.requireSupportedInstallation(context)
        if (GateProtocol.forGameVersionOrNull(installation.versionName) == null) {
            throw EngineBridge.InstallationUnavailable(BotBuildCheck.ROOM_STATUS)
        }
        return installation
    }

    override suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean, verifyEngine: ((Int) -> Unit)?,
                                    onMatchStarting: (() -> Unit)?, phoneNetwork: Boolean): String {
        val installation = requireRoomBuild(ctx)
        val protocol = GateProtocol.forGameVersion(installation.versionName)
        var roomOpened = false
        var botServiceStarted = false
        try {
            val loaded = BotIdentity.load(ctx)
            val identity = if (loaded != null) loaded else {
                // First room on this phone: mint the bot's account (the mint.py
                // port), verify it with the proven login, keep it in app-private
                // prefs. One tap, nothing to type.
                AppState.appendLog("[BOT-MINT ] no bot account yet -- creating one")
                val minted = BotMinter.mint(protocol)
                    ?: throw KgsGate.GateException(
                        "Couldn't create the bot account (Konami's gate refused the " +
                            "sign-up). Try once more -- if it keeps failing, watch the " +
                            "log for [BOT-MINT] lines."
                    )
                BotIdentity.save(ctx, minted)
                minted
            }

            // The bot declares the translated endpoint at the gate (real LAN
            // host, fabricated .53.2 reflexive -- the address the game punches).
            // Reserve a distinct UDP endpoint and capture the real host BEFORE
            // constructing the gate's immutable NAT profile.
            BotMode.prepareEndpoint(ctx)
            var gate = KgsGate(identity, BotMode.declaredProfile(), protocol)
            gate.login()

            // SQUAD GUARD (T5 proof, 2026-10-15): a minted account without a
            // squad row cannot ready (ERR_EMPTY/PNPS-). Older bot accounts that
            // were minted before the roster bootstrap existed have no squad and
            // no stored roster -- they cannot be repaired, so replace them with
            // a freshly minted, squad-bootstrapped account, automatically.
            if (!BotSquad.ensure(gate, identity.entryInfoJson)) {
                AppState.appendLog(
                    "[BOT-SQUAD ] bot account has no usable squad -- minting a replacement")
                BotMode.stop()
                val fresh = BotMinter.mint(protocol)
                    ?: throw KgsGate.GateException(
                        "The old bot account has no squad and its replacement was " +
                            "refused. The old bot account was kept; the log shows the mint lines."
                    )
                BotMode.ensureStarted(ctx, fresh.userId, phoneNetwork)
                gate = KgsGate(fresh, BotMode.declaredProfile(), protocol)
                gate.login()
                BotIdentity.save(ctx, fresh)
            }
            val identityInUse = BotIdentity.load(ctx) ?: identity

            // Step 1: fixed fabricated pair (game .53.1 / bot .53.2).
            // Preserve the discovery mode across service restarts.
            BotMode.ensureStarted(ctx, identityInUse.userId, phoneNetwork)
            botServiceStarted = true
            PeerBotService.start(ctx, "")
            PeerBotService.status("Preparing the bot simulation")
            check(EngineBridge.ensureEngineForSession(ctx, allowResourceDownload)) {
                EngineHost.lastError.ifBlank { "The bot simulation could not start" }
            }
            verifyEngine?.invoke(EngineHost.enginePid)

            // Measure relay quality before the room-time report and ready.
            val quality = BotRelayQuality.loginReport(gate)
            if (quality.skipped || quality.result != "NOERR") {
                AppState.appendLog("[BOT-QUALITY] login report did not land (${quality.result ?: "no endpoints"}) " +
                    "-- the room-time report will retry")
            }

            val savedDatabaseSha256 = EngineHost.savedDatabaseSha256
            check(savedDatabaseSha256 == GameDatabaseUpdate.selectedPack(ctx, installation.versionName)?.fingerprint?.sha256) {
                "The selected eFootball data changed. Try creating a room again."
            }
            if (savedDatabaseSha256 != null) {
                check(EngineHost.verifySavedDatabase()) { "The saved update was no longer active in the bot." }
            }
            EngineBridge.checkInstallation(ctx, installation)
            val r = gate.createRoom()
            if (r["result"] == "_NO_ENDPOINT") {
                throw KgsGate.GateException("Bot endpoint not set -- bot mode must declare the fabricated " +
                    "peer identity before creating a room.")
            }
            if (r["result"] != "NOERR") throw KgsGate.GateException("room create rejected: ${shallow(r)}")
            val num = com.peerlink.app.play.RoomNumber.parse(gate.roomNumberOf(r))
                ?: throw KgsGate.GateException("No valid room number was returned. Try creating the room again.")
            val rid = ((r["room_id"] as? Map<*, *>)?.get("id") as? Number)?.toLong() ?: 0L
            if (rid <= 0L) throw KgsGate.GateException("Room opened without a valid matchmaking ID.")
            if (EngineBridge.updatedRoomLab(ctx)) {
                RoomLabSession.roomId = rid
                RoomLabSession.gate = gate
            }
            PeerBotService.start(ctx, num)
            check(BotMatchDriver.start(gate, rid, num, checkNotNull(installation.versionName), onMatchStarting) { active ->
                if (EngineBridge.ensureEngineForSession(ctx, allowResourceDownload, active)) null
                else EngineHost.lastError.ifBlank { "The bot engine could not restart." }.also {
                    check(EngineHost.startupRetryable) { it }
                }
            }) { "The previous bot room is still stopping" }
            startGameVpn(ctx)
            roomOpened = true
            return num
        } finally {
            if (!roomOpened) {
                if (botServiceStarted) PeerBotService.stop(ctx)
                PeerSlot.disarm("room_setup_failed")
                BotMode.stop()
            }
        }
    }

    /** Shallow error surface only -- no request/response bodies land in the UI. */
    private fun shallow(o: Map<*, *>): String {
        val parts = ArrayList<String>()
        for (k in listOf("result", "msg", "error_code", "error", "errcode", "show_info", "_status", "_err")) {
            val v = o[k] ?: continue
            parts.add("$k=$v")
        }
        return if (parts.isEmpty()) "gate rejected the request" else parts.joinToString("  ")
    }

    /**
     * Bring the per-app VPN up for the game now, so its traffic is handled
     * from its first packet. Consent is a one-time system dialog; if it was
     * never granted, say so honestly instead of silently doing nothing.
     */
    private fun startGameVpn(ctx: Context) {
        runCatching {
            if (android.net.VpnService.prepare(ctx) == null) {
                val vpnIntent = Intent(ctx, PeerLinkVpnService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    ctx.startForegroundService(vpnIntent)
                } else {
                    ctx.startService(vpnIntent)
                }
                AppState.appendLog("[BOT-SVC   ] game VPN service started")
                PeerBotService.status("game VPN starting -- join from eFootball now")
            } else {
                // Fresh installs (and every reinstall) need ONE system dialog
                // before any VPN can run. Ask for it through the UI instead of
                // silently doing nothing (the 2026-10-15 "no VPN" report).
                AppState.appendLog("[BOT-SVC   ] VPN permission needed -- raising the one-time consent dialog")
                PeerBotService.status("VPN permission needed -- approve the Android dialog")
                val ask = Intent(ctx, MainActivity::class.java).apply {
                    action = PeerBotService.ACTION_VPN_CONSENT
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                ctx.startActivity(ask)
            }
        }.onFailure { AppState.appendLog("[BOT-SVC   ] VPN start failed: ${it.message}") }
    }
}
