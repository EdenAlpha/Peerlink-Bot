package com.peerlink.app.bot

/**
 * The Android version, Android build number and published game patch identify
 * a release together. Selecting a release does not supply a guest login.
 * Keep this lookup free of account, disk, network and game-engine access.
 */
internal object BotLoginConfiguration {
    data class Release(val androidVersion: String, val buildCode: Long, val patch: String)
    data class Binding(val installation: EngineBridge.GameInstallation, val protocol: GateProtocol)

    // KONAMI's Dec 17 release notice, eFootball news 6246. Android reports
    // 11.2.1 and 311020101 for this patch, including on the Play installation.
    const val PATCH = "6.2.1"
    val current = Release(GameDatabaseSchema.CURRENT_VERSION, GameDatabaseSchema.CURRENT_CODE, PATCH)
    val previous = Release(GameDatabaseSchema.PREVIOUS_VERSION, 311020001L, "6.2.0")

    fun release(name: String?, code: Long): Release? = when (name) {
        current.androidVersion -> current.takeIf { code == it.buildCode }
        previous.androidVersion -> previous.takeIf { code == it.buildCode }
        else -> null
    }

    /** Never infer a connection from the shared major/minor version, or from
     * the presence of an imported asset pack. Keep the old 11.1 path intact.
     */
    fun protocolFor(game: EngineBridge.GameInstallation): GateProtocol? {
        if (game.versionName == GameDatabaseSchema.LEGACY_VERSION)
            return GateProtocol.forGameVersionOrNull(game.versionName)
        val target = release(game.versionName, game.versionCode) ?: return null
        return GateProtocol.forGameVersionOrNull(target.androidVersion)?.takeIf {
            it.build == target.androidVersion && it.clientVersion == target.patch
        }
    }

    /** Fail before loading an identity or starting a room. Return one binding
     * to the caller so login cannot silently use a different release later.
     */
    fun requireForRoom(installation: EngineBridge.GameInstallation?, lab: Boolean): Binding {
        val game = EngineBridge.requireSupportedInstallation(installation, lab)
        val protocol = protocolFor(game) ?: throw EngineBridge.InstallationUnavailable(
            if (release(game.versionName, game.versionCode) == current) BotBuildCheck.ROOM_STATUS
            else "No guest login is configured for eFootball ${game.versionName}."
        )
        return Binding(game, protocol)
    }
}
