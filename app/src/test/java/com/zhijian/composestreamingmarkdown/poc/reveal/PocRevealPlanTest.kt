package com.zhijian.composestreamingmarkdown.poc.reveal

import java.text.BreakIterator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocRevealPlanTest {
    @Test
    fun newParagraph_revealsTheWholeFinalParagraphForFiveHundredMilliseconds() {
        val text = "A complete paragraph 👋🏽"

        val plan = PocRevealPlanner.plan(
            previousText = null,
            currentText = text,
            locale = Locale.US
        )

        assertEquals(PocRevealMode.WHOLE_PARAGRAPH, plan.mode)
        assertEquals(text, plan.text)
        assertEquals(
            listOf(PocRevealRange(start = 0, end = text.length, delayMillis = 0f)),
            plan.ranges
        )
        assertEquals(500f, plan.ranges.single().durationMillis, 0f)
    }

    @Test
    fun append_splitsLocalizedWordsAndEveryGapIntoContiguousUtf16Ranges() {
        val previous = "Hello"
        val current = "$previous world, again!"

        val plan = PocRevealPlanner.plan(previous, current, locale = Locale.US)

        assertEquals(PocRevealMode.APPENDED_SUFFIX, plan.mode)
        assertEquals(
            listOf(" ", "world", ", ", "again", "!"),
            plan.ranges.map { current.substring(it.start, it.end) }
        )
        assertContiguousCoverage(plan, previous.length)
        assertEquals(0f, plan.ranges.first().delayMillis, 0f)
        assertTrue(plan.ranges.last().delayMillis < 100f)
        assertTrue(plan.ranges.all { it.durationMillis == 500f })
    }

    @Test
    fun append_keepsAllGroupStartsInsideTheSwiftOneHundredMillisecondWindow() {
        val previous = "Stable"
        val current = "$previous one two three four five six."

        val plan = PocRevealPlanner.plan(previous, current, locale = Locale.US)

        val delays = plan.ranges.map(PocRevealRange::delayMillis)
        assertEquals(delays.sorted(), delays)
        assertEquals(0f, delays.first(), 0f)
        assertTrue(delays.last() < PocRevealPlanner.WORD_START_WINDOW_MILLIS)
        assertTrue(plan.ranges.all { it.durationMillis == PocRevealRange.FADE_DURATION_MILLIS })
    }

    @Test
    fun append_withOnlyPunctuationStillProducesOneRevealGroup() {
        val previous = "Ready"
        val current = "$previous… 👋🏽"

        val plan = PocRevealPlanner.plan(previous, current, locale = Locale.US)

        assertEquals(PocRevealMode.APPENDED_SUFFIX, plan.mode)
        assertEquals(1, plan.ranges.size)
        assertEquals(current.substring(previous.length), plan.ranges.single().slice(current))
        assertContiguousCoverage(plan, previous.length)
    }

    @Test
    fun replacementShorteningAndSameTextDoNotUseAppendAnimation() {
        val cases = listOf(
            "Stable prefix" to "Different replacement that is longer",
            "Stable prefix and suffix" to "Stable prefix",
            "Same" to "Same"
        )

        cases.forEach { (previous, current) ->
            val plan = PocRevealPlanner.plan(previous, current, locale = Locale.US)
            assertEquals(PocRevealMode.NONE, plan.mode)
            assertTrue(plan.ranges.isEmpty())
            assertFalse(plan.isAnimated)
        }
    }

    @Test
    fun animationDisabledAlwaysReturnsFinalTextWithoutRanges() {
        val plan = PocRevealPlanner.plan(
            previousText = "Old",
            currentText = "Old and new",
            animationEnabled = false,
            locale = Locale.US
        )

        assertEquals("Old and new", plan.text)
        assertEquals(PocRevealMode.NONE, plan.mode)
        assertTrue(plan.ranges.isEmpty())
    }

    @Test
    fun appendInsideACombiningCharacterClusterDoesNotCreateAnInvalidRange() {
        val previous = "Cafe"
        val current = "Cafe\u0301"

        val plan = PocRevealPlanner.plan(previous, current, locale = Locale.US)

        assertEquals(PocRevealMode.NONE, plan.mode)
        assertTrue(plan.ranges.isEmpty())
    }

    @Test
    fun localizedUnicodeSamplesAlwaysUseValidContiguousUtf16Ranges() {
        val cases = listOf(
            UnicodeAppend("旧文本", "旧文本，新增内容。", Locale.SIMPLIFIED_CHINESE),
            UnicodeAppend("نص ثابت", "نص ثابت وإضافة جديدة.", Locale.forLanguageTag("ar")),
            UnicodeAppend("Emoji 👋🏽", "Emoji 👋🏽 plus 🚀!", Locale.US),
            UnicodeAppend("Café", "Café and e\u0301.", Locale.US)
        )

        cases.forEach { sample ->
            val plan = PocRevealPlanner.plan(
                previousText = sample.previous,
                currentText = sample.current,
                locale = sample.locale
            )

            assertEquals(PocRevealMode.APPENDED_SUFFIX, plan.mode)
            assertContiguousCoverage(plan, sample.previous.length)
            plan.ranges.forEach { range ->
                assertTrue(isValidUtf16Boundary(sample.current, range.start))
                assertTrue(isValidUtf16Boundary(sample.current, range.end))
                assertTrue(isCharacterBoundary(sample.current, range.start, sample.locale))
                assertTrue(isCharacterBoundary(sample.current, range.end, sample.locale))
            }
        }
    }

    @Test
    fun swiftParagraphEasingMatchesReferencePolynomial() {
        val expected = mapOf(
            0f to 0f,
            0.1f to 0.0523f,
            0.25f to 0.1984375f,
            0.5f to 0.5375f,
            0.75f to 0.8578125f,
            1f to 1f
        )

        expected.forEach { (input, output) ->
            assertEquals(output, SwiftParagraphEasing.transform(input), 0.000001f)
        }
        assertEquals(0f, SwiftParagraphEasing.transform(-1f), 0f)
        assertEquals(1f, SwiftParagraphEasing.transform(2f), 0f)
    }

    @Test
    fun alphaRespectsDelayFiveHundredMillisecondDurationAndCompletion() {
        val range = PocRevealRange(
            start = 1,
            end = 2,
            delayMillis = 100f
        )

        assertEquals(0f, range.alphaAt(0f), 0f)
        assertEquals(0f, range.alphaAt(100f), 0f)
        assertEquals(0.5375f, range.alphaAt(350f), 0.000001f)
        assertEquals(1f, range.alphaAt(600f), 0f)
    }

    private fun assertContiguousCoverage(plan: PocRevealPlan, expectedStart: Int) {
        assertTrue(plan.ranges.isNotEmpty())
        assertEquals(expectedStart, plan.ranges.first().start)
        assertEquals(plan.text.length, plan.ranges.last().end)
        plan.ranges.zipWithNext().forEach { (left, right) ->
            assertEquals(left.end, right.start)
        }
    }

    private fun isValidUtf16Boundary(text: String, offset: Int): Boolean {
        if (offset == 0 || offset == text.length) return true
        return !(text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate())
    }

    private fun isCharacterBoundary(text: String, offset: Int, locale: Locale): Boolean {
        return BreakIterator.getCharacterInstance(locale).run {
            setText(text)
            isBoundary(offset)
        }
    }

    private fun PocRevealRange.slice(text: String): String = text.substring(start, end)

    private data class UnicodeAppend(
        val previous: String,
        val current: String,
        val locale: Locale
    )
}
