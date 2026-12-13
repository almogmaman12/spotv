package com.almog.spotv.lyrics.kinetic

import com.almog.spotv.lyrics.model.LyricLine
import com.almog.spotv.lyrics.model.WordSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticSourceTimingTest {
    @Test fun showtimeCountdownUsesNextRealLineAndNeverGoesNegative() {
        assertEquals(3L, cueSecondsRemaining(5001L, 2400L))
        assertEquals(0L, cueSecondsRemaining(5001L, 6000L))
        assertEquals(null, cueSecondsRemaining(null, 2400L))
    }

    @Test fun lineAndSynthesizedTimingsDoNotProduceKaraokeWords() {
        val plain = LyricLine(1500, 3500, emptyList(), "Two words")
        val generated = plain.copy(
            words = listOf(WordSync("Two", 1500, 2000), WordSync("words", 2000, 3500)),
            isSynthesized = true,
        )
        assertTrue(wordsOf(plain, 500f).isEmpty())
        assertTrue(wordsOf(generated, 500f).isEmpty())
    }

    @Test fun genuineWordKeepsItsSourceTimestamps() {
        val line = LyricLine(1500, 3500, listOf(WordSync("Hold", 1830, 3080)), "Hold")
        val word = wordsOf(line, 500f).single()
        assertEquals(1830L, word.startMs)
        assertEquals(3080L, word.endMs)
    }
}
