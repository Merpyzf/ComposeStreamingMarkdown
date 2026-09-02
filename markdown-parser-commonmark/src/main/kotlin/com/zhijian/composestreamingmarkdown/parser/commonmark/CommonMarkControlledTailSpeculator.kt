package com.zhijian.composestreamingmarkdown.parser.commonmark

import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.ParseConfidence
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange

/** The same deliberately narrow, one-layer tail inference used by the primary parser. */
internal object CommonMarkControlledTailSpeculator {
    fun transform(document: MarkdownDocument, source: String): MarkdownDocument {
        if (document.blocks.isEmpty()) return document
        val index = document.blocks.lastIndex
        val block = document.blocks[index]
        val content = when (block) {
            is ParagraphBlock -> block.content
            is HeadingBlock -> block.content
            else -> return document
        }
        val candidate = findCandidate(content, source) ?: return document
        val transformed = applyCandidate(content, candidate) ?: return document
        val speculative = when (block) {
            is ParagraphBlock -> block.copy(
                content = transformed,
                confidence = ParseConfidence.SpeculativeTail,
            )

            is HeadingBlock -> block.copy(
                content = transformed,
                confidence = ParseConfidence.SpeculativeTail,
            )

            else -> return document
        }
        return document.copy(blocks = document.blocks.set(index, speculative))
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
                return Candidate(nodeIndex, localIndex, delimiter, sourceStart)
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
        return content.nodes.drop(nodeIndex + 1).all { it.styles == InlineStyleSet() }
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
                    appendNode(
                        SourceRange(node.sourceRange.start, candidate.sourceStart),
                        node.text.substring(0, candidate.localIndex),
                        node,
                    )
                    val suffixStart = candidate.localIndex + candidate.delimiter.length
                    appendNode(
                        SourceRange(
                            candidate.sourceStart + candidate.delimiter.length,
                            node.sourceRange.endExclusive,
                        ),
                        node.text.substring(suffixStart),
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

    private data class Candidate(
        val nodeIndex: Int,
        val localIndex: Int,
        val delimiter: String,
        val sourceStart: Int,
    )
}
