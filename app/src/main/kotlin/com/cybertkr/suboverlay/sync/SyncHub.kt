package com.cybertkr.suboverlay.sync

import android.util.Log
import com.cybertkr.suboverlay.core.sync.DiagnosticsLog
import com.cybertkr.suboverlay.core.sync.SyncEngine

/**
 * Process-wide sync state shared by the accessibility service (producer) and
 * the overlay (consumer). Everything stays in memory on the device.
 */
object SyncHub {
    const val TAG = "SublySync"

    /** State changes only (not every sample), mirrored to logcat for adb diagnostics. */
    val log = DiagnosticsLog(capacity = 400) { line -> Log.i(TAG, line) }
    val engine = SyncEngine(log = log)

    /** elapsedRealtime of the last time Netflix was the active window. */
    @Volatile var netflixSeenAt: Long = 0L
}
