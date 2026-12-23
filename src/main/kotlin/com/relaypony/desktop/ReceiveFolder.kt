package com.relaypony.desktop

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.nio.file.Files

internal val isWindows: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("windows")

/** Where received files go, and whether they can go there right now (issue #5). */
object ReceiveFolder {

    private const val NAME = "RelayPony"

    /** Settled once per launch, so files from one run never end up in two places. */
    val dir: File by lazy {
        choose(
            home = File(System.getProperty("user.home")),
            portableHome = Config.portableDataDir?.parentFile,
            windowsDownloads = if (isWindows) WindowsFolders.downloads() else null,
        ).absoluteFile
    }

    /**
     * - A portable copy: Downloads/RelayPony in the profile, or `received` beside the program when
     *   there is no Downloads there.
     * - Windows: RelayPony in the Downloads folder Windows reports, which the user may have moved to
     *   another drive. It is used even while that drive is missing, so the app can say what is
     *   wrong. Falling back to a folder beside the program lost files: an installed copy can't
     *   write to Program Files.
     * - Elsewhere: Downloads/RelayPony, then `received` in the working directory, then ~/RelayPony.
     */
    internal fun choose(
        home: File,
        portableHome: File?,
        windowsDownloads: File?,
        workingDirFallback: File? = if (isWindows) null else File("received"),
    ): File {
        val profileDownloads = File(home, "Downloads")
        return when {
            portableHome != null ->
                if (profileDownloads.isDirectory) File(profileDownloads, NAME) else File(portableHome, "received")
            windowsDownloads != null -> File(windowsDownloads, NAME)
            profileDownloads.isDirectory -> File(profileDownloads, NAME)
            workingDirFallback != null && usable(workingDirFallback) -> workingDirFallback
            else -> File(home, NAME)
        }
    }

    /** Whether a file can be written in [dir] now. Creates the folder when it can, and tries a real
     *  write: on Windows File.canWrite() says yes to folders that then refuse the file. */
    fun usable(dir: File): Boolean = runCatching {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        Files.delete(Files.createTempFile(dir.toPath(), ".relaypony-", ".tmp"))
        true
    }.getOrDefault(false)
}

/** Folders Windows keeps track of, which can be anywhere once the user moves them. */
internal object WindowsFolders {

    /** FOLDERID_Downloads, {374DE290-123F-4565-9164-39C4925E467B}, in a GUID's memory layout. */
    private val DOWNLOADS = intArrayOf(
        0x90, 0xE2, 0x4D, 0x37, 0x3F, 0x12, 0x65, 0x45, 0x91, 0x64, 0x39, 0xC4, 0x92, 0x5E, 0x46, 0x7B,
    ).map { it.toByte() }.toByteArray()

    /** Report the path without checking that it exists, for a drive that isn't connected. */
    private const val KF_FLAG_DONT_VERIFY = 0x4000

    /** The Downloads folder, or null when Windows won't say (or this isn't Windows). */
    fun downloads(): File? = runCatching {
        val id = Memory(DOWNLOADS.size.toLong()).apply { write(0, DOWNLOADS, 0, DOWNLOADS.size) }
        val out = PointerByReference()
        val hr = Function.getFunction("shell32", "SHGetKnownFolderPath")
            .invokeInt(arrayOf(id, KF_FLAG_DONT_VERIFY, Pointer.NULL, out))
        val text = out.value
        try {
            if (hr != 0 || text == null) null
            else text.getWideString(0).takeIf { it.isNotBlank() }?.let { File(it) }
        } finally {
            if (text != null) Function.getFunction("ole32", "CoTaskMemFree").invokeVoid(arrayOf(text))
        }
    }.getOrNull()
}
