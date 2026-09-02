package com.zhijian.composestreamingmarkdown.core

import java.text.BreakIterator
import java.util.Locale
import kotlinx.collections.immutable.toPersistentList

sealed interface BlockChange {
    val blockId: BlockId

    data class Inserted(val current: MarkdownBlock) : BlockChange {
        override val blockId: BlockId = current.id
    }

    data class AppendedText(
        val previous: MarkdownBlock,
        val current: MarkdownBlock,
        val appendedRange: RenderedRange,
    ) : BlockChange {
        override val blockId: BlockId = current.id
    }

    data class Replaced(
        val previous: MarkdownBlock,
        val current: MarkdownBlock,
        val reason: ReplacementReason,
    ) : BlockChange {
        override val blockId: BlockId = current.id
    }

    data class Removed(val previous: MarkdownBlock) : BlockChange {
        override val blockId: BlockId = previous.id
    }

    data class Unchanged(val block: MarkdownBlock) : BlockChange {
        override val blockId: BlockId = block.id
    }
}

enum class ReplacementReason {
    DifferentType,
    Shortened,
    NonPrefixText,
    PrefixStructureChanged,
    BlockMetadataChanged,
    ContainerStructureChanged,
}

data class DocumentDiff(
    val previous: MarkdownDocument,
    val parsed: MarkdownDocument,
    val document: MarkdownDocument,
    val changes: List<BlockChange>,
)

/**
 * Versions a recursive parser result and classifies visible leaf changes. Container nodes retain
 * their version while only descendants change, so list and quote chrome stay stable during a tail
 * append.
 */
class DocumentDiffer(
    private val locale: Locale = Locale.getDefault(),
) {
    fun diff(previous: MarkdownDocument, parsed: MarkdownDocument): DocumentDiff {
        val previousBlocks = previous.index.blocksInDocumentOrder
        val seenIds = HashSet<BlockId>()
        val changes = ArrayList<BlockChange>(
            maxOf(previousBlocks.size, parsed.index.blockCount),
        )

        fun versionTree(candidate: MarkdownBlock): MarkdownBlock {
            seenIds += candidate.id
            val versionedChildren = candidate.childBlocks.map(::versionTree).toPersistentList()
            val candidateWithChildren = candidate.withChildBlocks(versionedChildren)
            val old = previous.index.block(candidate.id)
            return if (old == null) {
                val inserted = candidateWithChildren.withContentVersion(0)
                changes += BlockChange.Inserted(inserted)
                inserted
            } else if (isContainer(old) || isContainer(candidateWithChildren)) {
                classifyContainer(old, candidateWithChildren, changes)
            } else {
                classifyLeaf(old, candidateWithChildren, changes)
            }
        }

        val versionedBlocks = parsed.blocks.map(::versionTree).toPersistentList()
        previousBlocks.forEach { old ->
            if (old.id !in seenIds) changes += BlockChange.Removed(old)
        }

        val document = MarkdownDocument(
            blocks = versionedBlocks,
            sourceLength = parsed.sourceLength,
        )
        return DocumentDiff(previous, parsed, document, changes)
    }

    private fun classifyContainer(
        previous: MarkdownBlock,
        candidate: MarkdownBlock,
        changes: MutableList<BlockChange>,
    ): MarkdownBlock {
        if (previous.type != candidate.type) {
            return replaced(previous, candidate, ReplacementReason.DifferentType, changes)
        }
        if (!sameContainerStructure(previous, candidate)) {
            return replaced(
                previous,
                candidate,
                ReplacementReason.ContainerStructureChanged,
                changes,
            )
        }

        val unchanged = if (samePayload(previous, candidate)) {
            previous
        } else {
            candidate.withContentVersion(previous.contentVersion)
        }
        changes += BlockChange.Unchanged(unchanged)
        return unchanged
    }

    private fun classifyLeaf(
        previous: MarkdownBlock,
        candidate: MarkdownBlock,
        changes: MutableList<BlockChange>,
    ): MarkdownBlock {
        if (previous.type != candidate.type) {
            return replaced(previous, candidate, ReplacementReason.DifferentType, changes)
        }
        if (!sameLeafMetadata(previous, candidate)) {
            return replaced(previous, candidate, ReplacementReason.BlockMetadataChanged, changes)
        }

        if (
            previous.renderedText == candidate.renderedText &&
            prefixStructureCompatible(previous, candidate, previous.renderedText.length)
        ) {
            val unchanged = if (samePayload(previous, candidate)) {
                previous
            } else {
                candidate.withContentVersion(previous.contentVersion)
            }
            changes += BlockChange.Unchanged(unchanged)
            return unchanged
        }

        val oldLength = previous.renderedText.length
        val newText = candidate.renderedText
        if (newText.length < oldLength) {
            return replaced(previous, candidate, ReplacementReason.Shortened, changes)
        }
        if (!newText.startsWith(previous.renderedText) || newText.length == oldLength) {
            return replaced(previous, candidate, ReplacementReason.NonPrefixText, changes)
        }
        if (!isCharacterBoundary(newText, oldLength)) {
            return replaced(previous, candidate, ReplacementReason.NonPrefixText, changes)
        }
        if (
            !previous.supportsRangeReveal ||
            !candidate.supportsRangeReveal ||
            !prefixStructureCompatible(previous, candidate, oldLength)
        ) {
            return replaced(
                previous,
                candidate,
                ReplacementReason.PrefixStructureChanged,
                changes,
            )
        }

        val current = candidate.withContentVersion(previous.contentVersion + 1)
        changes += BlockChange.AppendedText(
            previous = previous,
            current = current,
            appendedRange = RenderedRange(oldLength, newText.length),
        )
        return current
    }

    private fun replaced(
        previous: MarkdownBlock,
        candidate: MarkdownBlock,
        reason: ReplacementReason,
        changes: MutableList<BlockChange>,
    ): MarkdownBlock {
        val current = candidate.withContentVersion(previous.contentVersion + 1)
        changes += BlockChange.Replaced(previous, current, reason)
        return current
    }

    private fun isCharacterBoundary(text: String, offset: Int): Boolean =
        BreakIterator.getCharacterInstance(locale).run {
            setText(text)
            isBoundary(offset)
        }

    private fun isContainer(block: MarkdownBlock): Boolean = when (block) {
        is ListBlock,
        is ListItemBlock,
        is BlockQuoteBlock,
        is TableBlock,
        is TableRowBlock,
        -> true

        else -> false
    }

    private fun sameContainerStructure(previous: MarkdownBlock, candidate: MarkdownBlock): Boolean =
        when {
            previous is ListBlock && candidate is ListBlock ->
                previous.listKind == candidate.listKind &&
                    previous.startNumber == candidate.startNumber &&
                    candidate.items.map { it.id }.startsWithIds(previous.items.map { it.id })

            previous is ListItemBlock && candidate is ListItemBlock ->
                previous.taskState == candidate.taskState &&
                    candidate.childBlocks.map { it.id }
                        .startsWithIds(previous.childBlocks.map { it.id })

            previous is BlockQuoteBlock && candidate is BlockQuoteBlock ->
                candidate.childBlocks.map { it.id }
                    .startsWithIds(previous.childBlocks.map { it.id })

            previous is TableBlock && candidate is TableBlock ->
                previous.alignments == candidate.alignments &&
                    candidate.rows.map { it.id }.startsWithIds(previous.rows.map { it.id })

            previous is TableRowBlock && candidate is TableRowBlock ->
                previous.isHeader == candidate.isHeader &&
                    previous.cells.map { it.id } == candidate.cells.map { it.id }

            else -> false
        }

    private fun sameLeafMetadata(previous: MarkdownBlock, candidate: MarkdownBlock): Boolean =
        when {
            previous is ParagraphBlock && candidate is ParagraphBlock -> true
            previous is HeadingBlock && candidate is HeadingBlock -> previous.level == candidate.level
            previous is CodeBlock && candidate is CodeBlock ->
                previous.language == candidate.language && previous.isFenced == candidate.isFenced
            previous is ThematicBreakBlock && candidate is ThematicBreakBlock -> true
            previous is TableCellBlock && candidate is TableCellBlock -> true
            previous is ImageBlock && candidate is ImageBlock -> previous.image == candidate.image
            previous is MathBlock && candidate is MathBlock ->
                previous.delimiter == candidate.delimiter &&
                    previous.expressionSourceRange == candidate.expressionSourceRange
            previous is UnsupportedBlock && candidate is UnsupportedBlock ->
                previous.syntaxName == candidate.syntaxName
            else -> false
        }

    private fun samePayload(previous: MarkdownBlock, candidate: MarkdownBlock): Boolean = when {
        previous is ParagraphBlock && candidate is ParagraphBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.content == candidate.content &&
                previous.confidence == candidate.confidence

        previous is HeadingBlock && candidate is HeadingBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.level == candidate.level &&
                previous.content == candidate.content &&
                previous.confidence == candidate.confidence

        previous is CodeBlock && candidate is CodeBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.codeSourceRange == candidate.codeSourceRange &&
                previous.code == candidate.code &&
                previous.language == candidate.language &&
                previous.isFenced == candidate.isFenced &&
                previous.confidence == candidate.confidence

        previous is ThematicBreakBlock && candidate is ThematicBreakBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.confidence == candidate.confidence

        previous is TableCellBlock && candidate is TableCellBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.content == candidate.content &&
                previous.confidence == candidate.confidence

        previous is ImageBlock && candidate is ImageBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.image == candidate.image &&
                previous.confidence == candidate.confidence

        previous is MathBlock && candidate is MathBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.expressionSourceRange == candidate.expressionSourceRange &&
                previous.latex == candidate.latex &&
                previous.delimiter == candidate.delimiter &&
                previous.confidence == candidate.confidence

        previous is UnsupportedBlock && candidate is UnsupportedBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.fallbackText == candidate.fallbackText &&
                previous.syntaxName == candidate.syntaxName &&
                previous.confidence == candidate.confidence

        previous is ListBlock && candidate is ListBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.listKind == candidate.listKind &&
                previous.startNumber == candidate.startNumber &&
                previous.confidence == candidate.confidence &&
                sameChildReferences(previous.childBlocks, candidate.childBlocks)

        previous is ListItemBlock && candidate is ListItemBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.sourceMarker == candidate.sourceMarker &&
                previous.taskState == candidate.taskState &&
                previous.confidence == candidate.confidence &&
                sameChildReferences(previous.childBlocks, candidate.childBlocks)

        previous is BlockQuoteBlock && candidate is BlockQuoteBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.confidence == candidate.confidence &&
                sameChildReferences(previous.childBlocks, candidate.childBlocks)

        previous is TableBlock && candidate is TableBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.alignments == candidate.alignments &&
                previous.sourceMarkdown == candidate.sourceMarkdown &&
                previous.confidence == candidate.confidence &&
                sameChildReferences(previous.childBlocks, candidate.childBlocks)

        previous is TableRowBlock && candidate is TableRowBlock ->
            previous.id == candidate.id &&
                previous.sourceRange == candidate.sourceRange &&
                previous.isHeader == candidate.isHeader &&
                previous.confidence == candidate.confidence &&
                sameChildReferences(previous.childBlocks, candidate.childBlocks)

        else -> false
    }

    private fun sameChildReferences(
        previous: List<MarkdownBlock>,
        candidate: List<MarkdownBlock>,
    ): Boolean = previous.size == candidate.size &&
        previous.indices.all { previous[it] === candidate[it] }

    private fun prefixStructureCompatible(
        previous: MarkdownBlock,
        current: MarkdownBlock,
        renderedPrefixLength: Int,
    ): Boolean {
        if (previous !is InlineTextBlock || current !is InlineTextBlock) return true
        return normalizedStyleRuns(previous.content, renderedPrefixLength) ==
            normalizedStyleRuns(current.content, renderedPrefixLength)
    }

    private fun normalizedStyleRuns(
        content: InlineContent,
        endExclusive: Int,
    ): List<StyleRun> {
        val result = mutableListOf<StyleRun>()
        content.nodes.forEach { node ->
            val clipped = node.renderedRange.clippedTo(endExclusive) ?: return@forEach
            val last = result.lastOrNull()
            if (
                last != null &&
                last.endExclusive == clipped.start &&
                last.kind == node.kind &&
                last.styles == node.styles &&
                last.embeddedContent == node.embeddedContent
            ) {
                result[result.lastIndex] = last.copy(endExclusive = clipped.endExclusive)
            } else {
                result += StyleRun(
                    start = clipped.start,
                    endExclusive = clipped.endExclusive,
                    kind = node.kind,
                    styles = node.styles,
                    embeddedContent = node.embeddedContent,
                )
            }
        }
        return result
    }

    private data class StyleRun(
        val start: Int,
        val endExclusive: Int,
        val kind: InlineKind,
        val styles: InlineStyleSet,
        val embeddedContent: InlineEmbeddedContent?,
    )
}

private fun <T> List<T>.startsWithIds(prefix: List<T>): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
