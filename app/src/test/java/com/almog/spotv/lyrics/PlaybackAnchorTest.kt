package com.almog.spotv.lyrics

import com.almog.spotv.lyrics.viewmodel.PlaybackAnchor
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackAnchorTest {
    @Test fun pausedPositionDoesNotAdvanceWhenLyricsArriveLate() {
        val anchor = PlaybackAnchor(positionMs = 2200L, anchorRealtimeMs = 1000L, isPlaying = false)
        assertEquals(2200L, anchor.positionAt(9000L))
    }

    @Test fun playingPositionUsesElapsedTimeAndRate() {
        val anchor = PlaybackAnchor(positionMs = 2200L, anchorRealtimeMs = 1000L, isPlaying = true, speed = 1.5f)
        assertEquals(3400L, anchor.positionAt(1800L))
        assertEquals(2200L, anchor.positionAt(900L))
    }
}
