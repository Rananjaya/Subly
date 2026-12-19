package com.cybertkr.suboverlay.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests against real Netflix 9.96 player layouts captured from a Pixel 7 Pro. */
class PlayerReaderTest {
    private val visible = UiDumpFixtures.load("netflix-9.96/controls_visible_paused.xml")
    private val hidden = UiDumpFixtures.load("netflix-9.96/controls_hidden.xml")

    private fun UiNode.mapTree(f: (UiNode) -> UiNode?): UiNode? =
        f(this)?.let { n -> n.copy(children = n.children.mapNotNull { it.mapTree(f) }) }

    private fun UiNode.find(id: String) = walk().first { it.shortId == id }

    @Test fun visibleControlsYieldAgreeingPositionFromAllSources() {
        val o = PlayerReader.read(visible)
        assertTrue(o.playerPresent)
        assertTrue(o.controlsVisible)
        assertEquals(968_503L, o.positionMs)
        assertEquals(1_476_000L, o.durationMs)
        assertEquals(PositionSource.ID_RANGE, o.source)
        assertEquals(setOf(PositionSource.ID_RANGE, PositionSource.SPOKEN_STATE, PositionSource.REMAINING_TEXT),
            o.candidates.map { it.source }.toSet())
        assertEquals(3, o.agreeing)
        assertEquals(0, o.conflicting)
        assertTrue(o.confidence >= 0.99)
    }

    @Test fun brightnessSliderIsNeverMistakenForTheSeekBar() {
        val o = PlayerReader.read(visible)
        assertTrue(o.candidates.none { it.source == PositionSource.GENERIC_RANGE })
        // Even with a range attached the vertical brightness slider is rejected.
        val withRange = visible.mapTree {
            if (it.shortId == "brightnessSlider") it.copy(range = RangeValue(0f, 200_000f, 100_000f)) else it
        }!!
        assertTrue(PlayerReader.read(withRange).candidates.none { it.source == PositionSource.GENERIC_RANGE })
    }

    @Test fun pausedStateReadFromPlayButton() {
        assertEquals(PlayIndicator.PAUSED, PlayerReader.read(visible).playIndicator)
    }

    @Test fun playingStateReadFromPauseButton() {
        val playing = visible.mapTree {
            if (it.shortId == "playButtonTestTag") it.copy(id = "com.netflix.mediaclient:id/pauseButtonTestTag", contentDesc = "Pause") else it
        }!!
        assertEquals(PlayIndicator.PLAYING, PlayerReader.read(playing).playIndicator)
    }

    @Test fun speedAndTitleKeyAreRead() {
        val o = PlayerReader.read(visible)
        assertEquals(1.0, o.speed!!, 0.0)
        assertNotNull(o.titleKey)
        assertFalse("title must not be stored in clear", o.titleKey!!.contains("Sample"))
        val faster = visible.mapTree { if (it.text == "Speed (1x)") it.copy(text = "Speed (1.5x)") else it }!!
        assertEquals(1.5, PlayerReader.read(faster).speed!!, 0.0)
    }

    @Test fun hiddenControlsStillDetectThePlayer() {
        val o = PlayerReader.read(hidden)
        assertTrue(o.playerPresent)
        assertFalse(o.controlsVisible)
        assertNull(o.positionMs)
        assertEquals(PlayIndicator.UNKNOWN, o.playIndicator)
    }

    @Test fun renamedSeekBarFallsBackToGenericStrategy() {
        val renamed = visible.mapTree {
            if (it.shortId == "playerSeekbar") it.copy(id = "com.netflix.mediaclient:id/timelineScrubber") else it
        }!!
        val o = PlayerReader.read(renamed)
        assertEquals(PositionSource.GENERIC_RANGE, o.source)
        assertEquals(968_503L, o.positionMs)
        assertEquals(3, o.agreeing)
    }

    @Test fun withoutRangeInfoSpokenTextIsUsed() {
        val noRange = visible.mapTree { if (it.shortId == "playerSeekbar") it.copy(range = null) else it }!!
        val o = PlayerReader.read(noRange)
        assertEquals(PositionSource.SPOKEN_STATE, o.source)
        assertEquals(968_000L, o.positionMs)
        assertEquals(2, o.agreeing) // spoken + remaining (which takes its duration from spoken)
    }

    @Test fun noReadablePositionLeavesControlsVisibleButNoPosition() {
        val bare = visible.mapTree {
            when {
                it.shortId == "playerSeekbar" -> it.copy(range = null, stateDesc = null)
                it.shortId == "durationTextButtonTestTag" -> it.copy(contentDesc = null, text = "08:27")
                else -> it
            }
        }!!
        val o = PlayerReader.read(bare)
        assertTrue(o.controlsVisible)
        assertNull(o.positionMs)
        assertEquals(0.0, o.confidence, 0.0)
    }

    @Test fun disagreeingLowConfidenceSourceIsOutvoted() {
        val wrong = visible.mapTree {
            if (it.shortId == "durationTextButtonTestTag") it.copy(contentDesc = "Time remaining 2 minutes 0 seconds") else it
        }!!
        val o = PlayerReader.read(wrong)
        assertEquals(PositionSource.ID_RANGE, o.source)
        assertEquals(968_503L, o.positionMs)
        assertEquals(2, o.agreeing)
        assertEquals(1, o.conflicting)
    }

    @Test fun implausibleRangesAreRejected() {
        val tiny = visible.mapTree {
            when (it.shortId) {
                "playerSeekbar" -> it.copy(range = RangeValue(0f, 1f, 0.5f), stateDesc = null)
                else -> it
            }
        }!!
        assertTrue(PlayerReader.read(tiny).candidates.none { it.source == PositionSource.ID_RANGE })
    }

    @Test fun nonPlayerScreenIsNotPresent() {
        val browse = UiNode(id = "com.netflix.mediaclient:id/lolomo", bounds = Bounds(0, 0, 100, 100))
        assertFalse(PlayerReader.read(browse).playerPresent)
        assertFalse(PlayerReader.read(null).playerPresent)
    }

    @Test fun spokenTimePhrases() {
        assertEquals(968_000L to 1_476_000L, SpokenTime.positionOf("16 minutes 8 seconds of 24 minutes 36 seconds"))
        assertEquals(3_725_000L to 6_300_000L, SpokenTime.positionOf("1 hour 2 minutes 5 seconds of 1 hour 45 minutes"))
        assertEquals(45_000L to 60_000L, SpokenTime.positionOf("45 seconds of 1 minute"))
        assertEquals(968_000L to 1_476_000L, SpokenTime.positionOf("16:08 of 24:36"))
        assertEquals(507_000L, SpokenTime.durationMs("Time remaining 8 minutes 27 seconds"))
        assertEquals(3_723_000L, SpokenTime.durationMs("1:02:03"))
        assertNull(SpokenTime.positionOf("Season 1, episode 1, Masters of the Universe"))
        assertNull(SpokenTime.positionOf("30 minutes of 10 minutes"))
    }
}
