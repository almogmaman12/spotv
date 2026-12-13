package com.almog.spotv.lyrics.kinetic

import org.junit.Assert.assertEquals
import org.junit.Test

class ShowtimeParagraphTest {
    @Test fun sceneSweepReturnsToRestAndNeverFlashesOutOfRange() {
        assertEquals(0f, showtimeSweepEnvelope(-1f), 0f)
        assertEquals(1f, showtimeSweepEnvelope(0.5f), 0.001f)
        assertEquals(0f, showtimeSweepEnvelope(1f), 0f)
        assertEquals(0f, showtimeSweepEnvelope(Float.NaN), 0f)
    }

    @Test fun preservesDisplayPunctuationWithoutInventingTimedWords() {
        val raw = "Wait,  right here!"
        val paragraph = projectionParagraph(raw, listOf("wait", "right", "here"))
        assertEquals(raw, paragraph.text)
        assertEquals(listOf("Wait", "right", "here"), paragraph.ranges.map(paragraph.text::substring))
    }

    @Test fun mismatchDoesNotAssignTimingToAnUnrelatedWord() {
        val paragraph = projectionParagraph("start again", listOf("art", "again"))
        assertEquals("art again", paragraph.text)
        assertEquals(listOf(0..2, 4..8), paragraph.ranges)
    }

    @Test fun plainTextKeepsAuthoredLines() {
        val paragraph = projectionParagraph("First\nSecond", emptyList())
        assertEquals("First\nSecond", paragraph.text)
        assertEquals(emptyList<IntRange>(), paragraph.ranges)
    }
}
