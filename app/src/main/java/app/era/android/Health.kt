package app.era.android

import android.os.Process

/** ERA measures itself (R9.11): processor seconds and wake-ups for each background run. Task 8 adds the rest. */
object Health {
    private fun cpu() = Process.getElapsedCpuTime()

    fun <T> metered(app: EraApp, block: () -> T): T {
        val start = cpu()
        try { return block() } finally { record(app, cpu() - start) }
    }

    suspend fun <T> meteredSuspend(app: EraApp, block: suspend () -> T): T {
        val start = cpu()
        try { return block() } finally { record(app, cpu() - start) }
    }

    private fun record(app: EraApp, cpuMs: Long) = runCatching {
        app.db.count("cpu.seconds", cpuMs / 1000.0); app.db.count("wake.count")
    }
}
