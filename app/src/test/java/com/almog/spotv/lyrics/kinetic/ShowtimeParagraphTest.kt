package com.almog.spotv.lyrics.kinetic

import org.junit.Assert.assertEquals
import org.junit.Test

class ShowtimeParagraphTest {
    @Test fun oldKineticAttackAndSustainKeepDistinctShapes() {
        val normal = WordPose()
        val held = WordPose()
        showtimeWordPose(Motion.Normal, 240L, 300L, normal)
        showtimeWordPose(Motion.Held, 240L, 1300L, held)
        org.junit.Assert.assertTrue(normal.dyEm < 0f && normal.scaleY > held.scaleY)
        showtimeWordPose(Motion.Held, 1000L, 1300L, held)
        org.junit.Assert.assertTrue(held.glow > 0.4f)
        showtimeWordPose(Motion.Held, 1720L, 1300L, held)
        assertEquals(1f, held.scaleY, 0f)
        assertEquals(0f, held.glow, 0f)
    }

    @Test fun wordFocusRampsInWithoutFlashingOrLeadingTheCue() {
        assertEquals(0f, showtimeWordFade(-10L, 420L), 0f)
        assertEquals(0f, showtimeWordFade(0L, 420L), 0f)
        assertEquals(1f, showtimeWordFade(125L, 420L), 0f)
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
