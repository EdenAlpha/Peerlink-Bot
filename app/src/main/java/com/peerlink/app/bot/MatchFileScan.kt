package com.peerlink.app.bot

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipFile

/**
 * Compare the 30 known match files separately from the startup APKs and PeerLink's cache.
 * An Android package installer is a distribution hint, never proof of a complete download.
 * Only existing, normally readable copies count. The scan never follows directory links,
 * reads saves, requests permission, calls the helper or modifies an existing import.
 */
internal object MatchFileScan {
    enum class Origin(val label: String) {
        PLAY("Google Play"), OTHER("Another installer"), UNKNOWN("Unknown")
    }
    fun installer(name: String?) = when {
        name == "com.android.vending" -> Origin.PLAY
        name.isNullOrBlank() -> Origin.UNKNOWN
        else -> Origin.OTHER
    }

    enum class State { UNCHANGED, CHANGED, CONFLICT, UNREADABLE, NOT_VISIBLE }
    data class Entry(val name: String, val state: State, val actual: GameFileIntegrity.Fingerprint?)
    data class Report(val origin: Origin, val rows: List<Entry>, val partialAccess: Boolean) {
        val measured = rows.count { it.actual != null }
        val same = rows.count { it.state == State.UNCHANGED }
        val changed = rows.count { it.state == State.CHANGED }
        val conflicts = rows.count { it.state == State.CONFLICT }
        val bytes = rows.sumOf { it.actual?.bytes ?: 0L }

        fun summary(): String = buildString {
            append("Installer · ${origin.label}. ")
            if (measured == 0) {
                append("PeerLink couldn’t verify any of the ${rows.size} match files in the game. ")
            } else {
                append("Read ${measured} of ${rows.size} known match files from the game. ")
                append("$same match 11.2.0 and $changed differ. ")
            }
            if (conflicts > 0) append("Found conflicting copies for $conflicts files. ")
            if (measured < rows.size) {
                append("Android can keep downloads private. Check download progress in eFootball.")
            } else {
                append("This comparison alone can’t confirm the full 11.2.1 download.")
            }
        }

        // Deliberately excludes storage paths, other app names, player IDs and device data.
        fun text(installedFiles: Int, previous: Int) = buildString {
            appendLine("PeerLink game file check")
            appendLine("eFootball ${BotBuildCheck.VERSION} (${BotBuildCheck.CODE})")
            appendLine("Installer\t${origin.label}")
            appendLine("Installed files verified\t$installedFiles")
            appendLine("Known match files read\t$measured/${rows.size}")
            appendLine("Known bytes read\t$bytes")
            appendLine("Limited visibility\t$partialAccess")
            appendLine("Previous import verified\t$previous/${rows.size}")
            appendLine("Comparison baseline\t11.2.0")
            appendLine("File\tComparison\tBytes\tSHA-256")
            for (row in rows) appendLine("${row.name}\t${row.state}\t${row.actual?.bytes ?: "-"}\t${row.actual?.sha256 ?: "-"}")
        }
    }

    private const val MAX_SIZE = 1_000_000_000L
    private const val MAX_ENTRIES = 8192
    private val packName = Regex("pc[0-9]{4}_mobile_and\\.(pak|utoc|ucas)")

    fun inspect(archives: List<String>, directory: File?, packs: List<GameResourcePacks.Pack>, origin: Origin,
                onRead: (Int, Int) -> Unit = { _, _ -> }): Report {
        val baseline = packs.associate { it.name to it.fingerprint }
        require(baseline.isNotEmpty() && baseline.size == packs.size && baseline.keys.all(packName::matches))
        val measured = mutableMapOf<String, GameFileIntegrity.Fingerprint>()
        val unreadable = mutableSetOf<String>()
        val conflicts = mutableSetOf<String>()
        val attempts = mutableMapOf<String, Int>()
        var incomplete = false

        fun observe(name: String, length: Long, open: () -> InputStream) {
            if (name !in baseline || name in conflicts) return
            val count = (attempts[name] ?: 0) + 1
            attempts[name] = count
            if (count > 2) {
                conflicts.add(name)
                return
            }
            if (length !in 1..MAX_SIZE) {
                unreadable.add(name)
                return
            }
            onRead(attempts.size, packs.size)
            try {
                val value = open().use { stream ->
                    GameFileIntegrity.fingerprint(GameResourcePacks.bounded(stream, length) {
                        throw IOException("Match download changed during verification")
                    })
                }
                if (value.bytes != length) unreadable.add(name)
                else if (measured.put(name, value)?.let { it != value } == true) conflicts.add(name)
            } catch (_: IOException) {
                unreadable.add(name)
            } catch (_: SecurityException) {
                unreadable.add(name)
            } catch (_: UnsupportedOperationException) {
                unreadable.add(name)
            }
        }
        for (path in archives) ZipFile(path).use { zip ->
            for (entry in zip.entries()) {
                if (!entry.name.startsWith("assets/") || entry.isDirectory) continue
                val name = entry.name.removePrefix("assets/")
                if (name in baseline) observe(name, entry.size) { zip.getInputStream(entry) }
            }
        }
        val root = try {
            directory?.toPath()?.takeIf { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
        } catch (_: SecurityException) {
            null
        }
        if (root == null) {
            incomplete = true
        } else try {
            var visited = 0
            Files.walkFileTree(root, emptySet(), 10, object : SimpleFileVisitor<Path>() {
                private fun limit(): FileVisitResult {
                    if (++visited <= MAX_ENTRIES) return FileVisitResult.CONTINUE
                    incomplete = true
                    return FileVisitResult.TERMINATE
                }
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) = limit()
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val name = file.fileName.toString()
                    if (name in baseline && attrs.isRegularFile && !attrs.isSymbolicLink) {
                        observe(name, attrs.size()) { Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS) }
                        val now = try {
                            Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                        } catch (_: IOException) {
                            null
                        } catch (_: SecurityException) {
                            null
                        }
                        if (now == null || !now.isRegularFile || attrs.size() != now.size() ||
                            attrs.lastModifiedTime() != now.lastModifiedTime() || attrs.fileKey() != now.fileKey()) {
                            unreadable.add(name)
                        }
                    }
                    return limit()
                }
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    incomplete = true
                    return limit()
                }
            })
        } catch (_: IOException) {
            incomplete = true
        } catch (_: SecurityException) {
            incomplete = true
        }
        val rows = baseline.map { (name, old) ->
            val actual = measured[name]
            when {
                name in conflicts -> Entry(name, State.CONFLICT, null)
                name in unreadable -> Entry(name, State.UNREADABLE, null)
                actual == null -> Entry(name, State.NOT_VISIBLE, null)
                actual == old -> Entry(name, State.UNCHANGED, actual)
                else -> Entry(name, State.CHANGED, actual)
            }
        }
        return Report(origin, rows, incomplete || unreadable.isNotEmpty() || conflicts.isNotEmpty())
    }
}
