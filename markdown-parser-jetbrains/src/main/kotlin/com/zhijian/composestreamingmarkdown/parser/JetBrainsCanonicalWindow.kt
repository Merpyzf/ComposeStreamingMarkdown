package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import com.zhijian.composestreamingmarkdown.core.ThematicBreakBlock
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import kotlinx.collections.immutable.toPersistentList

/**
 * Re-bases a canonical parse of a source suffix without reparsing the already confirmed prefix.
 * Rendered and semantic offsets stay local to their text leaf; only canonical source coordinates
 * and deterministic block paths move into the full document coordinate space.
 */
internal fun MarkdownDocument.rebaseCanonicalWindow(
    sourceOffset: Int,
    fullSourceLength: Int,
): MarkdownDocument {
    require(sourceOffset >= 0) { "sourceOffset must be non-negative" }
    require(sourceLength + sourceOffset == fullSourceLength) {
        "Canonical window must cover the complete suffix"
    }
    return MarkdownDocument.of(
        blocks.map { block -> block.rebaseCanonicalWindow(sourceOffset) },
        fullSourceLength,
    )
}

/** Returns null when the requested boundary cuts through an existing root block. */
internal fun MarkdownDocument.replaceCanonicalTail(
    canonicalWindow: MarkdownDocument,
    windowStart: Int,
    fullSourceLength: Int,
): MarkdownDocument? {
    if (sourceLength != fullSourceLength || windowStart !in 0..fullSourceLength) return null
    if (
        blocks.any { block ->
            block.sourceRange.start < windowStart &&
                block.sourceRange.endExclusive > windowStart
        }
    ) {
        return null
    }
    val prefix = blocks.filter { block -> block.sourceRange.endExclusive <= windowStart }
    val rebased = runCatching {
        canonicalWindow.rebaseCanonicalWindow(windowStart, fullSourceLength)
    }.getOrNull() ?: return null
    if (rebased.blocks.any { it.sourceRange.start < windowStart }) return null
    return runCatching {
        MarkdownDocument.of(prefix + rebased.blocks, fullSourceLength)
    }.getOrNull()
}

private fun MarkdownBlock.rebaseCanonicalWindow(sourceOffset: Int): MarkdownBlock = when (this) {
    is ParagraphBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        content = content.shifted(sourceOffset),
    )

    is HeadingBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        content = content.shifted(sourceOffset),
    )

    is ListBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        items = items.map { item ->
            item.rebaseCanonicalWindow(sourceOffset) as ListItemBlock
        }.toPersistentList(),
    )

    is ListItemBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        childBlocks = childBlocks.map { child ->
            child.rebaseCanonicalWindow(sourceOffset)
        }.toPersistentList(),
    )

    is BlockQuoteBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        childBlocks = childBlocks.map { child ->
            child.rebaseCanonicalWindow(sourceOffset)
        }.toPersistentList(),
    )

    is CodeBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        codeSourceRange = codeSourceRange.shifted(sourceOffset),
    )

    is TableBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        rows = rows.map { row ->
            row.rebaseCanonicalWindow(sourceOffset) as TableRowBlock
        }.toPersistentList(),
    )

    is TableRowBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        cells = cells.map { cell ->
            cell.rebaseCanonicalWindow(sourceOffset) as TableCellBlock
        }.toPersistentList(),
    )

    is TableCellBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        content = content.shifted(sourceOffset),
    )

    is ImageBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
    )

    is MathBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
        expressionSourceRange = expressionSourceRange.shifted(sourceOffset),
    )

    is ThematicBreakBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
    )

    is UnsupportedBlock -> copy(
        id = id.rebased(sourceOffset),
        sourceRange = sourceRange.shifted(sourceOffset),
    )
}

private fun InlineContent.shifted(sourceOffset: Int): InlineContent = InlineContent.of(
    nodes.map { node ->
        node.copy(
            sourceRange = node.sourceRange.shifted(sourceOffset),
            embeddedContent = when (val embedded = node.embeddedContent) {
                is InlineEmbeddedContent.Math -> embedded.copy(
                    expressionSourceRange = embedded.expressionSourceRange.shifted(sourceOffset),
                )

                null -> null
            },
        )
    },
)

private fun SourceRange.shifted(sourceOffset: Int): SourceRange = SourceRange(
    start = start + sourceOffset,
    endExclusive = endExclusive + sourceOffset,
)

private fun BlockId.rebased(sourceOffset: Int): BlockId {
    if (sourceOffset == 0 || !value.startsWith("b/")) return this
    return BlockId(
        BLOCK_PATH_SEGMENT.replace(value) { match ->
            "/${match.groupValues[1].toInt() + sourceOffset}:${match.groupValues[2]}"
        },
    )
}

private val BLOCK_PATH_SEGMENT = Regex("/(\\d+):(\\d+)")
