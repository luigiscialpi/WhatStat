package it.luigiscialpi.chatstat.perf

import android.os.SystemClock
import java.util.concurrent.TimeUnit

object PerfTrace {
    fun <T> measure(
        method: String,
        dataset: String,
        block: () -> T,
    ): T {
        val startNanos = SystemClock.elapsedRealtimeNanos()
        try {
            return block()
        } finally {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - startNanos)
            println("ChatStatPerf: $method $dataset $elapsedMs")
        }
    }
}
