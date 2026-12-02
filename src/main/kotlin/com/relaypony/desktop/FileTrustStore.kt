package com.relaypony.desktop

import com.relaypony.session.pairing.PinnedDevice
import com.relaypony.session.pairing.TrustStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Desktop trust store: the pinned devices this computer may send to, keyed by handle, persisted as
 * JSON. Implements the same `TrustStore` the phones use, so `Pairing` / `Sas` and the send gate all
 * work unchanged. Security note (as on every platform): trust is keyed on the age HANDLE, never the
 * display name — a spoofed name over mDNS changes nothing.
 *
 * A device can also carry a nickname the user chose here (as on the phones since 4.1). It is kept
 * beside the pin, never leaves this computer, and wins over the name the device gave for every
 * label; [pin] only ever replaces the given name, so pairing again or an inbox announcement can't
 * undo a rename.
 */
class FileTrustStore(private val file: File) : TrustStore {

    @Serializable
    private data class Entry(val handle: String, val name: String, val pinnedAtEpochMs: Long, val nickname: String? = null)

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val entriesSerializer = ListSerializer(Entry.serializer())
    /** Each device under the name it gave for itself. */
    private val byHandle = LinkedHashMap<String, PinnedDevice>()
    private val nicknames = HashMap<String, String>()

    init {
        if (file.exists()) runCatching {
            json.decodeFromString(entriesSerializer, file.readText()).forEach {
                byHandle[it.handle] = PinnedDevice(it.handle, it.name, it.pinnedAtEpochMs)
                it.nickname?.takeIf { n -> n.isNotBlank() }?.let { n -> nicknames[it.handle] = n }
            }
        }
    }

    @Synchronized override fun pin(handle: String, name: String, nowMs: Long) {
        require(handle.isNotEmpty()) { "cannot pin an empty handle" }
        byHandle[handle] = PinnedDevice(handle, name, nowMs)
        persist()
    }

    @Synchronized override fun isPinned(handle: String): Boolean = byHandle.containsKey(handle)
    @Synchronized override fun get(handle: String): PinnedDevice? = byHandle[handle]?.let { labelled(it) }
    @Synchronized override fun all(): List<PinnedDevice> = byHandle.values.map { labelled(it) }
    @Synchronized override fun remove(handle: String) { byHandle.remove(handle); nicknames.remove(handle); persist() }

    private fun labelled(d: PinnedDevice): PinnedDevice =
        nicknames[d.recipientHandle]?.let { PinnedDevice(d.recipientHandle, it, d.pinnedAtEpochMs) } ?: d

    /** The nickname the user gave [handle] on this computer, or null when it has none. */
    @Synchronized fun nickname(handle: String): String? = nicknames[handle]

    /** The name the device gave for itself when it paired, whatever it is called here. */
    @Synchronized fun givenName(handle: String): String? = byHandle[handle]?.name

    /** Set or, with a blank [nickname], clear the local name for a paired device. */
    @Synchronized fun rename(handle: String, nickname: String) {
        if (!byHandle.containsKey(handle)) return
        if (nickname.isBlank()) nicknames.remove(handle) else nicknames[handle] = nickname
        persist()
    }

    private fun persist() {
        file.parentFile?.mkdirs()
        val list = byHandle.values.map { Entry(it.recipientHandle, it.name, it.pinnedAtEpochMs, nicknames[it.recipientHandle]) }
        file.writeText(json.encodeToString(entriesSerializer, list))
    }
}
