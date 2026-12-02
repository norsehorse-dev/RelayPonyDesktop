package com.relaypony.desktop

import com.relaypony.session.pairing.PqPeer
import com.relaypony.session.pairing.PqPeerStore
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE

/**
 * Each paired device's post-quantum key exchange state (PROTOCOL_v4 section 4): its hybrid public
 * key and the two shared secrets the pair key is built from. The secrets are as sensitive as the
 * identity, so the file gets the same protection the identity file has: readable by its owner
 * only (0600 on POSIX). One line per device, the handle, a tab, then the record.
 *
 * Records are cached after the first read. The GUI and the command line are separate processes
 * over the same file: the GUI runs the exchange and writes, the command line only reads.
 */
class FilePqPeerStore(private val file: File = File(Config.configDir, "pq-peers")) : PqPeerStore {
    private val cache = LinkedHashMap<String, PqPeer>()
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        runCatching {
            file.readLines().forEach { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEach
                runCatching { PqPeer.decode(line.substring(tab + 1)) }.getOrNull()?.let { cache[line.substring(0, tab)] = it }
            }
        }
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(cache.entries.joinToString("") { "${it.key}\t${it.value.encode()}\n" })
            runCatching { Files.setPosixFilePermissions(tmp.toPath(), setOf(OWNER_READ, OWNER_WRITE)) }
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                runCatching { Files.setPosixFilePermissions(file.toPath(), setOf(OWNER_READ, OWNER_WRITE)) }
                tmp.delete()
            }
        }
    }

    @Synchronized override fun get(handle: String): PqPeer? { load(); return cache[handle] }

    @Synchronized override fun put(handle: String, peer: PqPeer) { load(); cache[handle] = peer; save() }

    @Synchronized override fun remove(handle: String) { load(); if (cache.remove(handle) != null) save() }

    @Synchronized override fun all(): Map<String, PqPeer> { load(); return LinkedHashMap(cache) }
}
