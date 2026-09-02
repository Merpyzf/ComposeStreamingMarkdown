package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange

/** Normalizes parser-specific table escapes and cell padding without changing inline semantics. */
fun trimTableCellContent(content: InlineContent): InlineContent {
    val normalizedContent = normalizeEscapedTablePipesInCode(content)
    val firstVisible = normalizedContent.renderedText.indexOfFirst { !it.isWhitespace() }
    if (firstVisible < 0) return InlineContent.of(emptyList())
    val lastVisibleExclusive = normalizedContent.renderedText.indexOfLast { !it.isWhitespace() } + 1
    if (
        firstVisible == 0 &&
        lastVisibleExclusive == normalizedContent.renderedText.length
    ) {
        return normalizedContent
    }

    val result = mutableListOf<MarkdownInline>()
    var renderedOffset = 0
    var semanticOffset = 0
    normalizedContent.nodes.forEach { node ->
        val keptStart = maxOf(firstVisible, node.renderedRange.start)
        val keptEnd = minOf(lastVisibleExclusive, node.renderedRange.endExclusive)
        if (keptStart >= keptEnd) return@forEach

        val localStart = keptStart - node.renderedRange.start
        val localEnd = keptEnd - node.renderedRange.start
        val text = node.text.substring(localStart, localEnd)
        val semanticText = if (node.semanticText.length == node.text.length) {
            node.semanticText.substring(localStart, localEnd)
        } else {
            // Embedded objects are non-whitespace atomic runs, so an edge trim never slices one.
            node.semanticText
        }
        val sourceRange = if (node.sourceRange.length == node.text.length) {
            SourceRange(
                start = node.sourceRange.start + localStart,
                endExclusive = node.sourceRange.start + localEnd,
            )
        } else {
            node.sourceRange
        }
        result += node.copy(
            sourceRange = sourceRange,
            renderedRange = RenderedRange(renderedOffset, renderedOffset + text.length),
            text = text,
            semanticRange = RenderedRange(semanticOffset, semanticOffset + semanticText.length),
            semanticText = semanticText,
        )
        renderedOffset += text.length
        semanticOffset += semanticText.length
    }
    return InlineContent.of(result)
}

private fun normalizeEscapedTablePipesInCode(content: InlineContent): InlineContent {
    if (content.nodes.none { it.kind == com.zhijian.composestreamingmarkdown.core.InlineKind.Code }) {
        return content
    }
    var renderedOffset = 0
    var semanticOffset = 0
    val nodes = content.nodes.map { node ->
        val text = if (node.kind == com.zhijian.composestreamingmarkdown.core.InlineKind.Code) {
            node.text.removeOneEscapeBeforeTablePipes()
        } else {
            node.text
        }
        val semanticText = if (
            node.kind == com.zhijian.composestreamingmarkdown.core.InlineKind.Code
        ) {
            node.semanticText.removeOneEscapeBeforeTablePipes()
        } else {
            node.semanticText
        }
        node.copy(
            renderedRange = RenderedRange(renderedOffset, renderedOffset + text.length),
            text = text,
            semanticRange = RenderedRange(semanticOffset, semanticOffset + semanticText.length),
            semanticText = semanticText,
        ).also {
            renderedOffset += text.length
            semanticOffset += semanticText.length
        }
    }
    return InlineContent.of(nodes)
}

/** A table delimiter consumes exactly one immediately preceding backslash, including in code. */
private fun String.removeOneEscapeBeforeTablePipes(): String {
    if ("\\|" !in this) return this
    return buildString(length) {
        var index = 0
        while (index < this@removeOneEscapeBeforeTablePipes.length) {
            if (this@removeOneEscapeBeforeTablePipes[index] != '\\') {
                append(this@removeOneEscapeBeforeTablePipes[index])
                index += 1
                continue
            }
            val runStart = index
            while (
                index < this@removeOneEscapeBeforeTablePipes.length &&
                this@removeOneEscapeBeforeTablePipes[index] == '\\'
            ) {
                index += 1
            }
            val followedByPipe = index < this@removeOneEscapeBeforeTablePipes.length &&
                this@removeOneEscapeBeforeTablePipes[index] == '|'
            val runLength = index - runStart
            repeat(if (followedByPipe) runLength - 1 else runLength) { append('\\') }
            if (followedByPipe) {
                append('|')
                index += 1
            }
        }
    }
}
