package com.almog.spotv.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerifiedRadioClockTest {
    private val song = RadioTrackIdentity("Artist", "Song")
    private val first = RadioAcousticCue("released-version", song, 3, 10_000, 44_000, 11_000, .94f, .13f)
    private val second = first.copy(playbackStartMs = 22_000, referenceStartMs = 56_100)

    @Test fun acceptedClockFollowsPresentationRatherThanElapsedWallTime() {
        val clock = checkNotNull(VerifiedRadioClock.confirm(first, second))
        assertEquals(58_100L, clock.positionAt(3, 24_000))
        assertEquals(58_100L, clock.positionAt(3, 24_000))
        assertNull(clock.positionAt(3, 19_000))
        assertNull(clock.positionAt(4, 24_000))
        assertNull(clock.positionAt(3, 45_001))
    }

    @Test fun overlapsVersionChangesAndBroadcastEditsFailClosed() {
        assertNull(VerifiedRadioClock.confirm(first, second.copy(playbackStartMs = 20_000)))
        assertNull(VerifiedRadioClock.confirm(first, second.copy(referenceStartMs = 58_100)))
        assertNull(VerifiedRadioClock.confirm(first, second.copy(recordingId = "live-version")))
        assertNull(VerifiedRadioClock.confirm(first, second.copy(playbackEpoch = 4)))
        assertNull(VerifiedRadioClock.confirm(first, second.copy(runnerUpGap = .01f)))
        assertNull(VerifiedRadioClock.confirm(first, second.copy(agreement = Float.NaN)))
    }
}
