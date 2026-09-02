package com.zhijian.composestreamingmarkdown.poc.reveal

import java.text.BreakIterator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocStreamingRevealTimelineTest {
    @Test
    fun chunkerReassemblesTheExactSourceWithoutSplittingCharacterClusters() {
        val source = "Hello 👋🏽, Cafe\u0301.\n中文段落与 emoji 🚀 都必须完整。"

        val chunks = PocLongTextChunker.chunk(
            text = source,
            locale = Locale.SIMPLIFIED_CHINESE,
            targetUtf16Length = 4
        )

        assertTrue(chunks.isNotEmpty())
        assertTrue(chunks.none(String::isEmpty))
        assertEquals(source, chunks.joinToString(separator = ""))
        assertTrue(chunks.first { it.contains("👋") }.contains("👋🏽"))
        assertTrue(chunks.first { it.contains('\u0301') }.contains("e\u0301"))

        val characterIterator = BreakIterator.getCharacterInstance(Locale.SIMPLIFIED_CHINESE).apply {
            setText(source)
        }
        var offset = 0
        chunks.forEach { chunk ->
            assertTrue(characterIterator.isBoundary(offset))
            offset += chunk.length
            assertTrue(characterIterator.isBoundary(offset))
        }
        assertEquals(source.length, offset)
    }

    @Test
    fun rapidAppendKeepsExistingRangeStartTimesAndAlphaContinuous() {
        val first = PocStreamingRevealTimeline().append(
            suffix = "Stable",
            nowMillis = 0f,
            locale = Locale.US
        )
        val originalRanges = first.activeRanges
        val alphaBeforeAppend = originalRanges.single().alphaAt(50f)

        val second = first.append(
            suffix = " suffix",
            nowMillis = 50f,
            locale = Locale.US
        )

        assertEquals(originalRanges, second.activeRanges.take(originalRanges.size))
        assertEquals(alphaBeforeAppend, second.activeRanges.first().alphaAt(50f), 0f)
        assertTrue(second.activeRanges.drop(originalRanges.size).all { it.delayMillis >= 50f })
        assertEquals("Stable suffix", second.text)
        assertEquals(PocRevealMode.STREAMING_APPEND, second.asRevealPlan().mode)
    }

    @Test
    fun settleRemovesOnlyRangesWhoseFiveHundredMillisecondFadeHasCompleted() {
        val first = PocStreamingRevealTimeline().append("First", nowMillis = 0f, locale = Locale.US)
        val second = first.append(" second", nowMillis = 100f, locale = Locale.US)

        val atFiveHundred = second.settle(500f)

        assertTrue(atFiveHundred.activeRanges.isNotEmpty())
        assertTrue(atFiveHundred.activeRanges.all { it.end > "First".length })
        val completed = atFiveHundred.settle(700f)
        assertFalse(completed.hasActiveRanges)
        assertEquals(PocRevealMode.NONE, completed.asRevealPlan().mode)
        assertEquals(second.text, completed.text)
    }

    @Test
    fun disablingAnimationMakesExistingAndFutureTextImmediatelyVisible() {
        val active = PocStreamingRevealTimeline().append(
            suffix = "Animated",
            nowMillis = 0f,
            locale = Locale.US
        )

        val revealed = active.revealImmediately()
        val appendedWithoutAnimation = revealed.append(
            suffix = " final",
            nowMillis = 20f,
            animationEnabled = false,
            locale = Locale.US
        )

        assertFalse(revealed.hasActiveRanges)
        assertFalse(appendedWithoutAnimation.hasActiveRanges)
        assertEquals("Animated final", appendedWithoutAnimation.text)
        assertEquals(PocRevealMode.NONE, appendedWithoutAnimation.asRevealPlan().mode)
    }

    @Test
    fun fastLongTextStreamRemainsOrderedBoundedAndCompletesExactly() {
        val chunks = PocLongTextChunker.chunk(
            text = POC_LONG_TEXT_SOURCE,
            locale = Locale.SIMPLIFIED_CHINESE,
            targetUtf16Length = PocLongTextChunker.DEFAULT_TARGET_UTF16_LENGTH
        )
        var timeline = PocStreamingRevealTimeline()

        chunks.forEachIndexed { index, chunk ->
            val nowMillis = index * PocStreamingSpeed.FAST.intervalMillis.toFloat()
            timeline = timeline.append(
                suffix = chunk,
                nowMillis = nowMillis,
                locale = Locale.SIMPLIFIED_CHINESE
            )

            assertTrue(timeline.activeRanges.zipWithNext().all { (left, right) ->
                left.end <= right.start
            })
            assertTrue(timeline.activeRanges.all { range ->
                range.start >= 0 && range.end <= timeline.text.length
            })
            assertTrue(timeline.activeRanges.all { range ->
                range.delayMillis >= nowMillis - PocRevealRange.FADE_DURATION_MILLIS
            })
            assertTrue(
                timeline.completionTimeMillis == null ||
                    timeline.completionTimeMillis!! <= nowMillis + 600f
            )
        }

        assertEquals(POC_LONG_TEXT_SOURCE, timeline.text)
        assertTrue(timeline.hasActiveRanges)
        val completionTime = requireNotNull(timeline.completionTimeMillis)
        timeline = timeline.settle(completionTime)
        assertFalse(timeline.hasActiveRanges)
        assertEquals(POC_LONG_TEXT_SOURCE, timeline.text)
    }

    @Test
    fun emptyChunksDoNotCreateARevisionOrRevealRange() {
        val original = PocStreamingRevealTimeline()

        val result = original.append("", nowMillis = 100f)

        assertEquals(original, result)
    }
}
