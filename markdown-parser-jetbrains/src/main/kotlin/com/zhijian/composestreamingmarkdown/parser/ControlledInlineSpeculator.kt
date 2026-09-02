package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.ParseConfidence
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange

/** Conservative tail-only emphasis inference. It never mutates source or third-party AST state. */
internal object ControlledInlineSpeculator {
    fun transform(block: MarkdownBlock, source: String): MarkdownBlock {
        val content = when (block) {
            is ParagraphBlock -> block.content
            is HeadingBlock -> block.content
            else -> return block
        }
        val candidate = findCandidate(content, source)
        if (candidate == null) {
            val sourceCandidate = findSourceCandidate(block, source) ?: return block
            val inferred = if (sourceCandidate.isStrong) {
                content.takeIf { value -> value.nodes.any { it.styles.isStrong } }
            } else {
                content.takeIf { value -> value.nodes.any { it.styles.isEmphasis } }
            } ?: applySourceCandidate(content, sourceCandidate) ?: return block
            return markSpeculative(block, inferred)
        }
        val transformed = applyCandidate(content, candidate) ?: return block
        return markSpeculative(block, transformed)
    }

    fun restoreCanonicalLiterals(block: MarkdownBlock, source: String): MarkdownBlock {
        val content = when (block) {
            is ParagraphBlock -> block.content
            is HeadingBlock -> block.content
            else -> return block
        }
        val candidate = findSourceCandidate(block, source) ?: return block
        val delimiterRange = SourceRange(
            candidate.sourceStart,
            candidate.sourceStart + candidate.delimiterLength,
        )
        val markerAlreadyVisible = content.nodes.any { node ->
            node.sourceRange.start <= delimiterRange.start &&
                node.sourceRange.endExclusive >= delimiterRange.endExclusive &&
                candidate.delimiterLength <= node.text.length
        }
        if (markerAlreadyVisible) return markCanonical(block, content)

        val result = mutableListOf<MarkdownInline>()
        var renderedOffset = 0
        var semanticOffset = 0
        var markerInserted = false
        val delimiter = source.substring(delimiterRange.start, delimiterRange.endExclusive)

        fun append(node: MarkdownInline) {
            if (node.text.isEmpty()) return
            val renderedRange = RenderedRange(renderedOffset, renderedOffset + node.text.length)
            val semanticRange = RenderedRange(
                semanticOffset,
                semanticOffset + node.semanticText.length,
            )
            result += node.copy(renderedRange = renderedRange, semanticRange = semanticRange)
            renderedOffset = renderedRange.endExclusive
            semanticOffset = semanticRange.endExclusive
        }

        fun insertMarker() {
            if (markerInserted) return
            append(
                MarkdownInline(
                    sourceRange = delimiterRange,
                    renderedRange = RenderedRange(renderedOffset, renderedOffset + delimiter.length),
                    text = delimiter,
                ),
            )
            markerInserted = true
        }

        content.nodes.forEach { original ->
            if (!markerInserted && original.sourceRange.start >= delimiterRange.endExclusive) {
                insertMarker()
            }
            val styles = if (original.sourceRange.start >= delimiterRange.endExclusive) {
                if (candidate.isStrong) {
                    original.styles.copy(isStrong = false)
                } else {
                    original.styles.copy(isEmphasis = false)
                }
            } else {
                original.styles
            }
            append(original.copy(styles = styles))
        }
        insertMarker()
        return markCanonical(block, InlineContent.of(result))
    }

    private fun findCandidate(content: InlineContent, source: String): Candidate? {
        for (nodeIndex in content.nodes.indices.reversed()) {
            val node = content.nodes[nodeIndex]
            if (node.styles != InlineStyleSet()) continue
            if (node.sourceRange.length != node.text.length) continue
            for (localIndex in node.text.indices.reversed()) {
                val delimiter = delimiterAt(node.text, localIndex) ?: continue
                val sourceStart = node.sourceRange.start + localIndex
                val sourceEnd = sourceStart + delimiter.length
                if (sourceEnd >= source.length || source[sourceEnd].isWhitespace()) continue
                if (isEscaped(source, sourceStart)) continue
                if (delimiter.first() == '_' && isIntrawordUnderscore(source, sourceStart, sourceEnd)) {
                    continue
                }
                if (!suffixIsPlain(content, nodeIndex, localIndex + delimiter.length)) continue
                val visibleSuffix = buildString {
                    append(node.text.substring(localIndex + delimiter.length))
                    content.nodes.drop(nodeIndex + 1).forEach { append(it.text) }
                }
                if (visibleSuffix.isBlank() || delimiter in visibleSuffix) continue
                return Candidate(
                    nodeIndex = nodeIndex,
                    localIndex = localIndex,
                    delimiter = delimiter,
                    sourceStart = sourceStart,
                )
            }
        }
        return null
    }

    private fun delimiterAt(text: String, index: Int): String? {
        val marker = text[index]
        if (marker != '*' && marker != '_') return null
        if (index > 0 && text[index - 1] == marker) return null
        return if (index + 1 < text.length && text[index + 1] == marker) {
            "$marker$marker"
        } else {
            marker.toString()
        }
    }

    private fun suffixIsPlain(content: InlineContent, nodeIndex: Int, localStart: Int): Boolean {
        val candidateNode = content.nodes[nodeIndex]
        if (localStart >= candidateNode.text.length && nodeIndex == content.nodes.lastIndex) {
            return false
        }
        return content.nodes.drop(nodeIndex + 1).all { node ->
            node.styles == InlineStyleSet() && !node.styles.isCode
        }
    }

    private fun applyCandidate(content: InlineContent, candidate: Candidate): InlineContent? {
        val result = mutableListOf<MarkdownInline>()
        var renderedOffset = 0
        val speculativeStyle = if (candidate.delimiter.length == 2) {
            InlineStyleSet(isStrong = true)
        } else {
            InlineStyleSet(isEmphasis = true)
        }

        fun appendNode(
            sourceRange: SourceRange,
            text: String,
            template: MarkdownInline,
            styles: InlineStyleSet = template.styles,
        ) {
            if (text.isEmpty()) return
            val renderedRange = RenderedRange(renderedOffset, renderedOffset + text.length)
            result += template.copy(
                sourceRange = sourceRange,
                renderedRange = renderedRange,
                text = text,
                semanticRange = renderedRange,
                semanticText = text,
                styles = styles,
            )
            renderedOffset = renderedRange.endExclusive
        }

        content.nodes.forEachIndexed { index, node ->
            when {
                index < candidate.nodeIndex -> appendNode(node.sourceRange, node.text, node)
                index == candidate.nodeIndex -> {
                    val before = node.text.substring(0, candidate.localIndex)
                    appendNode(
                        SourceRange(node.sourceRange.start, candidate.sourceStart),
                        before,
                        node,
                    )
                    val suffixStart = candidate.localIndex + candidate.delimiter.length
                    val after = node.text.substring(suffixStart)
                    appendNode(
                        SourceRange(
                            candidate.sourceStart + candidate.delimiter.length,
                            node.sourceRange.endExclusive,
                        ),
                        after,
                        node,
                        speculativeStyle,
                    )
                }
                else -> appendNode(node.sourceRange, node.text, node, speculativeStyle)
            }
        }
        return InlineContent.of(result)
    }

    private fun isEscaped(source: String, offset: Int): Boolean {
        var slashCount = 0
        var index = offset - 1
        while (index >= 0 && source[index] == '\\') {
            slashCount += 1
            index -= 1
        }
        return slashCount % 2 == 1
    }

    private fun isIntrawordUnderscore(source: String, start: Int, end: Int): Boolean {
        val before = source.getOrNull(start - 1)
        val after = source.getOrNull(end)
        return before?.isLetterOrDigit() == true && after?.isLetterOrDigit() == true
    }

    private fun findSourceCandidate(block: MarkdownBlock, source: String): SourceCandidate? {
        val range = block.sourceRange
        val candidates = listOf("**", "__", "*", "_").mapNotNull { delimiter ->
            val offsets = delimiterOffsets(source, range, delimiter)
            if (offsets.size % 2 == 0) return@mapNotNull null
            val offset = offsets.last()
            val end = offset + delimiter.length
            if (end >= range.endExclusive || source[end].isWhitespace()) return@mapNotNull null
            if (delimiter.first() == '_' && isIntrawordUnderscore(source, offset, end)) {
                return@mapNotNull null
            }
            if (isInsideCodeSpan(source, range.start, offset)) return@mapNotNull null
            delimiter to offset
        }
        val inferred = candidates.maxByOrNull { it.second } ?: return null
        return SourceCandidate(
            sourceStart = inferred.second,
            delimiterLength = inferred.first.length,
            isStrong = inferred.first.length == 2,
        )
    }

    private fun delimiterOffsets(
        source: String,
        range: SourceRange,
        delimiter: String,
    ): List<Int> = buildList {
        var index = range.start
        while (index <= range.endExclusive - delimiter.length) {
            if (
                source.regionMatches(index, delimiter, 0, delimiter.length) &&
                !isEscaped(source, index) &&
                !(delimiter.length == 1 &&
                    (source.getOrNull(index - 1) == delimiter[0] ||
                        source.getOrNull(index + 1) == delimiter[0]))
            ) {
                add(index)
                index += delimiter.length
            } else {
                index += 1
            }
        }
    }

    private fun isInsideCodeSpan(source: String, start: Int, offset: Int): Boolean {
        var ticks = 0
        for (index in start until offset) {
            if (source[index] == '`' && !isEscaped(source, index)) ticks += 1
        }
        return ticks % 2 == 1
    }

    private fun applySourceCandidate(
        content: InlineContent,
        candidate: SourceCandidate,
    ): InlineContent? {
        val suffixStart = candidate.sourceStart + candidate.delimiterLength
        val speculativeStyle = if (candidate.isStrong) {
            InlineStyleSet(isStrong = true)
        } else {
            InlineStyleSet(isEmphasis = true)
        }
        val result = mutableListOf<MarkdownInline>()
        var renderedOffset = 0

        fun append(template: MarkdownInline, sourceRange: SourceRange, text: String, styled: Boolean) {
            if (text.isEmpty()) return
            val range = RenderedRange(renderedOffset, renderedOffset + text.length)
            result += template.copy(
                sourceRange = sourceRange,
                renderedRange = range,
                text = text,
                semanticRange = range,
                semanticText = text,
                styles = if (styled) speculativeStyle else template.styles,
            )
            renderedOffset = range.endExclusive
        }

        content.nodes.forEach { node ->
            if (node.sourceRange.endExclusive <= suffixStart) {
                append(node, node.sourceRange, node.text, styled = false)
            } else if (node.sourceRange.start >= suffixStart) {
                if (node.styles != InlineStyleSet()) return null
                append(node, node.sourceRange, node.text, styled = true)
            } else {
                if (node.styles != InlineStyleSet() || node.sourceRange.length != node.text.length) {
                    return null
                }
                val split = suffixStart - node.sourceRange.start
                append(
                    node,
                    SourceRange(node.sourceRange.start, suffixStart),
                    node.text.substring(0, split),
                    styled = false,
                )
                append(
                    node,
                    SourceRange(suffixStart, node.sourceRange.endExclusive),
                    node.text.substring(split),
                    styled = true,
                )
            }
        }
        return InlineContent.of(result)
    }

    private fun markSpeculative(block: MarkdownBlock, content: InlineContent): MarkdownBlock =
        when (block) {
            is ParagraphBlock -> block.copy(
                content = content,
                confidence = ParseConfidence.SpeculativeTail,
            )
            is HeadingBlock -> block.copy(
                content = content,
                confidence = ParseConfidence.SpeculativeTail,
            )
            else -> block
        }

    private fun markCanonical(block: MarkdownBlock, content: InlineContent): MarkdownBlock =
        when (block) {
            is ParagraphBlock -> block.copy(
                content = content,
                confidence = ParseConfidence.Canonical,
            )
            is HeadingBlock -> block.copy(
                content = content,
                confidence = ParseConfidence.Canonical,
            )
            else -> block
        }

    private data class Candidate(
        val nodeIndex: Int,
        val localIndex: Int,
        val delimiter: String,
        val sourceStart: Int,
    )

    private data class SourceCandidate(
        val sourceStart: Int,
        val delimiterLength: Int,
        val isStrong: Boolean,
    )
}
