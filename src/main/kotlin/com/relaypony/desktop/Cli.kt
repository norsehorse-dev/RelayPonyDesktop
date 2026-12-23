package com.relaypony.desktop

import com.sun.jna.Function
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

/** What the command line exits with, for scripts (issue #8). Listed in the usage text and README. */
internal object ExitCode {
    /** The connection, the relay or the transfer failed, or pairing didn't finish. */
    const val FAILED = 1

    /** The command line is wrong, or a file on it doesn't exist. */
    const val USAGE = 2

    /** The device wasn't found on this network. */
    const val NOT_FOUND = 3

    /** The device isn't paired with this computer, or it refused the files. */
    const val REFUSED = 4
}

/** Ends a command: [lines] go to stderr and the process exits with [code]. */
internal class CliError(val code: Int, vararg val lines: String) : Exception(lines.firstOrNull())

/** The command's name, for messages. On Windows it is the console program beside RelayPony.exe. */
internal val CMD: String = if (isWindows) "relaypony-cli" else "relaypony"

/** `~` and `~/x` as the home folder. Only at the start: Windows short paths have a ~ inside them
 *  (C:\Users\RUNNER~1), and cmd and PowerShell leave ~ for the program to expand. */
internal fun pathArg(path: String, home: String = System.getProperty("user.home")): File = when {
    path == "~" -> File(home)
    path.startsWith("~/") || path.startsWith("~\\") -> File(home, path.substring(2))
    else -> File(path)
}

/** The app's version: what jpackage stamped into this build, or "dev" from ./gradlew run. */
internal val APP_VERSION: String = System.getProperty("jpackage.app-version") ?: "dev"

/**
 * Makes a Windows console show what the other platforms' terminals do. A console starts in an old
 * code page, where the bullets, ellipses and device names here come out as question marks, and may
 * ignore the colour codes the pairing QR is drawn with. Both settings belong to the console, not
 * to this process, so they are put back on exit. Output sent to a file or a pipe is left alone.
 */
internal object WindowsConsole {
    private const val STDOUT = -11
    private const val STDERR = -12
    private const val UTF8 = 65001
    private const val ENABLE_VIRTUAL_TERMINAL_PROCESSING = 0x0004

    fun prepare() {
        if (!isWindows) return
        runCatching {
            val stdout = consoleMode(STDOUT)
            val stderr = consoleMode(STDERR)
            if (stdout == null && stderr == null) return
            val codePage = kernel32("GetConsoleOutputCP").invokeInt(emptyArray())
            if (kernel32("SetConsoleOutputCP").invokeInt(arrayOf(UTF8)) == 0) return
            if (stdout != null) setMode(STDOUT, stdout or ENABLE_VIRTUAL_TERMINAL_PROCESSING)
            Runtime.getRuntime().addShutdownHook(Thread {
                runCatching {
                    System.out.flush()
                    kernel32("SetConsoleOutputCP").invokeInt(arrayOf(codePage))
                    if (stdout != null) setMode(STDOUT, stdout)
                }
            })
            if (stdout != null) System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8))
            if (stderr != null) System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8))
        }
    }

    private fun kernel32(name: String): Function = Function.getFunction("kernel32", name)

    private fun handle(which: Int): Pointer? = kernel32("GetStdHandle").invokePointer(arrayOf(which))

    /** The console mode of a standard handle, or null when it isn't a console. */
    private fun consoleMode(which: Int): Int? {
        val h = handle(which) ?: return null
        val mode = IntByReference()
        return if (kernel32("GetConsoleMode").invokeInt(arrayOf(h, mode)) != 0) mode.value else null
    }

    private fun setMode(which: Int, mode: Int) {
        handle(which)?.let { kernel32("SetConsoleMode").invokeInt(arrayOf(it, mode)) }
    }
}
