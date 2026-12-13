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

    @Test fun joiningProviderSyllablesPreservesExactWindowsAndOffsets() {
        val line = com.almog.spotv.lyrics.model.LyricLine(300, 1700, listOf(
            com.almog.spotv.lyrics.model.WordSync("to", 300, 420, trailingSpace = false),
            com.almog.spotv.lyrics.model.WordSync("geth", 680, 1375, trailingSpace = false),
            com.almog.spotv.lyrics.model.WordSync("er", 1410, 1700),
        ))
        val word = wordsOf(line, 500f).single()
        assertEquals("together", word.text)
        assertEquals(listOf(KPart(5..6, 300, 420), KPart(7..10, 680, 1375),
            KPart(11..12, 1410, 1700)), projectionParts(word, 5..12))
        assertEquals(emptyList<KWord>(), wordsOf(line.copy(isSynthesized = true), 500f))
    }

    @Test fun visualLetterAttacksStayInsideTheSourceWindow() {
        assertEquals(listOf(0L, 100L, 200L, 300L), (0..3).map { letterAttackOffset(600, it, 4) })
        assertEquals(560L, letterAttackOffset(5000, 4, 5))
        assertEquals(0L, letterAttackOffset(600, 0, 1))
        assertEquals(0L, letterAttackOffset(0, 2, 3))
    }

    @Test fun heldBloomBuildsGraduallyAndReturnsToRest() {
        assertEquals(0f, showtimeHeldBloom(-40, 1000), 0f)
        assertEquals(0f, showtimeHeldBloom(100, 140), 0f)
        val start = showtimeHeldBloom(100, 1000)
        val peak = showtimeHeldBloom(560, 1000)
        val release = showtimeHeldBloom(1100, 1000)
        org.junit.Assert.assertTrue(start in 0f..0.20f && peak > 0.95f)
        org.junit.Assert.assertTrue(release in 0.01f..0.55f)
        assertEquals(0f, showtimeHeldBloom(1420, 1000), 0f)
    }

    @Test fun plainTextKeepsAuthoredLines() {
        val paragraph = projectionParagraph("First\nSecond", emptyList())
        assertEquals("First\nSecond", paragraph.text)
        assertEquals(emptyList<IntRange>(), paragraph.ranges)
    }
}
