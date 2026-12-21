package com.peerlink.app.bot

import android.content.Context
import com.peerlink.app.core.AppState
import com.peerlink.app.service.PeerBotService
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption

/** Original downloaded match packs used by the retained 11.1.1 host.
 * Installed APK assets alone contain the title screen, not EnvironmentPreview.
 */
internal object GameResourcePacks {
    private const val MANIFEST = "game-host/match-resources-11.1.1.tsv"
    // 11.2.1 can check this previously imported set. Keep the original cache and
    // manifest together. Reuse requires a digest match for each of the 30 files.
    private const val CURRENT_LAB_MANIFEST = "game-host/match-resources-11.2.0.tsv"
    data class Pack(val name: String, val bytes: Long, val sha256: String) {
        val fingerprint get() = GameFileIntegrity.Fingerprint(bytes, sha256)
    }
    class MissingResources(val missingFiles: Int, val missingBytes: Long, val totalFiles: Int,
                           val missingNames: List<String> = emptyList()) :
        IllegalStateException("${totalFiles - missingFiles}/$totalFiles bot match files found; " +
            "$missingFiles could not be read. No resource download started.")

    fun parse(text: String): List<Pack> {
        val packs = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            val fields = line.split('\t')
            require(fields.size == 3) { "Invalid match resource manifest" }
            require(Regex("pc[0-9]{4}_mobile_and\\.(pak|utoc|ucas)").matches(fields[0]))
            val bytes = fields[1].toLong()
            require(bytes in 1..1_000_000_000L && Regex("[a-f0-9]{64}").matches(fields[2]))
            Pack(fields[0], bytes, fields[2])
        }.toList()
        require(packs.isNotEmpty() && packs.map { it.name }.distinct().size == packs.size)
        for (group in packs.groupBy { it.name.substringBeforeLast('.') }.values)
            require(group.map { it.name.substringAfterLast('.') }.toSet() == setOf("pak", "utoc", "ucas")) {
                "Incomplete match resource pack"
            }
        return packs
    }

    private fun manifest(context: Context) = context.assets.open(MANIFEST).bufferedReader().use { parse(it.readText()) }
    private fun directory(context: Context) = File(context.filesDir, "bot-game-11.1.1/project/PesMobile/Content/Paks")
    internal fun currentLabPacks(context: Context): List<Pack> =
        testedUpdatedLabPacks(context.assets.open(CURRENT_LAB_MANIFEST).bufferedReader().use { parse(it.readText()) })
    internal fun currentLabCache(context: Context): File = File(context.filesDir, "bot-game-11.2.0/match-resource-cache")

    // This is a fast UI presence check. Room preparation verifies the pinned digests.
    internal fun hasSavedArchive(cache: File, packs: List<Pack>): Boolean = packs.isNotEmpty() && packs.all {
        val file = File(cache, it.name)
        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() == it.bytes
    }

    // This is the exact set used in the 11.2 laboratory matches, not a claim
    // that it is complete for every team or match. Never replace newer packs
    // just because their names happen to match this older, pinned set.
    private val updatedLabStems = setOf("pc0101", "pc0102", "pc0103", "pc1000", "pc1001",
        "pc3001", "pc3611", "pc3700", "pc4000", "pc7000")

    internal fun testedUpdatedLabPacks(packs: List<Pack>): List<Pack> {
        val selected = packs.filter { it.name.substringBefore('_') in updatedLabStems }
        require(selected.size == updatedLabStems.size * 3 &&
            selected.groupBy { it.name.substringBefore('_') }.keys == updatedLabStems &&
            selected.groupBy { it.name.substringBefore('_') }.values.all { group ->
                group.map { it.name.substringAfterLast('.') }.toSet() == setOf("pak", "utoc", "ucas")
            }) { "Incomplete 11.2 test resource manifest" }
        return selected
    }

    /** Reuse exact, previously tested files from private copies or readable sources.
     * Missing or different files are reported, without requesting a download.
     */
    internal fun linkAvailableUpdatedLabSet(source: File, project: File, native: File,
        packs: List<Pack>, report: (String) -> Unit,
        local: (Pack) -> Sequence<InputStream>, integrity: GameFileIntegrity,
        verified: (File, Pack) -> Boolean): Int {
        var unavailable = 0
        for (pack in packs) {
            val targets = listOf(File(project, pack.name), File(native, pack.name))
            val existingTargets = targets.filter { it.exists() || Files.isSymbolicLink(it.toPath()) }
            if (existingTargets.any { !verified(it, pack) }) {
                unavailable++
                report("[BOT-FILES] UPDATED_LAB_RESOURCE file=${pack.name} result=DIFFERENT_NOT_REPLACED")
                continue
            }
            val input = (existingTargets + File(source, pack.name)).firstOrNull { verified(it, pack) }
                ?: targets.first().takeIf {
                    copyLocalPack(it, pack, local, integrity, report, replaceExisting = false)
                }
            if (input == null) {
                unavailable++
                report("[BOT-FILES] UPDATED_LAB_RESOURCE file=${pack.name} result=NOT_AVAILABLE")
                continue
            }
            for (target in targets) if (!target.exists()) link(input, target, pack.fingerprint, report)
        }
        report("[BOT-FILES] UPDATED_LAB_RESOURCE_SET known=${packs.size - unavailable}/${packs.size} " +
            "completeness=NOT_VERIFIED_FOR_ALL_MATCHES")
        return unavailable
    }

    internal fun linkAvailableUpdatedLab(context: Context, project: File, native: File,
        report: (String) -> Unit, integrity: GameFileIntegrity,
        verified: (File, Pack) -> Boolean): Int {
        val packs = testedUpdatedLabPacks(manifest(context))
        val local by lazy { GameResourceLocalCopies(context, packs.map { it.name }.toSet(), report) }
        return linkAvailableUpdatedLabSet(directory(context), project, native,
            packs, report, { local.openReadable(it) }, integrity, verified)
    }

    /** Test the current game's pinned files, without changing its data or
     * replacing an existing private alias until a matching copy is verified. */
    internal fun linkCurrentLabSet(cache: File, project: File, native: File,
        packs: List<Pack>, report: (String) -> Unit,
        local: (Pack) -> Sequence<InputStream>, integrity: GameFileIntegrity,
        verified: (File, Pack) -> Boolean,
        progress: (Int, Int) -> Unit = { _, _ -> }): Int {
        var unavailable = 0
        for ((index, pack) in packs.withIndex()) {
            progress(index + 1, packs.size)
            val cached = File(cache, pack.name)
            val targets = listOf(File(project, pack.name), File(native, pack.name))
            val input = (listOf(cached) + targets).firstOrNull { verified(it, pack) }
                ?: cached.takeIf { copyLocalPack(it, pack, local, integrity, report) }
            if (input == null) {
                unavailable++
                report("[BOT-FILES] CURRENT_LAB_RESOURCE file=${pack.name} result=NOT_AVAILABLE")
                continue
            }
            for (target in targets) {
                if (input == cached) {
                    link(input, target, pack.fingerprint, report, importedCopyIsValid = { verified(target, pack) })
                } else if (!verified(target, pack)) {
                    link(input, target, pack.fingerprint, report)
                }
            }
        }
        report("[BOT-FILES] CURRENT_LAB_RESOURCE_SET known=${packs.size - unavailable}/${packs.size} " +
            "completeness=NOT_VERIFIED_FOR_ALL_MATCHES")
        return unavailable
    }

    internal fun linkCurrentLab(context: Context, project: File, native: File,
        report: (String) -> Unit, integrity: GameFileIntegrity,
        progress: (Int, Int) -> Unit,
        verified: (File, Pack) -> Boolean): Int {
        val packs = currentLabPacks(context)
        val local by lazy { GameResourceLocalCopies(context, packs.map { it.name }.toSet(), report) }
        val cache = currentLabCache(context)
        return linkCurrentLabSet(cache, project, native, packs, report, { local.open(it) }, integrity, verified, progress)
    }

    /** Run before the bounded engine startup IPC and before opening a room. */
    @Suppress("UNUSED_PARAMETER")
    fun prepare(context: Context, allowDownload: Boolean = false) {
        val packs = manifest(context)
        val report: (String) -> Unit = { AppState.appendLog(it) }
        val local = GameResourceLocalCopies(context, packs.map { it.name }.toSet(), report)
        try {
            prepareLocalSet(directory(context), packs, report, { done, total ->
                PeerBotService.status("Preparing bot match files ${done * 100 / total}%")
            }, local::open)
        } catch (missing: MissingResources) {
            if (!BotRendering.headless(context)) throw missing
            report("[BOT-FILES] HEADLESS_OPTIONAL missing=${missing.missingFiles} source=phone_only")
        }
    }

    /** Never start a resource download, even when a previous caller requested one. */
    internal fun prepareLocalSet(directory: File, packs: List<Pack>, report: (String) -> Unit,
                                 progress: (Long, Long) -> Unit, local: (Pack) -> Sequence<InputStream>) {
        prepareSet(directory, packs, false, report, progress, local) {
            error("Bot resource downloads are disabled")
        }
    }

    internal fun prepareSet(directory: File, packs: List<Pack>, allowDownload: Boolean,
                            report: (String) -> Unit, progress: (Long, Long) -> Unit,
                            local: (Pack) -> Sequence<InputStream>, remote: (Pack) -> InputStream) {
        val total = packs.sumOf { it.bytes }
        var completed = 0L
        val missing = mutableListOf<Pack>()
        val integrity = GameFileIntegrity(report)
        for ((index, pack) in packs.withIndex()) {
            val target = File(directory, pack.name)
            val cached = target.isFile && target.inputStream().use(GameFileIntegrity::fingerprint) == pack.fingerprint
            val found = cached || copyLocalPack(target, pack, local, integrity, report)
            if (found) completed += pack.bytes else missing.add(pack)
            report("[BOT-FILES] RESOURCE_LOCAL_CHECK checked=${index + 1}/${packs.size} available=${index + 1 - missing.size} file=${pack.name} result=${if (found) "PASS" else "MISSING_OR_DIFFERENT"}")
            progress(completed, total)
        }
        val remaining = missing.sumOf { it.bytes }
        report("[BOT-FILES] RESOURCE_DISCOVERY available=${packs.size - missing.size}/${packs.size} missing=${missing.size} missingBytes=$remaining networkAllowed=$allowDownload freshness=PINNED_TESTED_SET_NOT_LATEST_CATALOG")
        if (missing.isNotEmpty()) {
            if (!allowDownload) throw MissingResources(missing.size, remaining, packs.size, missing.map { it.name })
            ensure(directory, missing, report, { done, _ -> progress(completed + done, total) }, remote)
        }
        report("[BOT-FILES] RESOURCE_SET result=PASS files=${packs.size} bytes=$total " +
            "source=${if (allowDownload) "verified_local_copies_or_selected_download" else "verified_local_copies"}")
    }

    private fun copyLocalPack(target: File, pack: Pack, local: (Pack) -> Sequence<InputStream>,
                              integrity: GameFileIntegrity, report: (String) -> Unit,
                              replaceExisting: Boolean = true): Boolean {
        for (input in local(pack)) {
            try {
                input.use {
                    integrity.replace(bounded(it, pack.bytes), target, "local-match/${pack.name}",
                        pack.fingerprint, replaceExisting = replaceExisting)
                }
                report("[BOT-FILES] RESOURCE_LOCAL_COPY file=${pack.name} bytes=${pack.bytes} SHA256=${pack.sha256}")
                return true
            } catch (error: java.io.IOException) {
                report("[BOT-FILES] LOCAL_SOURCE_REJECTED file=${pack.name} error=${error.javaClass.simpleName}")
            } catch (error: IllegalStateException) {
                report("[BOT-FILES] LOCAL_SOURCE_REJECTED file=${pack.name} reason=size_or_hash_mismatch")
            }
        }
        return false
    }

    internal fun bounded(input: InputStream, limit: Long,
                         onSizeExceeded: () -> Nothing = { error("Resource exceeds verified size") }) = object : FilterInputStream(input) {
        private var count = 0L
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            check(!Thread.currentThread().isInterrupted) { "Match resource preparation cancelled" }
            val read = super.read(buffer, offset, length)
            if (read > 0) {
                count += read
                if (count > limit) onSizeExceeded()
            }
            return read
        }
    }

    internal fun ensure(directory: File, packs: List<Pack>, report: (String) -> Unit,
                        progress: (Long, Long) -> Unit, open: (Pack) -> InputStream) {
        val total = packs.sumOf { it.bytes }
        var completed = 0L
        val integrity = GameFileIntegrity(report)
        for (pack in packs) {
            val destination = File(directory, pack.name)
            val actual = if (destination.isFile) destination.inputStream().use(GameFileIntegrity::fingerprint) else null
            if (actual == pack.fingerprint) {
                report("[BOT-FILES] RESOURCE_PASS file=${pack.name} bytes=${pack.bytes} SHA256=${pack.sha256}")
            } else {
                report("[BOT-FILES] RESOURCE_DOWNLOAD file=${pack.name} expectedBytes=${pack.bytes}")
                open(pack).use { input ->
                    var received = 0L
                    var lastReport = 0L
                    val measured = object : FilterInputStream(input) {
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            check(!Thread.currentThread().isInterrupted) { "Match resource preparation cancelled" }
                            val count = super.read(buffer, offset, length)
                            if (count > 0) {
                                received += count
                                check(received <= pack.bytes) { "Match resource exceeds its verified size" }
                                val now = System.nanoTime()
                                if (now - lastReport > 500_000_000) {
                                    progress(completed + received, total)
                                    lastReport = now
                                }
                            }
                            return count
                        }
                    }
                    integrity.replace(measured, destination, "match/${pack.name}", pack.fingerprint)
                }
            }
            completed += pack.bytes
            progress(completed, total)
        }
        report("[BOT-FILES] RESOURCE_SET result=PASS files=${packs.size} bytes=$total source=pinned_original_11.1.1_match_packs")
    }

    /** Validate any existing match files; only the graphics-free experiment may omit them. */
    fun verifyAndLink(context: Context, nativePaks: File, report: (String) -> Unit,
                      allowMissing: Boolean = false): Int =
        verifyAndLinkSet(directory(context), nativePaks, manifest(context), report, allowMissing)

    internal fun verifyAndLinkSet(source: File, nativePaks: File, packs: List<Pack>,
                                  report: (String) -> Unit, allowMissing: Boolean): Int {
        var missing = 0
        for (pack in packs) {
            val input = File(source, pack.name)
            val valid = input.isFile && input.inputStream().use(GameFileIntegrity::fingerprint) == pack.fingerprint
            val target = File(nativePaks, pack.name)
            if (!valid && allowMissing) {
                val nativeValid = target.isFile && target.inputStream().use(GameFileIntegrity::fingerprint) == pack.fingerprint
                if (nativeValid) {
                    report("[BOT-FILES] RESOURCE_NATIVE_COPY file=${pack.name} result=PASS")
                } else {
                    check(!target.exists() || target.delete()) { "Cannot remove damaged bot resource alias" }
                    missing++
                    report("[BOT-FILES] RESOURCE_OPTIONAL file=${pack.name} result=NOT_AVAILABLE")
                }
                continue
            }
            check(valid) { "Bot match resource missing or damaged: ${pack.name}" }
            link(input, target, pack.fingerprint, report)
            report("[BOT-FILES] RESOURCE_PASS file=${pack.name} bytes=${pack.bytes} SHA256=${pack.sha256}")
        }
        return missing
    }

    fun link(source: File, destination: File, fingerprint: GameFileIntegrity.Fingerprint, report: (String) -> Unit) {
        link(source, destination, fingerprint, report, importedCopyIsValid = null)
    }

    // Only the pinned, regular file in our persistent private import directory may
    // back a symbolic alias. Other callers can supply transient sources and still
    // require the original hard-link or independent-copy behaviour.
    private fun link(source: File, destination: File, fingerprint: GameFileIntegrity.Fingerprint,
                     report: (String) -> Unit, importedCopyIsValid: (() -> Boolean)?) {
        destination.parentFile!!.mkdirs()
        val from = source.toPath().toAbsolutePath()
        val to = destination.toPath().toAbsolutePath()
        val relativeSource = if (importedCopyIsValid == null) null else to.parent.relativize(from)
        if (Files.isSymbolicLink(to)) {
            if (importedCopyIsValid != null && Files.readSymbolicLink(to) == relativeSource && Files.isSameFile(to, from)) return
        } else if (destination.isFile && Files.isSameFile(from, to)) return
        val temporary = File.createTempFile(".resource-", ".link", destination.parentFile)
        try {
            check(temporary.delete())
            val temp = temporary.toPath()
            val mode = when {
                tryLink { Files.createLink(temp, from) } -> "hard_link"
                relativeSource != null && tryLink { Files.createSymbolicLink(temp, relativeSource) } -> "symbolic_link"
                else -> null
            }
            val readableLink = mode != null && try {
                Files.isSameFile(temp, from) && Files.isReadable(temp)
            } catch (_: IOException) {
                false
            }
            if (readableLink) {
                check(temporary.renameTo(destination)) { "Cannot install match resource link" }
                if (importedCopyIsValid != null) report("[BOT-FILES] MATCH_FILE_SHARED file=${source.name} via=$mode")
            } else {
                val validCopy = Files.isRegularFile(to, LinkOption.NOFOLLOW_LINKS) && (importedCopyIsValid?.invoke()
                    ?: (runCatching { GameFileIntegrity.fingerprintFile(destination) }.getOrNull() == fingerprint))
                if (validCopy) return
                if (importedCopyIsValid != null) report("[BOT-FILES] MATCH_FILE_COPY_FALLBACK file=${source.name} bytes=${fingerprint.bytes}")
                source.inputStream().use { GameFileIntegrity(report).replace(it, destination, "native/${source.name}", fingerprint) }
            }
        } finally { temporary.delete() }
    }

    private inline fun tryLink(create: () -> Unit): Boolean = try {
        create()
        true
    } catch (_: IOException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    }
}
