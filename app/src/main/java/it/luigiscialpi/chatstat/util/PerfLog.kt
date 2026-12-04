package it.luigiscialpi.chatstat.util

import android.os.SystemClock
import android.util.Log
import it.luigiscialpi.chatstat.BuildConfig

/**
 * Log di misura dei tempi. Scrive su logcat (tag [TAG]) solo nei build Debug.
 * Formato di ogni riga: "<area>.<nome> chiave=valore ...". Nessun dato utente nei messaggi.
 */
internal object PerfLog {
    const val TAG = "ChatStatPerf"

    fun now(): Long = SystemClock.elapsedRealtime()

    fun since(startMs: Long): Long = SystemClock.elapsedRealtime() - startMs

    fun log(message: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, message)
    }
}
