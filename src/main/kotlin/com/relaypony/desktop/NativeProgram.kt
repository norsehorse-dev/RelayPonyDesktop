package com.relaypony.desktop

import java.io.File

/**
 * The Windows build is a native program (#7): RelayPony compiled ahead of time, with no Java
 * beside it. The packaged Java builds are told where they are and which version they are by their
 * launcher. A native one has to work that out, before anything asks.
 */
internal object NativeProgram {

    val running: Boolean = System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime"

    /**
     * Sets what the Java launcher would have passed. Call it first thing in main: [Config], [APP_VERSION]
     * and the window code each read these once.
     */
    fun prepare() {
        if (!running) return
        val program = ProcessHandle.current().info().command().orElse(null)?.let { File(it).absoluteFile } ?: return
        val folder = program.parentFile ?: return
        default("jpackage.app-path", program.path)
        // Where the desktop code looks for its fonts and libraries, and the window code for its own.
        val libraries = File(folder, "app").takeIf { it.isDirectory } ?: folder
        System.setProperty("java.home", libraries.path)
        default("skiko.library.path", libraries.path)
        default("compose.application.configure.swing.globals", "true")
        NativeProgram::class.java.getResource("/relaypony-version.txt")?.readText()?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { default("jpackage.app-version", it) }
    }

    private fun default(name: String, value: String) {
        if (System.getProperty(name).isNullOrBlank()) System.setProperty(name, value)
    }
}
