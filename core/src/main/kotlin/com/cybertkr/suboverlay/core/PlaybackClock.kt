package com.cybertkr.suboverlay.core

/**
 * Independent playback clock driven by a monotonic time source
 * (callers pass SystemClock.elapsedRealtime()). Position advances at [rate]
 * while running and is frozen while paused.
 */
class PlaybackClock {
    private var basePos = 0L
    private var anchorNow = 0L
    private var running = false

    var rate: Double = 1.0
        private set

    val isRunning: Boolean get() = running

    fun start(nowMs: Long, atPositionMs: Long) {
        basePos = atPositionMs; anchorNow = nowMs; running = true
    }

    fun pause(nowMs: Long) {
        basePos = position(nowMs); anchorNow = nowMs; running = false
    }

    fun resume(nowMs: Long) {
        if (running) return
        anchorNow = nowMs; running = true
    }

    fun nudge(deltaMs: Long, nowMs: Long) {
        basePos = position(nowMs) + deltaMs; anchorNow = nowMs
    }

    fun position(nowMs: Long): Long =
        if (running) basePos + ((nowMs - anchorNow) * rate).toLong() else basePos

    fun syncTo(nowMs: Long, positionMs: Long) {
        basePos = positionMs
        anchorNow = nowMs
    }

    /** Changes the playback speed without moving the current position. */
    fun setRate(newRate: Double, nowMs: Long) {
        if (newRate <= 0.0 || newRate == rate) return
        basePos = position(nowMs); anchorNow = nowMs; rate = newRate
    }
}
