package com.peerlink.app.bot

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

/** App-private working files; the installed game and its saved data remain read-only. */
internal object GameAssets {
    data class Prepared(val game: Context, val root: File, val missingMatchResources: Int = 0,
                        val savedDatabasePack: GameDatabaseUpdate.Pack? = null,
                        val engineVersion: String = GameDatabaseSchema.LEGACY_VERSION) {
        val project get() = File(root, "project/PesMobile")
        val database get() = File(root, "database")
        val useMissingMatchResourceFallback get() =
            engineVersion == GameDatabaseSchema.CURRENT_VERSION || missingMatchResources > 0
    }

    fun prepare(owner: Context, status: (String) -> Unit, audit: (String) -> Unit = {},
                allowMissingMatchResources: Boolean = false,
                releaseVerifiedCache: (File) -> Long = { 0 },
                fingerprintPrivateFile: (File) -> GameFileIntegrity.Fingerprint = GameFileIntegrity::fingerprintFile,
                engineVersion: String = GameDatabaseSchema.LEGACY_VERSION,
                lightGraphics: Boolean = false, preAccountHostOnly: Boolean = false): Prepared {
        val report = StringBuilder("PeerLink startup file audit\nstartedAtMillis=${System.currentTimeMillis()}\n" +
            "This is the last startup audit; exporting or reusing an engine does not rerun it.\n")
        val record: (String) -> Unit = { line -> report.appendLine(line); audit(line) }
        try {
            return prepareChecked(owner, status, record, allowMissingMatchResources, releaseVerifiedCache,
                fingerprintPrivateFile, engineVersion, lightGraphics, preAccountHostOnly)
        } catch (error: Exception) {
            record("[BOT-FILES] SUMMARY result=FAIL error=${error.javaClass.simpleName}: ${error.message}")
            throw error
        } finally {
            report.appendLine("finishedAtMillis=${System.currentTimeMillis()}")
            runCatching {
                val temporary = File.createTempFile(".file-audit-", ".tmp", owner.filesDir)
                try {
                    temporary.outputStream().use { it.write(report.toString().toByteArray()); it.fd.sync() }
                    check(temporary.renameTo(auditReportFile(owner))) { "Cannot save startup file audit" }
                } finally { temporary.delete() }
            }.onFailure { audit("[BOT-FILES] REPORT_SAVE_FAILED error=${it.javaClass.simpleName}") }
        }
    }

    fun auditReportFile(owner: Context): File = File(owner.filesDir, "bot-startup-file-audit.txt")

    /** Missing current-version match assets are tolerated only for a disposable host probe. */
    internal fun enforceCurrentLabMatchResources(unavailable: Int, preAccountHostOnly: Boolean,
                                                  lab: Boolean, headless: Boolean, audit: (String) -> Unit) {
        require(unavailable >= 0)
        if (unavailable == 0) return
        check(preAccountHostOnly && lab && headless) {
            "Could not read $unavailable verified eFootball match files. Export diagnostics for details."
        }
        audit("[BOT-FILES] PRE_ACCOUNT_HOST_ONLY missingMatchFiles=$unavailable matchReady=false")
    }

    /** A disposable host probe may try startup without the game's data packs. */
    internal fun mayProbeWithoutCorePacks(hostOnly: Boolean, lab: Boolean, headless: Boolean): Boolean =
        hostOnly && lab && headless

    internal fun startupCommand(project: File, serialRender: Boolean): String {
        val render = if (serialRender) "-norenderthread -norhithread " else ""
        return render + "-opengl -nosound -unattended -NoSplash -culture=en -featureleveles31 " +
            "-ResX=320 -ResY=180 -ProjectDir=${project.absolutePath}/\n"
    }

    private fun writeStartupCommand(owner: Context, root: File, prepared: Prepared,
                                    integrity: GameFileIntegrity, engineVersion: String, lightGraphics: Boolean) {
        val serialRender = lightGraphics && com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB &&
            engineVersion == GameDatabaseSchema.CURRENT_VERSION && BotRendering.headless(owner) &&
            android.app.Application.getProcessName() == owner.packageName + ":botengine"
        val command = startupCommand(prepared.project, serialRender)
        for (relative in listOf("internal/UE4CommandLine.txt", "internal/UE4Game/PesMobile/UE4CommandLine.txt",
            "external/UE4Game/PesMobile/UE4CommandLine.txt", "external/PesMobile/UE4CommandLine.txt")) {
            integrity.ensure(File(root, relative), relative) { command.byteInputStream() }
        }
    }

    private fun packStamp(file: File): String? = runCatching {
        val stat = Os.lstat(file.absolutePath)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L ||
            stat.st_ctim.tv_nsec == 0L && stat.st_mtim.tv_nsec == 0L) return null
        "${stat.st_dev}/${stat.st_ino}/${stat.st_size}/${stat.st_ctim.tv_sec}.${stat.st_ctim.tv_nsec}/" +
            "${stat.st_mtim.tv_sec}.${stat.st_mtim.tv_nsec}"
    }.getOrNull()

    // Match-resource aliases can be private hard links. Use inode, ownership,
    // size and nanosecond change times to reuse a prior pinned digest without
    // rereading gigabytes on every room creation.
    private fun privateResourceStamp(file: File): String? = runCatching {
        val stat = Os.lstat(file.absolutePath)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != android.os.Process.myUid() ||
            stat.st_ctim.tv_nsec == 0L && stat.st_mtim.tv_nsec == 0L) return null
        "${stat.st_dev}/${stat.st_ino}/${stat.st_size}/${stat.st_ctim.tv_sec}.${stat.st_ctim.tv_nsec}/" +
            "${stat.st_mtim.tv_sec}.${stat.st_mtim.tv_nsec}"
    }.getOrNull()

    private fun prepareChecked(owner: Context, status: (String) -> Unit, audit: (String) -> Unit,
                               allowMissingMatchResources: Boolean,
                               releaseVerifiedCache: (File) -> Long,
                               fingerprintPrivateFile: (File) -> GameFileIntegrity.Fingerprint,
                               engineVersion: String, lightGraphics: Boolean,
                               preAccountHostOnly: Boolean): Prepared {
        val tableStrides = GameDatabaseSchema.stridesFor(engineVersion)
        val legacy = engineVersion == GameDatabaseSchema.LEGACY_VERSION
        val installed = checkNotNull(EngineBridge.installedGame(owner)) { "Installed eFootball package files are unavailable" }
        check(installed.versionName == engineVersion &&
            (legacy || installed.versionCode == GameDatabaseSchema.CURRENT_CODE)) {
            "Installed eFootball ${installed.versionName} does not match the verified $engineVersion engine"
        }
        val game = owner.createPackageContext("jp.konami.pesam", Context.CONTEXT_IGNORE_SECURITY)
        val app = game.applicationInfo
        val archivePaths = listOf(app.sourceDir) + app.splitSourceDirs.orEmpty().sorted()
        check(game.packageResourcePath == installed.archivePaths.first() && archivePaths == installed.archivePaths) {
            "Installed game changed while opening its assets. Retry when the update finishes."
        }
        val identity = "${installed.versionName}:${installed.versionCode}:${installed.lastUpdateTime}:" +
            installed.archivePaths.joinToString("|")
        audit("[BOT-FILES] SOURCE installation=$identity")
        val optionalSources = " plus optional owner_imported_database_update"
        audit("[BOT-FILES] SCOPE installed_APK_libraries_and_assets$optionalSources")
        var advisedFiles = 0
        var advisedBytes = 0L
        val integrity = GameFileIntegrity(audit, { file ->
            if (file.length() >= 1024L * 1024) {
                val bytes = releaseVerifiedCache(file)
                if (bytes > 0) {
                    advisedFiles++
                    advisedBytes += bytes
                }
            }
        }, fingerprintPrivateFile)
        val root = File(owner.filesDir, "bot-game-$engineVersion")
        check(root.isDirectory || root.mkdirs()) { "Cannot create bot working files" }
        val fingerprints = InstalledAssetFingerprints(File(owner.cacheDir, "bot-installed-assets-v1"), identity)
        var reusedSourceBytes = 0L
        fun ensureInstalled(destination: File, label: String, key: String = label,
                            open: () -> java.io.InputStream): GameFileIntegrity.Fingerprint {
            var sourceOpened = false
            val verified = integrity.ensure(destination, label, installedSource = fingerprints[key]) {
                sourceOpened = true
                open()
            }
            fingerprints[key] = verified
            if (!sourceOpened) reusedSourceBytes += verified.bytes
            return verified
        }
        val prepared = Prepared(game, root, engineVersion = engineVersion)
        val assets = game.assets
        val installedAssetNames = assets.list("").orEmpty()
        val names = installedAssetNames.filter {
            it.endsWith("_all.cpk") || it.endsWith("_and.cpk") || it.contains("_eng_") && it.endsWith(".cpk")
        }.sorted()
        if ("dt200_mobile_all.cpk" !in names &&
            mayProbeWithoutCorePacks(preAccountHostOnly, EngineBridge.updatedRoomLab(owner), allowMissingMatchResources)) {
            for (path in listOf("assets", "project/PesMobile", "database")) {
                val dir = File(root, path)
                check(dir.isDirectory || dir.mkdirs()) { "Cannot prepare the isolated startup probe" }
            }
            writeStartupCommand(owner, root, prepared, integrity, engineVersion, lightGraphics)
            audit("[BOT-FILES] PRE_ACCOUNT_HOST_ONLY corePacks=missing matchReady=false")
            return Prepared(game, root, missingMatchResources = 1, engineVersion = engineVersion)
        }
        check("dt200_mobile_all.cpk" in names) { "Installed game's database pack is missing" }
        val assetDir = File(root, "assets")
        var databasePackHash = ""
        status("Checking ${names.size} installed game packs")
        for (name in names) {
            val key = "assets/$name"
            var opened = false
            val pack = integrity.ensurePack(File(assetDir, name), key, fingerprints, ::packStamp) {
                opened = true
                assets.open(name)
            }
            if (!opened) reusedSourceBytes += pack.bytes
            if (name == "dt200_mobile_all.cpk") databasePackHash = pack.sha256
        }
        status("Checking bot match resources")
        val projectRoot = File(root, "project")
        val resources = linkedMapOf<String, GameFileIntegrity.Fingerprint>()
        val repairs = mutableSetOf<String>()
        // One comparison pass, then a second pass only when a copy needs repair.
        // Do not inflate the whole ZIP or repeatedly scan it for each resource.
        ZipInputStream(assets.open("pc0000_mobile_and.pak").buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val destination = resourceDestination(projectRoot, entry.name)
                if (!entry.isDirectory) {
                    check(entry.name !in resources) { "Duplicate game resource ${entry.name}" }
                    val (expected, matches) = integrity.inspect(zip, destination, "project/${entry.name}")
                    resources[entry.name] = expected
                    if (!matches) repairs.add(entry.name)
                }
                zip.closeEntry()
            }
        }
        check(resources.size == 5) { "Unsupported game resource pack: ${resources.size} files, expected 5" }
        if (repairs.isNotEmpty()) ZipInputStream(assets.open("pc0000_mobile_and.pak").buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val destination = resourceDestination(projectRoot, entry.name)
                if (entry.name in repairs) {
                    integrity.replace(zip, destination, "project/${entry.name}", resources.getValue(entry.name))
                    repairs.remove(entry.name)
                }
                zip.closeEntry()
            }
        }
        check(repairs.isEmpty()) { "Source resource pack changed during verification" }
        prepared.database.mkdirs()
        var databaseTables = 0
        GameArchive(File(assetDir, "dt200_mobile_all.cpk")).use { archive ->
            val prefix = "common/etc/pesdb/"
            val required = if (legacy) tableStrides.keys else tableStrides.keys + GameDatabaseSchema.extraTables
            val tables = if (legacy) {
                archive.names().filter { it.startsWith(prefix) && it.endsWith(".bin") }
            } else {
                // Digest filenames cannot be reversed to recover logical table names.
                required.map { prefix + it }.filter(archive::contains)
            }
            val found = tables.map { it.substringAfterLast('/') }.toSet()
            check(found.containsAll(required) && tables.size == found.size) {
                "Required database tables missing or duplicated: missing=${required - found}"
            }
            databaseTables = tables.size
            audit("[BOT-FILES] DATABASE_SET nativeRequired=${tableStrides.size} present=${tables.size} " +
                "additional=${found - tableStrides.keys}")
            for (name in tables.sorted()) {
                val table = name.substringAfterLast('/')
                val stride = tableStrides[table]
                val outputName = table.removeSuffix(".bin") + ".decoded"
                val decoded by lazy(LazyThreadSafetyMode.NONE) {
                    GameArchive.decodeDatabase(archive.read(name)).also {
                        if (stride != null) GameDatabaseSchema.validate(table, it.size, engineVersion)
                    }
                }
                val verified = ensureInstalled(File(prepared.database, outputName), "database/$outputName",
                    "decoded-v1/$databasePackHash/$outputName") { decoded.inputStream() }
                val records = if (stride != null) {
                    GameDatabaseSchema.validate(table, Math.toIntExact(verified.bytes), engineVersion)
                } else null
                audit("[BOT-FILES] DATABASE table=$table decodedBytes=${verified.bytes} " +
                    "recordStride=${stride ?: "not_in_native_builder"} records=${records ?: "not_checked"} container=VALID")
            }
        }
        // These switches affect only the private engine launched by the bot
        // service. The installed game and the paired reference process keep
        // their own startup options.
        writeStartupCommand(owner, root, prepared, integrity, engineVersion, lightGraphics)
        // These are the actual private paths resolved by FAndroidPlatformFile.
        val nativeRoot = File(root, "internal/UE4Game/PesMobile")
        for ((name, fingerprint) in resources) {
            val source = File(projectRoot, name)
            val target = File(nativeRoot, name)
            GameResourcePacks.link(source, target, fingerprint, audit)
            audit("[BOT-FILES] NATIVE_RESOURCE result=PASS file=native/$name shared=${Files.isSameFile(source.toPath(), target.toPath())} " +
                "bytes=${fingerprint.bytes} SHA256=${fingerprint.sha256}")
        }
        val nativePaks = File(nativeRoot, "PesMobile/Content/Paks")
        // The base ZIP has only five files. Other installed IoStore triplets
        // and the original downloaded match packs are separate resources.
        for (name in installedAssetNames.filter {
            Regex("pc[0-9]{4}_mobile_and\\.(pak|utoc|ucas)").matches(it) && it != "pc0000_mobile_and.pak"
        }.sorted()) {
            val source = File(prepared.project, "Content/Paks/$name")
            val fingerprint = ensureInstalled(source, "packaged/$name") { assets.open(name) }
            GameResourcePacks.link(source, File(nativePaks, name), fingerprint, audit)
        }
        val missingMatchResources = if (legacy) {
            GameResourcePacks.verifyAndLink(owner, nativePaks, audit, allowMissingMatchResources)
        } else if (EngineBridge.updatedRoomLab(owner)) {
            val verifiedInThisRun = mutableMapOf<Pair<String, GameFileIntegrity.Fingerprint>, Boolean>()
            val unavailable = GameResourcePacks.linkCurrentLab(owner, File(prepared.project, "Content/Paks"),
                nativePaks, audit, integrity, progress = { current, total ->
                    status("Preparing match file $current of $total")
                }) { file, pack ->
                if (!file.isFile || Files.isSymbolicLink(file.toPath())) false else {
                    val before = privateResourceStamp(file)
                    val memoKey = before?.let { it to pack.fingerprint }
                    val key = "updated-lab-resource/${file.absolutePath}"
                    val previous = memoKey?.let { verifiedInThisRun[it] }
                    when {
                        previous != null -> previous
                        fingerprints.hasVerifiedCopy(key, before, pack.fingerprint) -> {
                            if (memoKey != null) verifiedInThisRun[memoKey] = true
                            true
                        }
                        else -> {
                            val matches = runCatching { fingerprintPrivateFile(file) == pack.fingerprint }.getOrDefault(false)
                            val after = privateResourceStamp(file)
                            if (matches && before != null && before == after) {
                                fingerprints.rememberCopy(key, before, pack.fingerprint)
                                if (memoKey != null) verifiedInThisRun[memoKey] = true
                            }
                            matches && (before == null || before == after)
                        }
                    }
                }
            }
            enforceCurrentLabMatchResources(unavailable, preAccountHostOnly,
                EngineBridge.updatedRoomLab(owner), allowMissingMatchResources, audit)
            unavailable
        } else {
            audit("[BOT-FILES] RESOURCE_SET status=installed_assets_only version=$engineVersion")
            0
        }
        val savedDatabasePack = GameDatabaseUpdate.stage(owner, root, engineVersion, audit)
        check(EngineBridge.installedGame(owner) == installed) {
            "Installed game changed during verification. Retry when the update finishes."
        }
        val cacheSaved = fingerprints.save()
        audit("[BOT-FILES] INSTALLATION_CACHE reusedSourceBytes=$reusedSourceBytes saved=$cacheSaved")
        audit("BOT_MEMORY_CACHE phase=verified_copies advisedFiles=$advisedFiles advisedBytes=$advisedBytes")
        audit("[BOT-FILES] SUMMARY result=PASS verified=${integrity.verified} repaired=${integrity.repaired} " +
            "cpk=${names.size} resources=${resources.size} nativeResources=${resources.size} " +
            "databaseTables=$databaseTables nativeDatabaseTables=${tableStrides.size} " +
            "savedDatabaseUpdateStaged=${savedDatabasePack != null}")
        return prepared.copy(missingMatchResources = missingMatchResources, savedDatabasePack = savedDatabasePack)
    }

    private fun resourceDestination(root: File, name: String): File {
        check(name.startsWith("PesMobile/Content/Paks/")) { "Unexpected game resource path $name" }
        val destination = File(root, name)
        check(destination.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "Unsafe game resource path" }
        return destination
    }
}
