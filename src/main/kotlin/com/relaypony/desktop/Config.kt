package com.relaypony.desktop

import java.io.File

/** Where the desktop CLI keeps its identity/trust, and where received files land. Uses %APPDATA% on
 *  Windows and XDG (~/.config) on Linux/macOS, or a `data` folder beside the program in a portable
 *  copy (see [portableDataDir]). Override the device name with RELAYPONY_NAME. */
object Config {

    /** The marker file that makes a copy of the app portable. The Windows portable zip ships it. */
    const val PORTABLE_MARKER = "portable.txt"

    /**
     * The `data` folder of a portable copy, or null for an installed one. A copy is portable when
     * [PORTABLE_MARKER] sits next to the launcher, whose path the packaged launcher passes in
     * `jpackage.app-path`. If the folder can't be written (the copy sits somewhere read-only), the
     * app falls back to the user profile so it still starts.
     */
    val portableDataDir: File? = run {
        val launcher = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() } ?: return@run null
        val home = File(launcher).absoluteFile.parentFile ?: return@run null
        if (!File(home, PORTABLE_MARKER).isFile) return@run null
        val data = File(home, "data")
        val writable = runCatching {
            data.mkdirs()
            val probe = File(data, ".write-test")
            probe.writeText("")
            probe.delete()
            true
        }.getOrDefault(false)
        if (writable) data else null
    }

    val configDir: File = portableDataDir ?: run {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val base = if (os.contains("win")) {
            // Windows convention: %APPDATA%\relaypony (roaming profile), e.g. C:\Users\me\AppData\Roaming.
            System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let { File(it) }
                ?: File(System.getProperty("user.home"), "AppData\\Roaming")
        } else {
            // XDG on Linux; macOS has no XDG by default and falls through to ~/.config, which is fine there.
            System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let { File(it) }
                ?: File(System.getProperty("user.home"), ".config")
        }
        File(base, "relaypony").apply { mkdirs() }
    }

    val identityFile: File = File(configDir, "identity")
    val trustFile: File = File(configDir, "trust.json")
    val nameFile: File = File(configDir, "name")
    val themeFile: File = File(configDir, "theme")

    /**
     * The port we prefer to listen on. It used to be whatever the OS handed out, which meant the
     * address changed every run: you could not write a firewall rule for it, and you could not tell
     * anyone where to reach you if mDNS was not getting through. A stable default fixes both. If it
     * is already taken we still fall back to an OS-assigned port (see [LocalNet.listen]).
     *
     * Override with RELAYPONY_PORT; set RELAYPONY_PORT=0 for the old ephemeral behaviour.
     */
    const val DEFAULT_PORT = com.relaypony.transport.Beacon.DEFAULT_TRANSFER_PORT

    val listenPort: Int =
        System.getenv("RELAYPONY_PORT")?.trim()?.toIntOrNull()?.takeIf { it in 0..65535 } ?: DEFAULT_PORT

    /** The auto-detected default name (env override, else hostname, else a friendly fallback). */
    val deviceName: String =
        System.getenv("RELAYPONY_NAME")?.takeIf { it.isNotBlank() }
            ?: runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "${System.getProperty("user.name") ?: "Desktop"}'s computer"

    /** The name this device actually goes by: a user-saved override if present, else [deviceName].
     *  RELAYPONY_NAME still wins so a scripted/server deploy can pin a name regardless of the file. */
    fun loadName(): String {
        System.getenv("RELAYPONY_NAME")?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { nameFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() } }
            .getOrNull() ?: deviceName
    }

    /** Persist a user-chosen device name (used by the GUI Settings screen). Best-effort. */
    fun saveName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        runCatching {
            configDir.mkdirs()
            nameFile.writeText(clean)
        }
    }

    /** The saved appearance choice; "match system" when nothing (or something unknown) is saved. */
    fun loadTheme(): ThemeMode =
        runCatching { themeFile.takeIf { it.exists() }?.readText()?.trim()?.let { ThemeMode.valueOf(it) } }
            .getOrNull() ?: ThemeMode.SYSTEM

    /** Persist the appearance choice from Settings. Best-effort. */
    fun saveTheme(mode: ThemeMode) {
        runCatching {
            configDir.mkdirs()
            themeFile.writeText(mode.name)
        }
    }

    /** Default inbox: ~/Downloads/RelayPony if Downloads exists, else ./received. */
    fun defaultInbox(): File {
        val downloads = File(System.getProperty("user.home"), "Downloads")
        val dir = if (downloads.isDirectory) File(downloads, "RelayPony") else File("received")
        return dir.apply { mkdirs() }
    }
}
