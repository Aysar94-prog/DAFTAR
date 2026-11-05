package app.daftar.performance

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Constant-name trace only: no PIN, account data, amounts or identifiers enter system traces. */
object PerformanceTrace {
    private val unlocking = AtomicBoolean(false)
    private val nextStage = AtomicInteger(10)
    inline fun <T> section(name: String, block: () -> T): T {
        if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return block()
        Trace.beginSection(name)
        return try { block() } finally { Trace.endSection() }
    }
    suspend fun <T> stage(name: String, block: suspend () -> T): T {
        if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return block()
        val cookie = nextStage.getAndIncrement()
        Trace.beginAsyncSection(name, cookie)
        return try { block() } finally { Trace.endAsyncSection(name, cookie) }
    }
    fun beginUnlock() {
        if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return
        finishUnlock()
        if (unlocking.compareAndSet(false, true)) Trace.beginAsyncSection("daftar_unlock_to_home", 1)
    }
    fun finishUnlock() {
        if (Build.VERSION.SDK_INT >= 29 && unlocking.compareAndSet(true, false))
            Trace.endAsyncSection("daftar_unlock_to_home", 1)
    }
}
