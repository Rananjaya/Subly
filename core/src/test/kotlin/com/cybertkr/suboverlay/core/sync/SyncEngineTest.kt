package com.cybertkr.suboverlay.core.sync

import com.cybertkr.suboverlay.core.player.PlayIndicator
import com.cybertkr.suboverlay.core.player.PlayerObservation
import com.cybertkr.suboverlay.core.player.PositionCandidate
import com.cybertkr.suboverlay.core.player.PositionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEngineTest {
    private val engine = SyncEngine()
    private var now = 100_000L
    private val duration = 1_476_000L

    private fun visible(
        pos: Long,
        indicator: PlayIndicator = PlayIndicator.PLAYING,
        title: String? = "t1",
        dur: Long = duration,
        speed: Double? = 1.0,
        source: PositionSource = PositionSource.ID_RANGE,
        confidence: Double = 0.95,
    ) = PlayerObservation(
        playerPresent = true, controlsVisible = true, positionMs = pos, durationMs = dur,
        confidence = confidence, source = source, agreeing = 1, conflicting = 0,
        candidates = listOf(PositionCandidate(source, pos, dur)), playIndicator = indicator,
        speed = speed, titleKey = title,
    )

    private val hidden = PlayerObservation.ABSENT.copy(playerPresent = true)

    /** Feeds a playing stream that advances with wall time, sampled every 250 ms. */
    private fun play(fromPos: Long, forMs: Long, indicator: PlayIndicator = PlayIndicator.PLAYING): Long {
        var p = fromPos
        var t = 0L
        while (t <= forMs) {
            engine.onObservation(visible(p, indicator), now)
            now += 250; p += 250; t += 250
        }
        return p
    }

    private fun advance(ms: Long, obs: PlayerObservation) {
        var t = 0L
        while (t < ms) { engine.onObservation(obs, now); now += 250; t += 250 }
    }

    @Test fun firstReadingSyncsAndPlays() {
        engine.onObservation(visible(60_000), now)
        assertEquals(SyncState.PLAYING, engine.state)
        assertEquals(60_000L, engine.position(now))
        assertEquals(61_000L, engine.position(now + 1_000))
    }

    @Test fun confirmedPauseFreezesClock() {
        val p = play(60_000, 2_000)
        engine.onObservation(visible(p, PlayIndicator.PAUSED), now)
        assertEquals(SyncState.PAUSED, engine.state)
        now += 10_000
        assertEquals(p, engine.position(now))
    }

    @Test fun stationaryWithoutPauseIsSuspectedBufferingNotPause() {
        val p = play(60_000, 2_000)
        advance(3_000, visible(p, PlayIndicator.PLAYING))
        assertEquals(SyncState.BUFFERING, engine.state)
        assertFalse(engine.clock.isRunning)
        assertEquals(p, engine.position(now))
        // Short stalls (below the threshold) are not buffering.
        val e2 = SyncEngine()
        e2.onObservation(visible(10_000), 0)
        e2.onObservation(visible(10_000), 250)
        e2.onObservation(visible(10_000), 1_000)
        assertEquals(SyncState.PLAYING, e2.state)
    }

    @Test fun bufferingWithUnknownIndicatorIsStillOnlySuspected() {
        val p = play(60_000, 1_000, PlayIndicator.UNKNOWN)
        advance(3_000, visible(p, PlayIndicator.UNKNOWN))
        assertEquals(SyncState.BUFFERING, engine.state)
    }

    @Test fun resumeAfterPauseRestartsClockAtObservedPosition() {
        val p = play(60_000, 1_000)
        advance(5_000, visible(p, PlayIndicator.PAUSED))
        play(p, 1_000)
        assertEquals(SyncState.PLAYING, engine.state)
        assertTrue(engine.clock.isRunning)
        val expected = p + 1_250
        assertTrue(kotlin.math.abs(engine.position(now) - expected) <= 300)
    }

    @Test fun seekIsDetectedAndResynced() {
        play(60_000, 1_000)
        engine.onObservation(visible(600_000), now)
        assertEquals(600_000L, engine.position(now))
        assertTrue(engine.log.entries().any { it.event == "SYNC" && it.detail.contains("seek") })
    }

    @Test fun smallDriftIsCorrectedOnlyBeyondTolerance() {
        val p = play(60_000, 1_000)
        engine.onObservation(visible(p + 200), now) // within tolerance
        assertEquals(p, engine.position(now))
        engine.onObservation(visible(p + 900), now) // beyond fine tolerance
        assertEquals(p + 900, engine.position(now))
    }

    @Test fun coarseSourcesGetWiderTolerance() {
        engine.onObservation(visible(60_000, source = PositionSource.SPOKEN_STATE, confidence = 0.6), now)
        now += 1_000
        engine.onObservation(visible(62_000, source = PositionSource.SPOKEN_STATE, confidence = 0.6), now)
        assertEquals(61_000L, engine.position(now)) // 1 s off: within coarse tolerance
    }

    @Test fun lowConfidenceReadingsNeverMoveTheClock() {
        play(60_000, 1_000)
        val before = engine.position(now)
        engine.onObservation(visible(900_000, confidence = 0.3), now)
        assertEquals(before, engine.position(now))
    }

    @Test fun hiddenControlsKeepPlayingClockRunning() {
        val p = play(60_000, 1_000)
        advance(10_000, hidden)
        assertEquals(SyncState.HIDDEN, engine.state)
        assertTrue(engine.clock.isRunning)
        assertTrue(kotlin.math.abs(engine.position(now) - (p + 10_000)) <= 300)
    }

    @Test fun hiddenControlsAfterConfirmedPauseDoNotResumeClock() {
        val p = play(60_000, 1_000)
        engine.onObservation(visible(p, PlayIndicator.PAUSED), now)
        advance(10_000, hidden)
        assertEquals(SyncState.HIDDEN, engine.state)
        assertFalse(engine.clock.isRunning)
        assertEquals(p, engine.position(now))
    }

    @Test fun hiddenAfterSuspectedBufferingResumesBecauseNetflixHidesOnlyWhilePlaying() {
        val p = play(60_000, 1_000)
        advance(3_000, visible(p))
        assertEquals(SyncState.BUFFERING, engine.state)
        advance(1_000, hidden)
        assertTrue(engine.clock.isRunning)
    }

    @Test fun leavingNetflixSuspendsAndReturningResyncs() {
        play(60_000, 1_000)
        advance(1_000, PlayerObservation.ABSENT)
        assertTrue(engine.state != SyncState.STALE) // still within grace
        advance(2_000, PlayerObservation.ABSENT)
        assertEquals(SyncState.STALE, engine.state)
        assertFalse(engine.showsSubtitles)
        val frozen = engine.position(now)
        now += 60_000
        assertEquals(frozen, engine.position(now))
        engine.onObservation(visible(65_000, PlayIndicator.PAUSED), now)
        assertEquals(SyncState.PAUSED, engine.state)
        assertEquals(65_000L, engine.position(now))
        assertTrue(engine.showsSubtitles)
    }

    @Test fun briefAbsenceWithinGraceDoesNotSuspend() {
        play(60_000, 1_000)
        engine.onObservation(PlayerObservation.ABSENT, now)
        now += 500
        engine.onObservation(PlayerObservation.ABSENT, now)
        assertTrue(engine.state != SyncState.STALE)
    }

    @Test fun titleChangeIsAnEpisodeTransition() {
        play(1_400_000, 1_000)
        engine.onObservation(visible(5_000, title = "t2", dur = 1_500_000), now)
        assertEquals(1, engine.episodeChanges)
        assertEquals(5_000L, engine.position(now))
    }

    @Test fun durationChangeAloneIsNotAnEpisodeTransition() {
        play(600_000, 1_000)
        engine.onObservation(visible(600_000 + 1_250, dur = 1_480_000), now)
        assertEquals(0, engine.episodeChanges)
        assertTrue(engine.log.entries().any { it.event == "EPISODE_HINT" })
    }

    @Test fun seekToStartAloneIsNotAnEpisodeTransition() {
        play(600_000, 1_000)
        engine.onObservation(visible(2_000), now)
        assertEquals(0, engine.episodeChanges)
        assertEquals(2_000L, engine.position(now))
    }

    @Test fun durationChangePlusRestartWithoutTitleIsAnEpisodeTransition() {
        play(1_400_000, 1_000)
        engine.onObservation(visible(3_000, title = null, dur = 1_320_000), now)
        assertEquals(1, engine.episodeChanges)
    }

    @Test fun hiddenClockRunningPastDurationMarksEpisodeEnded() {
        play(duration - 5_000, 1_000)
        advance(12_000, hidden)
        assertEquals(SyncState.STALE, engine.state)
        assertFalse(engine.clock.isRunning)
        // Next episode appears with controls: ended + duration change => transition even without a title.
        engine.onObservation(visible(1_000, title = null, dur = 1_320_000), now)
        assertEquals(1, engine.episodeChanges)
        assertEquals(SyncState.PLAYING, engine.state)
    }

    @Test fun playbackSpeedScalesTheClock() {
        engine.onObservation(visible(60_000, speed = 1.5), now)
        assertEquals(61_500L, engine.position(now + 1_000))
        engine.onObservation(visible(61_500, speed = 1.0), now + 1_000)
        assertEquals(62_500L, engine.position(now + 2_000))
    }

    @Test fun manualToggleWorksWithoutAnyDetectionAndAutoRecovers() {
        engine.manualToggle(now)
        assertEquals(SyncState.MANUAL, engine.state)
        assertTrue(engine.clock.isRunning)
        assertTrue(engine.showsSubtitles)
        now += 5_000
        assertEquals(5_000L, engine.position(now))
        engine.manualToggle(now)
        assertFalse(engine.clock.isRunning)
        // Detection becomes available: automatic sync takes over.
        engine.onObservation(visible(300_000), now)
        assertEquals(SyncState.PLAYING, engine.state)
        assertEquals(300_000L, engine.position(now))
        assertTrue(engine.log.entries().any { it.detail.contains("recover:MANUAL") })
    }

    @Test fun unreadableVisibleControlsAreReported() {
        play(60_000, 1_000)
        val unreadable = PlayerObservation.ABSENT.copy(playerPresent = true, controlsVisible = true)
        advance(5_000, unreadable)
        assertTrue(engine.log.entries().any { it.event == "DETECTION_FAILED" })
    }

    @Test fun pauseIndicatorWithUnreadablePositionStillStopsClock() {
        play(60_000, 1_000)
        val pausedNoPos = PlayerObservation.ABSENT.copy(
            playerPresent = true, controlsVisible = true, playIndicator = PlayIndicator.PAUSED
        )
        engine.onObservation(pausedNoPos, now)
        assertFalse(engine.clock.isRunning)
    }

    @Test fun nothingObservedMeansNoSubtitles() {
        assertEquals(SyncState.NO_SIGNAL, engine.state)
        assertFalse(engine.showsSubtitles)
        advance(5_000, PlayerObservation.ABSENT)
        assertEquals(SyncState.NO_SIGNAL, engine.state)
    }

    @Test fun diagnosticsNeverContainTitles() {
        play(60_000, 1_000)
        engine.onObservation(visible(5_000, title = "secret-title-hash"), now)
        assertTrue(engine.log.dump().isNotEmpty())
        assertFalse(engine.log.dump().contains("secret"))
    }

    @Test fun audioStoppingWhileHiddenHoldsClockAsSuspectedNotConfirmed() {
        val p = play(60_000, 1_000)
        repeat(8) { engine.onObservation(hidden, now, audioActive = true); now += 250 }
        val stoppedAt = engine.position(now)
        repeat(8) { engine.onObservation(hidden, now, audioActive = false); now += 250 }
        assertEquals(SyncState.BUFFERING, engine.state)
        assertFalse(engine.clock.isRunning)
        assertTrue(kotlin.math.abs(engine.position(now) - stoppedAt) <= 250)
        assertTrue(engine.position(now) > p)
        // Audio returns: playback continues from where it stopped.
        val held = engine.position(now)
        repeat(4) { engine.onObservation(hidden, now, audioActive = true); now += 250 }
        assertEquals(SyncState.HIDDEN, engine.state)
        assertTrue(engine.clock.isRunning)
        assertTrue(engine.position(now) - held in 500..1_250)
    }

    @Test fun audioNeverResumesAConfirmedPause() {
        val p = play(60_000, 1_000)
        engine.onObservation(visible(p, PlayIndicator.PAUSED), now)
        repeat(20) { engine.onObservation(hidden, now, audioActive = true); now += 250 }
        assertFalse(engine.clock.isRunning)
        assertEquals(p, engine.position(now))
    }

    @Test fun briefAudioGapWhileHiddenIsIgnored() {
        play(60_000, 1_000)
        engine.onObservation(hidden, now, audioActive = false); now += 250
        engine.onObservation(hidden, now, audioActive = false); now += 250
        engine.onObservation(hidden, now, audioActive = true)
        assertEquals(SyncState.HIDDEN, engine.state)
        assertTrue(engine.clock.isRunning)
    }

    @Test fun awayWithAudioPlayingKeepsClockButAwayWithSilenceGoesStale() {
        play(60_000, 1_000)
        repeat(12) { engine.onObservation(PlayerObservation.ABSENT, now, audioActive = true); now += 250 }
        assertTrue(engine.state != SyncState.STALE)
        assertTrue(engine.clock.isRunning)
        repeat(12) { engine.onObservation(PlayerObservation.ABSENT, now, audioActive = false); now += 250 }
        assertEquals(SyncState.STALE, engine.state)
        assertFalse(engine.clock.isRunning)
    }
}
