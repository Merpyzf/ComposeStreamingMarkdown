package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import com.zhijian.composestreamingmarkdown.core.MarkdownMathSyntax
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.SourceRange

data class MarkdownMathSpan(
    val sourceRange: SourceRange,
    val expressionRange: SourceRange,
    val delimiter: MarkdownMathDelimiter,
    val displayMode: MarkdownMathDisplayMode,
)

data class MarkdownMathScanResult(
    val parsingSource: String,
    val spans: List<MarkdownMathSpan>,
    val rejectedRanges: List<SourceRange>,
    val hasPotentialDelimiter: Boolean = spans.isNotEmpty() || rejectedRanges.isNotEmpty(),
) {
    init {
        require(parsingSource.length >= spans.maxOfOrNull { it.sourceRange.endExclusive } ?: 0)
    }

    fun spansInside(range: SourceRange): List<MarkdownMathSpan> = spans.filter {
        it.sourceRange.start >= range.start && it.sourceRange.endExclusive <= range.endExclusive
    }

    fun blockSpans(): List<MarkdownMathSpan> = spans.filter {
        it.displayMode == MarkdownMathDisplayMode.Block
    }
}

/**
 * Finds closed chat-style math expressions without changing canonical source offsets.
 *
 * Accepted expressions are masked with private-use characters in [parsingSource], preserving
 * UTF-16 length and line breaks. Parser adapters therefore keep authoritative source ranges while
 * Markdown delimiters inside formulas cannot be reinterpreted as tables, emphasis, or links.
 */
class MarkdownMathScanner(
    private val syntax: MarkdownMathSyntax = MarkdownMathSyntax.LlmCompatible,
    private val limits: MarkdownParseLimits = MarkdownParseLimits(),
) {
    fun scan(source: String): MarkdownMathScanResult {
        if (syntax == MarkdownMathSyntax.Disabled || source.isEmpty()) {
            return MarkdownMathScanResult(source, emptyList(), emptyList())
        }
        if (!source.containsPotentialMathDelimiter()) {
            return MarkdownMathScanResult(source, emptyList(), emptyList())
        }
        val excluded = excludedMarkdownCodeAndDestinations(source)
        val spans = ArrayList<MarkdownMathSpan>()
        val rejected = ArrayList<SourceRange>()
        var index = 0
        while (index < source.length) {
            if (excluded[index] || source[index].isEscaped(source, index)) {
                index++
                continue
            }
            val candidate = when {
                source.startsWith("$$", index) -> findDollarBlock(source, index, excluded)
                source.startsWith("\\[", index) -> findSlashDelimitedBlock(source, index, excluded)
                source.startsWith("\\(", index) -> findSlashDelimitedInline(source, index, excluded)
                syntax == MarkdownMathSyntax.LlmCompatible && source[index] == '$' ->
                    findDollarInline(source, index, excluded)

                else -> null
            }
            if (candidate == null) {
                index++
                continue
            }
            val expressionLength = candidate.expressionRange.length
            if (
                spans.size >= limits.maxMathExpressions ||
                expressionLength > limits.maxMathExpressionLength
            ) {
                rejected += candidate.sourceRange
            } else {
                spans += candidate
            }
            index = candidate.sourceRange.endExclusive
        }

        if (spans.isEmpty()) {
            return MarkdownMathScanResult(
                parsingSource = source,
                spans = emptyList(),
                rejectedRanges = rejected,
                hasPotentialDelimiter = true,
            )
        }
        val masked = StringBuilder(source)
        spans.forEach { span ->
            for (offset in span.sourceRange.start until span.sourceRange.endExclusive) {
                if (source[offset] != '\n' && source[offset] != '\r') {
                    masked.setCharAt(offset, MATH_MASK)
                }
            }
        }
        return MarkdownMathScanResult(
            parsingSource = masked.toString(),
            spans = spans,
            rejectedRanges = rejected,
            hasPotentialDelimiter = true,
        )
    }

    /**
     * Scans a strict append after the caller has established that the previous source contained no
     * possible math delimiter. Only the suffix and its one-character boundary need inspection;
     * finding a candidate falls back to the complete safety scan.
     */
    fun scanAppendAfterCandidateFreePrefix(
        source: String,
        appendedStart: Int,
    ): MarkdownMathScanResult {
        require(appendedStart in 0..source.length)
        val boundaryStart = (appendedStart - 1).coerceAtLeast(0)
        return if (source.containsPotentialMathDelimiter(boundaryStart)) {
            scan(source)
        } else {
            MarkdownMathScanResult(source, emptyList(), emptyList())
        }
    }

    private fun findDollarBlock(
        source: String,
        start: Int,
        excluded: BooleanArray,
    ): MarkdownMathSpan? {
        if (!linePrefixIsWhitespace(source, start)) return null
        var close = start + 2
        while (close + 1 < source.length) {
            if (
                !excluded[close] &&
                source.startsWith("$$", close) &&
                !source[close].isEscaped(source, close) &&
                lineSuffixIsWhitespace(source, close + 2)
            ) {
                return span(
                    source = source,
                    start = start,
                    endExclusive = close + 2,
                    expressionStart = start + 2,
                    expressionEnd = close,
                    delimiter = MarkdownMathDelimiter.DollarBlock,
                    displayMode = MarkdownMathDisplayMode.Block,
                )
            }
            close++
        }
        return null
    }

    private fun findSlashDelimitedBlock(
        source: String,
        start: Int,
        excluded: BooleanArray,
    ): MarkdownMathSpan? {
        if (!linePrefixIsWhitespace(source, start)) return null
        var close = start + 2
        while (close + 1 < source.length) {
            if (
                !excluded[close] &&
                source.startsWith("\\]", close) &&
                !source[close].isEscaped(source, close) &&
                lineSuffixIsWhitespace(source, close + 2)
            ) {
                return span(
                    source = source,
                    start = start,
                    endExclusive = close + 2,
                    expressionStart = start + 2,
                    expressionEnd = close,
                    delimiter = MarkdownMathDelimiter.Brackets,
                    displayMode = MarkdownMathDisplayMode.Block,
                )
            }
            close++
        }
        return null
    }

    private fun findSlashDelimitedInline(
        source: String,
        start: Int,
        excluded: BooleanArray,
    ): MarkdownMathSpan? {
        val lineEnd = source.lineEnd(start)
        var close = start + 2
        while (close + 1 < lineEnd) {
            if (
                !excluded[close] &&
                source.startsWith("\\)", close) &&
                !source[close].isEscaped(source, close)
            ) {
                return span(
                    source = source,
                    start = start,
                    endExclusive = close + 2,
                    expressionStart = start + 2,
                    expressionEnd = close,
                    delimiter = MarkdownMathDelimiter.Parentheses,
                    displayMode = MarkdownMathDisplayMode.Inline,
                )
            }
            close++
        }
        return null
    }

    private fun findDollarInline(
        source: String,
        start: Int,
        excluded: BooleanArray,
    ): MarkdownMathSpan? {
        if (source.getOrNull(start + 1)?.let { it == '$' || it.isWhitespace() } != false) {
            return null
        }
        val lineEnd = source.lineEnd(start)
        var close = start + 1
        while (close < lineEnd) {
            if (
                !excluded[close] &&
                source[close] == '$' &&
                source.getOrNull(close + 1) != '$' &&
                !source[close].isEscaped(source, close) &&
                !source[close - 1].isWhitespace() &&
                source.getOrNull(close + 1)?.isDigit() != true
            ) {
                // A leading digit is common to both math and currency. Keep compact expressions
                // such as `$2x$`, but reject prose-like runs so `$5 and $10` cannot consume a
                // later dollar delimiter and turn the rest of the line into a formula.
                if (
                    source[start + 1].isDigit() &&
                    source.substring(start + 1, close).any(Char::isWhitespace)
                ) {
                    return null
                }
                return span(
                    source = source,
                    start = start,
                    endExclusive = close + 1,
                    expressionStart = start + 1,
                    expressionEnd = close,
                    delimiter = MarkdownMathDelimiter.DollarInline,
                    displayMode = MarkdownMathDisplayMode.Inline,
                )
            }
            close++
        }
        return null
    }

    private fun span(
        source: String,
        start: Int,
        endExclusive: Int,
        expressionStart: Int,
        expressionEnd: Int,
        delimiter: MarkdownMathDelimiter,
        displayMode: MarkdownMathDisplayMode,
    ): MarkdownMathSpan? {
        var trimmedStart = expressionStart
        var trimmedEnd = expressionEnd
        while (trimmedStart < trimmedEnd && source[trimmedStart].isWhitespace()) trimmedStart++
        while (trimmedEnd > trimmedStart && source[trimmedEnd - 1].isWhitespace()) trimmedEnd--
        if (trimmedStart == trimmedEnd) return null
        return MarkdownMathSpan(
            sourceRange = SourceRange(start, endExclusive),
            expressionRange = SourceRange(trimmedStart, trimmedEnd),
            delimiter = delimiter,
            displayMode = displayMode,
        )
    }
}

private fun String.containsPotentialMathDelimiter(startIndex: Int = 0): Boolean {
    if (indexOf('$', startIndex) >= 0) return true
    var slash = indexOf('\\', startIndex)
    while (slash >= 0) {
        if (getOrNull(slash + 1) == '(' || getOrNull(slash + 1) == '[') return true
        slash = indexOf('\\', slash + 1)
    }
    return false
}

private fun excludedMarkdownCodeAndDestinations(source: String): BooleanArray {
    val excluded = BooleanArray(source.length)
    markFencedCode(source, excluded)
    markInlineCode(source, excluded)
    markLinkDestinations(source, excluded)
    return excluded
}

private fun markFencedCode(source: String, excluded: BooleanArray) {
    var lineStart = 0
    var openFence: Fence? = null
    while (lineStart < source.length) {
        val lineEnd = source.lineEnd(lineStart)
        var markerStart = lineStart
        while (markerStart < lineEnd && markerStart - lineStart < 3 && source[markerStart] == ' ') {
            markerStart++
        }
        val marker = source.getOrNull(markerStart)
        val run = if (marker == '`' || marker == '~') {
            source.runLength(markerStart, marker)
        } else {
            0
        }
        val closes = openFence?.let { run >= it.length && marker == it.marker } == true
        val opens = openFence == null && run >= 3
        if (openFence != null || opens) {
            for (index in lineStart until lineEnd) excluded[index] = true
        }
        if (closes) {
            openFence = null
        } else if (opens) {
            openFence = Fence(requireNotNull(marker), run)
        }
        lineStart = if (lineEnd < source.length) lineEnd + 1 else source.length
    }
}

private fun markInlineCode(source: String, excluded: BooleanArray) {
    var index = 0
    while (index < source.length) {
        if (excluded[index] || source[index] != '`' || source[index].isEscaped(source, index)) {
            index++
            continue
        }
        val run = source.runLength(index, '`')
        var close = index + run
        var found = -1
        while (close < source.length) {
            if (!excluded[close] && source[close] == '`' && source.runLength(close, '`') == run) {
                found = close
                break
            }
            close++
        }
        if (found < 0) {
            index += run
            continue
        }
        for (offset in index until found + run) excluded[offset] = true
        index = found + run
    }
}

private fun markLinkDestinations(source: String, excluded: BooleanArray) {
    var index = 0
    while (index + 1 < source.length) {
        if (
            !excluded[index] &&
            source[index] == ']' &&
            source[index + 1] == '(' &&
            !source[index].isEscaped(source, index)
        ) {
            var depth = 1
            var cursor = index + 2
            while (cursor < source.length && depth > 0 && source[cursor] != '\n') {
                if (!source[cursor].isEscaped(source, cursor)) {
                    if (source[cursor] == '(') depth++
                    if (source[cursor] == ')') depth--
                }
                cursor++
            }
            if (depth == 0) {
                for (offset in index + 1 until cursor) excluded[offset] = true
                index = cursor
                continue
            }
        }
        index++
    }
}

private fun linePrefixIsWhitespace(source: String, offset: Int): Boolean {
    var cursor = offset - 1
    while (cursor >= 0 && source[cursor] != '\n' && source[cursor] != '\r') {
        if (!source[cursor].isWhitespace()) return false
        cursor--
    }
    return true
}

private fun lineSuffixIsWhitespace(source: String, offset: Int): Boolean {
    var cursor = offset
    while (cursor < source.length && source[cursor] != '\n' && source[cursor] != '\r') {
        if (!source[cursor].isWhitespace()) return false
        cursor++
    }
    return true
}

private fun String.lineEnd(offset: Int): Int {
    val newline = indexOf('\n', offset)
    return if (newline < 0) length else newline
}

private fun String.runLength(start: Int, marker: Char): Int {
    var end = start
    while (end < length && this[end] == marker) end++
    return end - start
}

private fun Char.isEscaped(source: String, offset: Int): Boolean {
    var slashCount = 0
    var cursor = offset - 1
    while (cursor >= 0 && source[cursor] == '\\') {
        slashCount++
        cursor--
    }
    return slashCount % 2 == 1
}

private data class Fence(val marker: Char, val length: Int)

private const val MATH_MASK: Char = '\uE000'
