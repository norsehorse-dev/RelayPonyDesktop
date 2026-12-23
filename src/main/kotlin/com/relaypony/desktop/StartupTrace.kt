package com.relaypony.desktop

/**
 * RELAYPONY_DEBUG=1: how long after the process started each launch step finished, on stderr (issue
 * #7). The clock starts with the process, so the first line is what the Java runtime itself costs.
 */
internal object StartupTrace {
    private val on = System.getenv("RELAYPONY_DEBUG") == "1"
    private val startedAt: Long? =
        if (on) ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(null) else null

    fun mark(step: String) {
        val t0 = startedAt ?: return
        System.err.println("[relaypony startup] %5d ms  %s".format(System.currentTimeMillis() - t0, step))
    }
}
