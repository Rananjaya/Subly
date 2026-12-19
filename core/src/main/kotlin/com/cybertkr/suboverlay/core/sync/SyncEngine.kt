package com.cybertkr.suboverlay.core.sync

import com.cybertkr.suboverlay.core.PlaybackClock
import com.cybertkr.suboverlay.core.player.PlayIndicator
import com.cybertkr.suboverlay.core.player.PlayerObservation
import kotlin.math.abs

enum class SyncState {
    /** Nothing has been observed yet, or the position cannot be read. */
    NO_SIGNAL,
    /** Controls visible, position advancing. */
    PLAYING,
    /** Netflix shows its Play button: playback is paused for certain. */
    PAUSED,
    /** Position not moving while Netflix does not report a pause. */
    BUFFERING,
    /** Controls hidden; the clock continues from the last confirmed state. */
    HIDDEN,
    /** The player left the screen or the episode ended; waiting to resync. */
    STALE,
    /** The user is driving the clock by hand. */
    MANUAL,
}

data class SyncConfig(
    /** Readings below this combined confidence never move the clock. */
    val minConfidence: Double = 0.5,
    /** Position stationary this long while not paused counts as suspected buffering. */
    val bufferingAfterMs: Long = 1_800L,
    /** Max movement between samples still treated as stationary. */
    val stationaryEpsilonMs: Long = 150L,
    /** Larger differences between observation and clock are treated as a seek. */
    val seekThresholdMs: Long = 2_000L,
    /** Drift tolerance for millisecond-precision sources. */
    val fineToleranceMs: Long = 400L,
    /** Drift tolerance for one-second-precision text sources. */
    val coarseToleranceMs: Long = 1_300L,
    /** Player must be missing this long before the clock is suspended. */
    val absentGraceMs: Long = 1_500L,
    /** Samples further apart than this are not compared for motion. */
    val motionWindowMs: Long = 3_000L,
    /** A hidden clock running this far past the duration means the episode ended. */
    val overrunMs: Long = 3_000L,
    /** Media audio silent this long while controls are hidden holds the clock (suspected stop). */
    val audioSilenceMs: Long = 1_000L,
    /** Consecutive visible-but-unreadable observations before reporting a detection failure. */
    val detectionFailureSamples: Int = 12,
)

/**
 * Turns player observations into a trustworthy playback position.
 *
 * The clock is independent and monotonic; observations correct it. Confirmed
 * pause (Netflix shows "Play") is kept apart from a merely stationary position
 * (suspected buffering). When the controls hide, the last confirmed state is
 * kept: a paused clock stays paused.
 */
class SyncEngine(
    private val config: SyncConfig = SyncConfig(),
    val log: DiagnosticsLog = DiagnosticsLog(),
) {
    val clock = PlaybackClock()

    var state: SyncState = SyncState.NO_SIGNAL
        private set
    var durationMs: Long = 0L
        private set
    var episodeChanges: Int = 0
        private set
    var lastConfidence: Double = 0.0
        private set

    /** PLAYING, PAUSED or BUFFERING: what was last seen with the controls visible. */
    private var lastConfirmed: SyncState = SyncState.PLAYING
    private var everSynced = false
    private var lastObsPos: Long? = null
    private var lastObsNow = 0L
    private var stationarySince: Long? = null
    private var lastPlayerSeen: Long? = null
    private var titleKey: String? = null
    private var unreadableSamples = 0
    private var audioSilentSince: Long? = null
    private var audioActive: Boolean? = null
    private var absentWithAudioLogged = false

    /** Subtitles should be drawn only while the position is meaningful. */
    val showsSubtitles: Boolean
        get() = state != SyncState.NO_SIGNAL && state != SyncState.STALE

    fun position(nowMs: Long): Long = clock.position(nowMs)

    /**
     * @param audioActive whether media audio is currently playing on the device
     *   (AudioManager.isMusicActive), or null when unknown. A supporting signal only:
     *   it can hold the clock while the controls are hidden but never confirms a pause.
     */
    @Synchronized
    fun onObservation(obs: PlayerObservation, nowMs: Long, audioActive: Boolean? = null) {
        this.audioActive = audioActive
        audioSilentSince = when (audioActive) {
            false -> audioSilentSince ?: nowMs
            else -> null
        }
        if (!obs.playerPresent) { onPlayerAbsent(nowMs); return }
        lastPlayerSeen = nowMs
        absentWithAudioLogged = false

        obs.speed?.let { s ->
            if (s != clock.rate) {
                clock.setRate(s, nowMs)
                log.add(nowMs, "SPEED", "rate=$s")
            }
        }

        val pos = obs.positionMs
        if (!obs.controlsVisible || pos == null || obs.confidence < config.minConfidence) {
            onUnobserved(obs, nowMs)
            return
        }
        unreadableSamples = 0
        lastConfidence = obs.confidence

        val episodeChanged = detectEpisode(obs, pos, nowMs)
        obs.durationMs?.let { durationMs = it }

        val fresh = lastObsPos != pos
        val stationaryFor = trackMotion(pos, nowMs)
        val next = when (obs.playIndicator) {
            PlayIndicator.PAUSED -> SyncState.PAUSED
            PlayIndicator.PLAYING ->
                if (stationaryFor >= config.bufferingAfterMs) SyncState.BUFFERING else SyncState.PLAYING
            PlayIndicator.UNKNOWN ->
                if (stationaryFor >= config.bufferingAfterMs) SyncState.BUFFERING else SyncState.PLAYING
        }

        val recovering = !everSynced || state == SyncState.STALE || state == SyncState.NO_SIGNAL ||
            state == SyncState.MANUAL
        when {
            recovering || episodeChanged -> hardSync(pos, nowMs, if (episodeChanged) "episode" else "recover:${state.name}")
            else -> {
                val diff = pos - clock.position(nowMs)
                val tol = if (obs.source!!.resolutionMs >= 1_000) config.coarseToleranceMs else config.fineToleranceMs
                when {
                    abs(diff) > config.seekThresholdMs -> hardSync(pos, nowMs, "seek diff=$diff")
                    // Only fresh samples are compared: a value the player has not refreshed yet lags behind.
                    (fresh || next != SyncState.PLAYING) && abs(diff) > tol -> {
                        clock.syncTo(nowMs, pos)
                        log.add(nowMs, "DRIFT", "diff=$diff src=${obs.source} conf=${fmt(obs.confidence)}")
                    }
                }
            }
        }

        if (obs.conflicting > 0) {
            log.add(nowMs, "CONFLICT", obs.candidates.joinToString { "${it.source}=${it.positionMs}" })
        }
        applyState(next, pos, nowMs)
        lastConfirmed = next
    }

    @Synchronized
    fun onPlayerAbsent(nowMs: Long) {
        val seen = lastPlayerSeen ?: return
        if (state == SyncState.STALE || state == SyncState.MANUAL || state == SyncState.NO_SIGNAL) return
        if (nowMs - seen < config.absentGraceMs) return
        if (audioActive == true && state != SyncState.PAUSED) {
            // Netflix is not the active window (notification shade, picture-in-picture) but media keeps
            // playing: keep the clock running instead of suspending it.
            if (!absentWithAudioLogged) {
                log.add(nowMs, "AWAY", "player not active, audio continues; clock kept")
                absentWithAudioLogged = true
            }
            return
        }
        clock.pause(nowMs)
        transition(SyncState.STALE, nowMs, "player gone")
    }

    /** Starts or pauses the clock by hand; automatic sync takes over again on the next reading. */
    @Synchronized
    fun manualToggle(nowMs: Long) {
        if (clock.isRunning) clock.pause(nowMs) else if (everSynced || state == SyncState.MANUAL) clock.resume(nowMs)
        else clock.start(nowMs, clock.position(nowMs))
        transition(SyncState.MANUAL, nowMs, if (clock.isRunning) "run" else "hold")
    }

    @Synchronized
    fun reset() {
        clock.pause(0); clock.syncTo(0, 0)
        state = SyncState.NO_SIGNAL; everSynced = false; lastObsPos = null; stationarySince = null
        lastPlayerSeen = null; titleKey = null; durationMs = 0; lastConfirmed = SyncState.PLAYING
    }

    private fun onUnobserved(obs: PlayerObservation, nowMs: Long) {
        lastObsPos = null; stationarySince = null
        if (obs.controlsVisible) {
            if (++unreadableSamples == config.detectionFailureSamples) {
                log.add(nowMs, "DETECTION_FAILED", "controls visible, no readable position; candidates=${obs.candidates.size}")
            }
        }
        when (state) {
            SyncState.NO_SIGNAL, SyncState.STALE, SyncState.MANUAL -> return
            else -> Unit
        }
        // A visible Play/Pause button still tells us the playback state.
        when (obs.playIndicator) {
            PlayIndicator.PAUSED -> lastConfirmed = SyncState.PAUSED
            PlayIndicator.PLAYING -> lastConfirmed = SyncState.PLAYING
            PlayIndicator.UNKNOWN -> Unit
        }
        // Netflix hides its controls only while playing, so buffering followed by hidden controls means playback resumed.
        val held = if (lastConfirmed == SyncState.BUFFERING) SyncState.PLAYING else lastConfirmed
        val silentSince = audioSilentSince
        if (held == SyncState.PLAYING && silentSince != null && nowMs - silentSince >= config.audioSilenceMs) {
            // Audio stopped while the controls are hidden: paused or buffering, we cannot tell which.
            // Freeze at the moment the audio stopped; the last confirmed state is kept.
            if (clock.isRunning) clock.pause(silentSince)
            if (state != SyncState.BUFFERING) transition(SyncState.BUFFERING, nowMs, "hidden, audio stopped")
            return
        }
        if (held == SyncState.PAUSED) clock.pause(nowMs) else clock.resume(nowMs)
        if (state != SyncState.HIDDEN) transition(SyncState.HIDDEN, nowMs, "held=${held.name}")

        if (durationMs > 0 && clock.isRunning && clock.position(nowMs) > durationMs + config.overrunMs) {
            clock.pause(nowMs)
            transition(SyncState.STALE, nowMs, "ran past duration, episode likely ended")
        }
    }

    /** Requires agreement of independent signals; a duration change alone is not enough. */
    private fun detectEpisode(obs: PlayerObservation, pos: Long, nowMs: Long): Boolean {
        val signals = ArrayList<String>()
        var score = 0
        val newTitle = obs.titleKey
        if (newTitle != null && titleKey != null && newTitle != titleKey) { score += 2; signals += "title" }
        val newDur = obs.durationMs
        if (newDur != null && durationMs > 0 && abs(newDur - durationMs) > 3_000) { score += 1; signals += "duration" }
        if (everSynced && clock.position(nowMs) > 60_000 && pos < 15_000) { score += 1; signals += "restart" }
        if (state == SyncState.STALE && durationMs > 0 && clock.position(nowMs) >= durationMs) { score += 1; signals += "ended" }
        if (newTitle != null) titleKey = newTitle
        if (score >= 2) {
            episodeChanges++
            log.add(nowMs, "EPISODE", "signals=${signals.joinToString("+")} score=$score")
            return true
        }
        if (signals.isNotEmpty()) log.add(nowMs, "EPISODE_HINT", "signals=${signals.joinToString("+")} score=$score")
        return false
    }

    /** Returns how long the position has been stationary. */
    private fun trackMotion(pos: Long, nowMs: Long): Long {
        val prev = lastObsPos
        if (prev == null || nowMs - lastObsNow > config.motionWindowMs) {
            stationarySince = null
        } else if (abs(pos - prev) <= config.stationaryEpsilonMs) {
            if (stationarySince == null) stationarySince = lastObsNow
        } else {
            stationarySince = null
        }
        lastObsPos = pos; lastObsNow = nowMs
        return stationarySince?.let { nowMs - it } ?: 0L
    }

    private fun hardSync(pos: Long, nowMs: Long, reason: String) {
        clock.syncTo(nowMs, pos)
        everSynced = true
        log.add(nowMs, "SYNC", "pos=$pos reason=$reason")
    }

    private fun applyState(next: SyncState, pos: Long, nowMs: Long) {
        if (next == SyncState.PLAYING) {
            clock.resume(nowMs)
        } else {
            // Paused or stalled: hold exactly at the observed position.
            clock.pause(nowMs)
            clock.syncTo(nowMs, pos)
        }
        if (next != state) transition(next, nowMs, "pos=$pos")
    }

    private fun transition(next: SyncState, nowMs: Long, detail: String) {
        log.add(nowMs, "STATE", "${state.name}->${next.name} $detail")
        state = next
    }

    private fun fmt(d: Double) = String.format(java.util.Locale.ROOT, "%.2f", d)
}
