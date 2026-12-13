package com.almog.spotv.lyrics.kinetic

import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectionWordTimingTest {
    @Test fun untimedTextDoesNotEnterTheTimedRenderer() {
        val plain = com.almog.spotv.lyrics.model.LyricLine(0, 0, emptyList(), "Fixture")
        val track = com.almog.spotv.lyrics.model.LyricTrack(false, listOf(plain))
        assertEquals(false, track.hasShowtimeTiming())
        assertEquals(true, track.copy(lines = listOf(plain.copy(endTimeMs = 1200))).hasShowtimeTiming())
    }

    @Test fun sweepRespectsSourceBoundaries() {
        assertEquals(ProjectionWordPhase.WAITING, projectionWordPhase(999L, 1000L, 1800L))
        assertEquals(ProjectionWordPhase.PERFORMING, projectionWordPhase(1000L, 1000L, 1800L))
        assertEquals(0f, projectionWordProgress(999L, 1000L, 1800L), 0f)
        assertEquals(0.5f, projectionWordProgress(1400L, 1000L, 1800L), 0f)
        assertEquals(1f, projectionWordProgress(1800L, 1000L, 1800L), 0f)
        assertEquals(ProjectionWordPhase.SETTLED, projectionWordPhase(2220L, 1000L, 1800L))
    }

    @Test fun zeroLengthWordDoesNotInventDuration() {
        assertEquals(0f, projectionWordProgress(499L, 500L, 500L), 0f)
        assertEquals(1f, projectionWordProgress(500L, 500L, 500L), 0f)
    }
}
