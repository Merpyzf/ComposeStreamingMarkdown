package com.zhijian.composestreamingmarkdown.poc.reveal

import androidx.compose.animation.core.Easing
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

internal enum class PocRevealMode {
    NONE,
    WHOLE_PARAGRAPH,
    APPENDED_SUFFIX,
    STREAMING_APPEND
}

internal data class PocRevealRange(
    val start: Int,
    val end: Int,
    val delayMillis: Float,
    val durationMillis: Float = FADE_DURATION_MILLIS
) {
    init {
        require(start >= 0) { "start must be non-negative" }
        require(end > start) { "end must be greater than start" }
        require(delayMillis >= 0f) { "delayMillis must be non-negative" }
        require(durationMillis > 0f) { "durationMillis must be positive" }
    }

    fun alphaAt(playTimeMillis: Float): Float {
        val fraction = ((playTimeMillis - delayMillis) / durationMillis).coerceIn(0f, 1f)
        return SwiftParagraphEasing.transform(fraction)
    }

    companion object {
        const val FADE_DURATION_MILLIS = 500f
    }
}

internal data class PocRevealPlan(
    val text: String,
    val mode: PocRevealMode,
    val ranges: List<PocRevealRange>
) {
    init {
        require(ranges.all { it.end <= text.length }) {
            "All reveal ranges must be inside the final text"
        }
        require(ranges.zipWithNext().all { (left, right) -> left.end <= right.start }) {
            "Reveal ranges must be ordered and non-overlapping"
        }
        require((mode == PocRevealMode.NONE) == ranges.isEmpty()) {
            "NONE must have no ranges and animated modes must have at least one range"
        }
    }

    val isAnimated: Boolean
        get() = mode != PocRevealMode.NONE && ranges.isNotEmpty()
}

internal object SwiftParagraphEasing : Easing {
    override fun transform(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        val t2 = t * t
        val t3 = t2 * t
        val inverse = 1f - t
        val inverse2 = inverse * inverse
        return 3f * inverse2 * t * 0.1f + 3f * inverse * t2 + t3
    }
}

internal object PocRevealPlanner {
    const val WORD_START_WINDOW_MILLIS = 100f

    fun plan(
        previousText: String?,
        currentText: String,
        animationEnabled: Boolean = true,
        locale: Locale = Locale.getDefault()
    ): PocRevealPlan {
        if (!animationEnabled || currentText.isEmpty()) {
            return noAnimation(currentText)
        }

        if (previousText.isNullOrEmpty()) {
            return PocRevealPlan(
                text = currentText,
                mode = PocRevealMode.WHOLE_PARAGRAPH,
                ranges = listOf(
                    PocRevealRange(
                        start = 0,
                        end = currentText.length,
                        delayMillis = 0f
                    )
                )
            )
        }

        if (currentText.length <= previousText.length || !currentText.startsWith(previousText)) {
            return noAnimation(currentText)
        }

        val suffixStart = previousText.length
        if (!isCharacterBoundary(currentText, suffixStart, locale)) {
            return noAnimation(currentText)
        }

        val segments = splitLocalizedSegments(
            text = currentText,
            start = suffixStart,
            end = currentText.length,
            locale = locale
        )
        val characterIterator = BreakIterator.getCharacterInstance(locale).apply {
            setText(currentText)
        }
        if (segments.any { (start, end) ->
                !characterIterator.isBoundary(start) || !characterIterator.isBoundary(end)
            }
        ) {
            return noAnimation(currentText)
        }
        val delayStep = WORD_START_WINDOW_MILLIS / segments.size
        val ranges = segments.mapIndexed { index, segment ->
            PocRevealRange(
                start = segment.first,
                end = segment.second,
                delayMillis = index * delayStep
            )
        }

        return PocRevealPlan(
            text = currentText,
            mode = PocRevealMode.APPENDED_SUFFIX,
            ranges = ranges
        )
    }

    private fun noAnimation(text: String): PocRevealPlan = PocRevealPlan(
        text = text,
        mode = PocRevealMode.NONE,
        ranges = emptyList()
    )

    private fun isCharacterBoundary(text: String, offset: Int, locale: Locale): Boolean {
        val iterator = BreakIterator.getCharacterInstance(locale)
        iterator.setText(text)
        return iterator.isBoundary(offset)
    }

    private fun splitLocalizedSegments(
        text: String,
        start: Int,
        end: Int,
        locale: Locale
    ): List<Pair<Int, Int>> {
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(text)

        val words = mutableListOf<Pair<Int, Int>>()
        var boundaryStart = iterator.first()
        var boundaryEnd = iterator.next()
        while (boundaryEnd != BreakIterator.DONE) {
            val clampedStart = max(start, boundaryStart)
            val clampedEnd = min(end, boundaryEnd)
            if (
                clampedStart < clampedEnd &&
                containsWordCharacter(text, clampedStart, clampedEnd)
            ) {
                words += clampedStart to clampedEnd
            }
            boundaryStart = boundaryEnd
            boundaryEnd = iterator.next()
        }

        if (words.isEmpty()) {
            return listOf(start to end)
        }

        val result = mutableListOf<Pair<Int, Int>>()
        var cursor = start
        for ((wordStart, wordEnd) in words) {
            if (cursor < wordStart) {
                result += cursor to wordStart
            }
            result += wordStart to wordEnd
            cursor = wordEnd
        }
        if (cursor < end) {
            result += cursor to end
        }
        return result
    }

    private fun containsWordCharacter(text: String, start: Int, end: Int): Boolean {
        var index = start
        while (index < end) {
            val codePoint = text.codePointAt(index)
            if (Character.isLetterOrDigit(codePoint)) {
                return true
            }
            index += Character.charCount(codePoint)
        }
        return false
    }
}
