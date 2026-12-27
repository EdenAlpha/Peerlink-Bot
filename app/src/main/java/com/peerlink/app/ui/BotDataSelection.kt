package com.peerlink.app.ui

import android.content.Context
import android.net.Uri
import com.peerlink.app.BuildConfig
import com.peerlink.app.bot.BotBuildCheck
import com.peerlink.app.bot.BotLocalFiles
import com.peerlink.app.bot.GateProtocol
import com.peerlink.app.bot.EngineBridge
import com.peerlink.app.bot.GameDatabaseUpdate
import com.peerlink.app.bot.GameDatabaseSchema
import com.peerlink.app.bot.GameResourceArchive
import com.peerlink.app.bot.GameResourcePacks
import com.peerlink.app.core.AppState
import com.peerlink.app.play.PlayRoomController
import com.peerlink.app.play.RoomState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

internal data class BotDataState(
    val pack: GameDatabaseUpdate.Pack? = null,
    val busy: String? = null,
    val invalid: Boolean = false,
    val error: String? = null,
    val matchFilesStatus: String? = null,
    val localOnly: Boolean = false,
    val localResult: String? = null,
    val unavailable: String? = null,
) {
    val canCreateRoom get() = busy == null && !invalid && !localOnly && unavailable == null
}

/** Owns the import while the Android picker is open or the user changes tabs. */
internal object BotDataSelection {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val selection = MutableStateFlow(BotDataState(busy = "Checking saved data…"))
    val state = selection.asStateFlow()
    private var started = false
    private var lastGame: EngineBridge.GameInstallation? = null
    private const val MATCH_FILES_SAVED = "Previous match files saved. Check them before reuse."

    /** Re-read package metadata on resume. Keep a completed scan only for the same installation. */
    @Synchronized fun load(context: Context, force: Boolean = false) {
        val before = selection.value
        if ((started && before.busy != null) || !PlayRoomController.state.value.canEditGameData) return
        val reuse = started && !force && !before.invalid
        started = true
        selection.value = before.copy(busy = "Checking the installed version…")
        val app = context.applicationContext
        io.launch {
            selection.value = try {
                val game = EngineBridge.installedGame(app)
                if (reuse && game != null && game == lastGame) before else {
                    lastGame = game
                    val lab = EngineBridge.updatedRoomLab(app)
                    val localOnly = game != null && BotBuildCheck.showFileCheck(game.versionName, game.versionCode, lab) {
                        GateProtocol.forGameVersionOrNull(game.versionName) != null
                    }
                    if (game != null && localOnly) {
                        val saved = GameResourcePacks.hasSavedArchive(
                            GameResourcePacks.currentLabCache(app), GameResourcePacks.currentLabPacks(app))
                        AppState.appendLog("[BOT-FILES] version=${game.versionName} code=${game.versionCode} " +
                            "files=available rooms=unavailable signIn=not_attempted")
                        BotDataState(localOnly = true, matchFilesStatus = if (saved) MATCH_FILES_SAVED else null)
                    } else {
                        val version = EngineBridge.requireSupportedInstallation(game, lab).versionName
                        if (GateProtocol.forGameVersionOrNull(version) == null) throw EngineBridge.InstallationUnavailable(
                            "No bot room support for eFootball $version in this build.")
                        BotDataState(pack = if (BuildConfig.DEBUG) GameDatabaseUpdate.selectedPack(app, version) else null)
                    }
                }
            } catch (error: EngineBridge.InstallationUnavailable) {
                AppState.appendLog("[BOT-FILES] installation=unsupported signIn=not_attempted")
                BotDataState(unavailable = error.message ?: "No supported eFootball installation found.")
            } catch (error: Exception) {
                AppState.appendLog("[BOT-FILES] SAVED_DATABASE_SELECTION unreadable=${error.javaClass.simpleName}")
                if (BuildConfig.DEBUG && error is GameDatabaseUpdate.UnsupportedArchive) {
                    BotDataState(invalid = true, error = "PeerLink couldn't verify its saved update.")
                } else {
                    BotDataState(invalid = true, unavailable = "PeerLink couldn't verify the game data. Check again after the update finishes.")
                }
            }
        }
    }

    @Synchronized fun checkBuild(context: Context) {
        val before = selection.value
        if (!before.localOnly || before.busy != null || !PlayRoomController.state.value.canEditGameData) return
        val app = context.applicationContext
        val pending = before.copy(busy = "Reading the installed game…", error = null, localResult = null)
        selection.value = pending
        io.launch {
            selection.value = try {
                val result = BotLocalFiles.check(app) { selection.value = pending.copy(busy = it) }
                pending.copy(busy = null, localResult = result)
            } catch (error: Exception) {
                AppState.appendLog("[BOT-FILES] LOCAL_CHECK failed=${error.javaClass.simpleName}")
                val reason = if (error is IllegalStateException) error.message else null
                pending.copy(busy = null, error = reason ?: "Couldn’t read the installed game. Check that its update has finished.")
            }
        }
    }

    @Synchronized fun retryLoad(context: Context) {
        if (selection.value.busy != null || !PlayRoomController.state.value.canEditGameData) return
        load(context, force = true)
    }

    @Synchronized fun import(context: Context, uri: Uri) {
        edit("Verifying the selected file…") {
            val pack = GameDatabaseUpdate.import(context.applicationContext, uri)
            AppState.appendLog("[BOT-FILES] SAVED_DATABASE_IMPORT accepted bytes=${pack.fingerprint.bytes} SHA256=${pack.fingerprint.sha256}")
            BotDataState(pack = pack)
        }
    }

    @Synchronized fun useInstalled(context: Context) {
        edit("Switching to installed data…") {
            GameDatabaseUpdate.remove(context.applicationContext)
            AppState.appendLog("[BOT-FILES] SAVED_DATABASE_SELECTION installed")
            BotDataState()
        }
    }

    /** Experimental 11.2 import: never modify the installed game or a live room. */
    @Synchronized fun importMatchFiles(context: Context, uri: Uri) {
        if (!BuildConfig.UPDATED_ENGINE_ROOM_LAB) return
        val before = selection.value
        if (before.busy != null || !PlayRoomController.state.value.canEditGameData) return
        selection.value = before.copy(busy = "Reading match files…", error = null)
        val app = context.applicationContext
        io.launch {
            selection.value = try {
                check(GameDatabaseUpdate.installedVersion(app) == GameDatabaseSchema.CURRENT_VERSION) {
                    "Installed game version does not match this file set"
                }
                val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Selected file unavailable")
                GameResourceArchive.import(input, GameResourcePacks.currentLabCache(app),
                    GameResourcePacks.currentLabPacks(app), { AppState.appendLog(it) }) { done, total ->
                    selection.value = selection.value.copy(busy = "Checking match files $done/$total…")
                }
                before.copy(busy = null, error = null, localResult = null, matchFilesStatus = MATCH_FILES_SAVED)
            } catch (error: EngineBridge.InstallationUnavailable) {
                BotDataState(invalid = true, unavailable = error.message)
            } catch (error: Exception) {
                AppState.appendLog("[BOT-FILES] CURRENT_LAB_ARCHIVE rejected=${error.javaClass.simpleName}")
                before.copy(busy = null, error = "Couldn't import match files. Check the selected file and free storage.")
            }
        }
    }

    private fun edit(message: String, change: () -> BotDataState) {
        val before = selection.value
        if (before.localOnly || before.unavailable != null || before.busy != null || !PlayRoomController.state.value.canEditGameData) return
        selection.value = before.copy(busy = message, error = null)
        io.launch {
            selection.value = try {
                change().copy(matchFilesStatus = before.matchFilesStatus)
            } catch (error: EngineBridge.InstallationUnavailable) {
                BotDataState(invalid = true, unavailable = error.message)
            } catch (error: Exception) {
                AppState.appendLog("[BOT-FILES] SAVED_DATABASE_SELECTION rejected=${error.javaClass.simpleName}")
                before.copy(error = when (error) {
                    is GameDatabaseUpdate.UnsupportedArchive -> if (BuildConfig.UPDATED_ENGINE_ROOM_LAB)
                        "This field takes the small data update. For the 2 GB ZIP, choose Import match files."
                        else "This file doesn't match a supported eFootball update."
                    is IOException, is SecurityException -> "Android couldn't read or save the selected file."
                    else -> "PeerLink couldn't change the saved data."
                })
            }
        }
    }
}

internal val RoomState.canEditGameData: Boolean
    get() = this == RoomState.Idle || this is RoomState.Failed || this is RoomState.FilesNeeded
