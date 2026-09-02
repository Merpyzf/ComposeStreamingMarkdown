package com.zhijian.composestreamingmarkdown.poc.reveal

import java.text.BreakIterator
import java.util.Locale

internal data class PocStreamingRevealTimeline(
    val text: String = "",
    val activeRanges: List<PocRevealRange> = emptyList(),
    val revision: Long = 0L
) {
    init {
        require(activeRanges.all { it.end <= text.length }) {
            "All active ranges must be inside the accumulated text"
        }
        require(activeRanges.zipWithNext().all { (left, right) -> left.end <= right.start }) {
            "Active ranges must be ordered and non-overlapping"
        }
    }

    val hasActiveRanges: Boolean
        get() = activeRanges.isNotEmpty()

    val completionTimeMillis: Float?
        get() = activeRanges.maxOfOrNull { it.delayMillis + it.durationMillis }

    fun append(
        suffix: String,
        nowMillis: Float,
        animationEnabled: Boolean = true,
        locale: Locale = Locale.getDefault()
    ): PocStreamingRevealTimeline {
        if (suffix.isEmpty()) return settle(nowMillis)

        val settled = settle(nowMillis)
        val nextText = settled.text + suffix
        if (!animationEnabled) {
            return PocStreamingRevealTimeline(
                text = nextText,
                activeRanges = emptyList(),
                revision = settled.revision + 1
            )
        }

        val appendPlan = PocRevealPlanner.plan(
            previousText = settled.text,
            currentText = nextText,
            animationEnabled = true,
            locale = locale
        )
        if (!appendPlan.isAnimated) {
            return PocStreamingRevealTimeline(
                text = nextText,
                activeRanges = emptyList(),
                revision = settled.revision + 1
            )
        }

        val newRanges = appendPlan.ranges.map { range ->
            range.copy(delayMillis = nowMillis + range.delayMillis)
        }
        return PocStreamingRevealTimeline(
            text = nextText,
            activeRanges = settled.activeRanges + newRanges,
            revision = settled.revision + 1
        )
    }

    fun settle(nowMillis: Float): PocStreamingRevealTimeline {
        val remaining = activeRanges.filter { range ->
            range.alphaAt(nowMillis) < 1f
        }
        if (remaining.size == activeRanges.size) return this
        return copy(
            activeRanges = remaining,
            revision = revision + 1
        )
    }

    fun revealImmediately(): PocStreamingRevealTimeline {
        if (activeRanges.isEmpty()) return this
        return copy(
            activeRanges = emptyList(),
            revision = revision + 1
        )
    }

    fun asRevealPlan(): PocRevealPlan = if (activeRanges.isEmpty()) {
        PocRevealPlan(
            text = text,
            mode = PocRevealMode.NONE,
            ranges = emptyList()
        )
    } else {
        PocRevealPlan(
            text = text,
            mode = PocRevealMode.STREAMING_APPEND,
            ranges = activeRanges
        )
    }
}

internal object PocLongTextChunker {
    fun chunk(
        text: String,
        locale: Locale = Locale.getDefault(),
        targetUtf16Length: Int = DEFAULT_TARGET_UTF16_LENGTH
    ): List<String> {
        require(targetUtf16Length > 0) { "targetUtf16Length must be positive" }
        if (text.isEmpty()) return emptyList()

        val characterIterator = BreakIterator.getCharacterInstance(locale).apply {
            setText(text)
        }
        val result = mutableListOf<String>()
        var chunkStart = characterIterator.first()
        var graphemeStart = chunkStart
        var boundary = characterIterator.next()
        while (boundary != BreakIterator.DONE) {
            val currentLength = boundary - chunkStart
            val grapheme = text.substring(graphemeStart, boundary)
            val shouldFlush = grapheme.contains('\n') ||
                (currentLength >= targetUtf16Length && grapheme.endsAtNaturalBoundary()) ||
                currentLength >= targetUtf16Length * MAX_TARGET_MULTIPLIER

            if (shouldFlush) {
                result += text.substring(chunkStart, boundary)
                chunkStart = boundary
            }
            graphemeStart = boundary
            boundary = characterIterator.next()
        }
        if (chunkStart < text.length) {
            result += text.substring(chunkStart)
        }
        return result
    }

    private fun String.endsAtNaturalBoundary(): Boolean {
        val codePoint = codePointBefore(length)
        val type = Character.getType(codePoint)
        return Character.isWhitespace(codePoint) ||
            type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt()
    }

    const val DEFAULT_TARGET_UTF16_LENGTH = 10
    const val MAX_TARGET_MULTIPLIER = 2
}
