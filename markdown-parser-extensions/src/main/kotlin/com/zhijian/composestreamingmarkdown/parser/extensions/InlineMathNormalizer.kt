package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange

/** U+FFFC is the platform-neutral layout placeholder used by Compose inline content. */
const val INLINE_MATH_PLACEHOLDER: Char = '\uFFFC'

/**
 * Replaces closed inline math source runs with atomic layout objects while preserving semantic
 * LaTeX. The operation is deliberately conservative: a parser node must have a one-to-one source
 * mapping before it can be split. If a third-party parser ever changes that invariant, the source
 * remains readable instead of risking corrupt ranges.
 */
fun normalizeInlineMath(
    content: InlineContent,
    source: String,
    scanResult: MarkdownMathScanResult,
): InlineContent {
    if (scanResult.spans.isEmpty() || content.nodes.isEmpty()) return content
    val inlineSpans = scanResult.spans.filter {
        it.displayMode == MarkdownMathDisplayMode.Inline
    }
    if (inlineSpans.isEmpty()) return content

    val result = ArrayList<MarkdownInline>(content.nodes.size + inlineSpans.size * 2)
    var layoutOffset = 0
    var semanticOffset = 0

    fun append(
        template: MarkdownInline,
        sourceRange: SourceRange,
        layoutText: String,
        semanticText: String = layoutText,
        kind: InlineKind = template.kind,
        embeddedContent: InlineEmbeddedContent? = template.embeddedContent,
    ) {
        if (layoutText.isEmpty() && semanticText.isEmpty()) return
        val layoutRange = RenderedRange(layoutOffset, layoutOffset + layoutText.length)
        val semanticRange = RenderedRange(semanticOffset, semanticOffset + semanticText.length)
        result += template.copy(
            sourceRange = sourceRange,
            renderedRange = layoutRange,
            text = layoutText,
            kind = kind,
            semanticRange = semanticRange,
            semanticText = semanticText,
            embeddedContent = embeddedContent,
        )
        layoutOffset = layoutRange.endExclusive
        semanticOffset = semanticRange.endExclusive
    }

    content.nodes.forEach { node ->
        val spans = inlineSpans.filter {
            it.sourceRange.start >= node.sourceRange.start &&
                it.sourceRange.endExclusive <= node.sourceRange.endExclusive
        }
        val hasDirectMapping = node.sourceRange.length == node.text.length &&
            node.semanticText == node.text
        if (spans.isEmpty() || !hasDirectMapping || node.kind == InlineKind.Code) {
            append(
                template = node,
                sourceRange = node.sourceRange,
                layoutText = node.text,
                semanticText = node.semanticText,
            )
            return@forEach
        }

        var cursor = node.sourceRange.start
        spans.sortedBy { it.sourceRange.start }.forEach { span ->
            if (span.sourceRange.start > cursor) {
                val beforeRange = SourceRange(cursor, span.sourceRange.start)
                val beforeText = source.substring(beforeRange.start, beforeRange.endExclusive)
                append(node, beforeRange, beforeText)
            }
            val latex = source.substring(
                span.expressionRange.start,
                span.expressionRange.endExclusive,
            )
            append(
                template = node,
                sourceRange = span.sourceRange,
                layoutText = INLINE_MATH_PLACEHOLDER.toString(),
                semanticText = latex,
                kind = InlineKind.Math,
                embeddedContent = InlineEmbeddedContent.Math(
                    latex = latex,
                    expressionSourceRange = span.expressionRange,
                    delimiter = span.delimiter,
                ),
            )
            cursor = span.sourceRange.endExclusive
        }
        if (cursor < node.sourceRange.endExclusive) {
            val afterRange = SourceRange(cursor, node.sourceRange.endExclusive)
            val afterText = source.substring(afterRange.start, afterRange.endExclusive)
            append(node, afterRange, afterText)
        }
    }
    return InlineContent.of(result)
}

fun MarkdownMathScanResult.standaloneBlockSpan(
    source: String,
    containerRange: SourceRange,
): MarkdownMathSpan? {
    val visibleStart = source.indexOfFirstNonWhitespace(containerRange)
    val visibleEnd = source.indexAfterLastNonWhitespace(containerRange)
    return spans.singleOrNull { span ->
        span.displayMode == MarkdownMathDisplayMode.Block &&
            span.sourceRange.start == visibleStart &&
            span.sourceRange.endExclusive == visibleEnd
    }
}

private fun String.indexOfFirstNonWhitespace(range: SourceRange): Int {
    var index = range.start
    while (index < range.endExclusive && this[index].isWhitespace()) index++
    return index
}

private fun String.indexAfterLastNonWhitespace(range: SourceRange): Int {
    var index = range.endExclusive
    while (index > range.start && this[index - 1].isWhitespace()) index--
    return index
}
