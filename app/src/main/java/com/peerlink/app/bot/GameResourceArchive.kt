package com.peerlink.app.bot

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Import only the pinned lab match files; every installed byte is verified. */
internal object GameResourceArchive {
    fun import(input: InputStream, cache: File, packs: List<GameResourcePacks.Pack>,
               report: (String) -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> }) {
        val names = packs.associateBy { it.name }
        require(names.isNotEmpty() && names.size == packs.size && names.keys.all {
            Regex("pc[0-9]{4}_mobile_and\\.(pak|utoc|ucas)").matches(it)
        }) { "Invalid expected match-file list" }
        val seen = mutableSetOf<String>()
        val integrity = GameFileIntegrity(report)
        ZipInputStream(input.buffered(128 * 1024)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                check(!entry.isDirectory && entry.name in names && seen.add(entry.name)) {
                    "The archive contains unexpected or duplicate files"
                }
                val pack = names.getValue(entry.name)
                check(entry.size < 0 || entry.size == pack.bytes) { "Wrong match-file size" }
                val destination = File(cache, pack.name)
                val alreadyVerified = destination.isFile && runCatching {
                    GameFileIntegrity.fingerprintFile(destination) == pack.fingerprint
                }.getOrDefault(false)
                val bounded = GameResourcePacks.bounded(zip, pack.bytes)
                if (alreadyVerified) {
                    check(GameFileIntegrity.fingerprint(bounded) == pack.fingerprint) { "Wrong match-file content" }
                } else {
                    integrity.replace(bounded, destination, "import/${pack.name}", pack.fingerprint)
                }
                zip.closeEntry()
                progress(seen.size, packs.size)
            }
        }
        check(seen == names.keys) { "The archive is missing match files" }
        report("[BOT-FILES] CURRENT_LAB_ARCHIVE result=PASS files=${seen.size}")
    }
}
