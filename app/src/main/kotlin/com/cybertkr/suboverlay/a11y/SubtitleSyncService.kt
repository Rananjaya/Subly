package com.cybertkr.suboverlay.a11y

import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.cybertkr.suboverlay.BuildConfig
import com.cybertkr.suboverlay.core.player.PlayerObservation
import com.cybertkr.suboverlay.core.player.PlayerReader
import com.cybertkr.suboverlay.sync.SyncHub

/**
 * Reads the Netflix player through accessibility (position, play state, speed,
 * episode title hash) and feeds the sync engine. It only reads; it never clicks,
 * types or changes anything in Netflix.
 */
class SubtitleSyncService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastRead = 0L
    private var netflixActive = false
    private val audio by lazy { getSystemService(AudioManager::class.java) }

    private val poll = object : Runnable {
        override fun run() {
            readOnce()
            handler.postDelayed(this, if (netflixActive) ACTIVE_POLL_MS else IDLE_POLL_MS)
        }
    }

    override fun onServiceConnected() {
        SyncHub.log.add(SystemClock.elapsedRealtime(), "SERVICE", "connected")
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName == NETFLIX) readOnce()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        SyncHub.log.add(SystemClock.elapsedRealtime(), "SERVICE", "destroyed")
        super.onDestroy()
    }

    private fun readOnce() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRead < MIN_INTERVAL_MS) return
        lastRead = now
        val audioActive = runCatching { audio.isMusicActive }.getOrNull()

        val root = rootInActiveWindow
        if (root == null || root.packageName != NETFLIX) {
            netflixActive = false
            SyncHub.engine.onObservation(PlayerObservation.ABSENT, now, audioActive)
            return
        }
        netflixActive = true
        SyncHub.netflixSeenAt = now
        val snapshot = try {
            NodeSnapshot.of(root)
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) root.recycle()
        }
        val obs = PlayerReader.read(snapshot)
        SyncHub.engine.onObservation(obs, now, audioActive)

        if (BuildConfig.SYNC_TRACE) {
            val e = SyncHub.engine
            Log.d(
                SyncHub.TAG,
                "trace now=$now present=${obs.playerPresent} controls=${obs.controlsVisible} " +
                    "pos=${obs.positionMs} dur=${obs.durationMs} src=${obs.source} " +
                    "conf=${"%.2f".format(obs.confidence)} agree=${obs.agreeing} conflict=${obs.conflicting} " +
                    "ind=${obs.playIndicator} speed=${obs.speed} audio=$audioActive " +
                    "state=${e.state} clock=${e.position(now)} running=${e.clock.isRunning}"
            )
        }
    }

    private companion object {
        const val NETFLIX = "com.netflix.mediaclient"
        const val ACTIVE_POLL_MS = 250L
        const val IDLE_POLL_MS = 1_000L
        const val MIN_INTERVAL_MS = 120L
    }
}
