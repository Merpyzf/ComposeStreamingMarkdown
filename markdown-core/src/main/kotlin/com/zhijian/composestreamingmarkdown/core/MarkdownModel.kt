package com.zhijian.composestreamingmarkdown.core

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import java.util.ArrayDeque

@JvmInline
value class BlockId(val value: String) {
    init {
        require(value.isNotBlank()) { "BlockId must not be blank" }
    }

    override fun toString(): String = value
}

@JvmInline
value class MarkdownBlockType(val value: String) {
    init {
        require(value.isNotBlank()) { "MarkdownBlockType must not be blank" }
    }

    companion object {
        val Paragraph = MarkdownBlockType("paragraph")
        val Heading = MarkdownBlockType("heading")
        val List = MarkdownBlockType("list")
        val ListItem = MarkdownBlockType("list_item")
        val BlockQuote = MarkdownBlockType("block_quote")
        val CodeBlock = MarkdownBlockType("code_block")
        val ThematicBreak = MarkdownBlockType("thematic_break")
        val Table = MarkdownBlockType("table")
        val TableRow = MarkdownBlockType("table_row")
        val TableCell = MarkdownBlockType("table_cell")
        val Image = MarkdownBlockType("image")
        val Math = MarkdownBlockType("math")
        val Unsupported = MarkdownBlockType("unsupported")
    }
}

data class SourceRange(
    val start: Int,
    val endExclusive: Int,
) {
    init {
        require(start >= 0) { "start must be non-negative" }
        require(endExclusive >= start) { "endExclusive must not precede start" }
    }

    val length: Int
        get() = endExclusive - start
}

data class RenderedRange(
    val start: Int,
    val endExclusive: Int,
) {
    init {
        require(start >= 0) { "start must be non-negative" }
        require(endExclusive >= start) { "endExclusive must not precede start" }
    }

    val length: Int
        get() = endExclusive - start

    fun clippedTo(end: Int): RenderedRange? {
        val clippedStart = start.coerceAtMost(end)
        val clippedEnd = endExclusive.coerceAtMost(end)
        return if (clippedStart < clippedEnd) RenderedRange(clippedStart, clippedEnd) else null
    }
}

enum class InlineKind {
    Text,
    SoftBreak,
    HardBreak,
    Code,
    Math,
}

enum class MarkdownMathDisplayMode {
    Inline,
    Block,
}

enum class MarkdownMathDelimiter {
    DollarInline,
    DollarBlock,
    Parentheses,
    Brackets,
}

sealed interface InlineEmbeddedContent {
    data class Math(
        val latex: String,
        val expressionSourceRange: SourceRange,
        val delimiter: MarkdownMathDelimiter,
    ) : InlineEmbeddedContent {
        init {
            require(latex.isNotEmpty()) { "Inline math must not be empty" }
        }
    }
}

data class MarkdownLink(
    val destination: String,
    val title: String? = null,
) {
    init {
        require(destination.isNotBlank()) { "Link destination must not be blank" }
    }
}

/** Platform-neutral inline styling. Nested Markdown styles are flattened into one immutable set. */
data class InlineStyleSet(
    val isStrong: Boolean = false,
    val isEmphasis: Boolean = false,
    val isStrikethrough: Boolean = false,
    val isCode: Boolean = false,
    val link: MarkdownLink? = null,
)

enum class ParseConfidence {
    Canonical,
    SpeculativeTail,
}

/** A visible inline run plus its source-to-rendered UTF-16 offset mapping. */
data class MarkdownInline(
    val sourceRange: SourceRange,
    val renderedRange: RenderedRange,
    val text: String,
    val kind: InlineKind = InlineKind.Text,
    val styles: InlineStyleSet = InlineStyleSet(),
    val semanticRange: RenderedRange = renderedRange,
    val semanticText: String = text,
    val embeddedContent: InlineEmbeddedContent? = null,
) {
    init {
        require(text.length == renderedRange.length) {
            "Inline text length must match its rendered UTF-16 range"
        }
        require(semanticText.length == semanticRange.length) {
            "Inline semantic text length must match its semantic UTF-16 range"
        }
        require(kind != InlineKind.Code || styles.isCode) {
            "Code inline nodes must carry the code style"
        }
        require((kind == InlineKind.Math) == (embeddedContent is InlineEmbeddedContent.Math)) {
            "Math inline nodes must carry math embedded content, and only math nodes may carry it"
        }
    }
}

/**
 * Immutable visible inline content. Rendered offsets intentionally use UTF-16, matching both
 * Kotlin String and Compose text APIs. Source and rendered lengths may differ because delimiters
 * and escapes are not visible.
 */
@ConsistentCopyVisibility
data class InlineContent private constructor(
    val nodes: PersistentList<MarkdownInline>,
    val renderedText: String,
    val semanticText: String,
) {
    companion object {
        fun of(nodes: Iterable<MarkdownInline>): InlineContent {
            val immutableNodes = nodes.toPersistentList()
            var expectedStart = 0
            var expectedSemanticStart = 0
            var semanticsMatchLayout = true
            val text = buildString {
                immutableNodes.forEach { node ->
                    require(node.renderedRange.start == expectedStart) {
                        "Inline rendered ranges must be contiguous and start at zero"
                    }
                    append(node.text)
                    expectedStart = node.renderedRange.endExclusive
                    if (
                        node.semanticRange != node.renderedRange ||
                        node.semanticText != node.text
                    ) {
                        semanticsMatchLayout = false
                    }
                }
            }
            val semantics = if (semanticsMatchLayout) {
                text
            } else {
                buildString {
                    immutableNodes.forEach { node ->
                        require(node.semanticRange.start == expectedSemanticStart) {
                            "Inline semantic ranges must be contiguous and start at zero"
                        }
                        append(node.semanticText)
                        expectedSemanticStart = node.semanticRange.endExclusive
                    }
                }
            }
            return InlineContent(immutableNodes, text, semantics)
        }

        fun plain(
            text: String,
            sourceStart: Int = 0,
            styles: InlineStyleSet = InlineStyleSet(),
            kind: InlineKind = InlineKind.Text,
        ): InlineContent {
            if (text.isEmpty()) return InlineContent(persistentListOf(), "", "")
            return of(
                listOf(
                    MarkdownInline(
                        sourceRange = SourceRange(sourceStart, sourceStart + text.length),
                        renderedRange = RenderedRange(0, text.length),
                        text = text,
                        kind = kind,
                        styles = styles,
                    ),
                ),
            )
        }
    }
}

sealed interface MarkdownBlock {
    val id: BlockId
    val type: MarkdownBlockType
    val sourceRange: SourceRange
    val contentVersion: Long
    val renderedText: String
    val semanticText: String
        get() = renderedText
    val supportsRangeReveal: Boolean
    val supportsBlockEnter: Boolean
        get() = supportsRangeReveal
    val confidence: ParseConfidence
    val childBlocks: PersistentList<MarkdownBlock>
        get() = persistentListOf()

    fun withContentVersion(contentVersion: Long): MarkdownBlock

    fun withChildBlocks(childBlocks: PersistentList<MarkdownBlock>): MarkdownBlock {
        require(childBlocks.isEmpty()) { "${type.value} cannot contain child blocks" }
        return this
    }
}

sealed interface InlineTextBlock : MarkdownBlock {
    val content: InlineContent
}

data class ParagraphBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    override val content: InlineContent,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : InlineTextBlock {
    override val type: MarkdownBlockType = MarkdownBlockType.Paragraph
    override val renderedText: String = content.renderedText
    override val semanticText: String = content.semanticText
    override val supportsRangeReveal: Boolean = true

    override fun withContentVersion(contentVersion: Long): ParagraphBlock =
        copy(contentVersion = contentVersion)
}

data class HeadingBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val level: Int,
    override val content: InlineContent,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : InlineTextBlock {
    init {
        require(level in 1..6) { "Heading level must be in 1..6" }
    }

    override val type: MarkdownBlockType = MarkdownBlockType.Heading
    override val renderedText: String = content.renderedText
    override val semanticText: String = content.semanticText
    override val supportsRangeReveal: Boolean = true

    override fun withContentVersion(contentVersion: Long): HeadingBlock =
        copy(contentVersion = contentVersion)
}

enum class MarkdownListKind {
    Ordered,
    Unordered,
}

enum class TaskListState {
    NotTask,
    Unchecked,
    Checked,
}

data class ListBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val listKind: MarkdownListKind,
    val startNumber: Int = 1,
    val items: PersistentList<ListItemBlock>,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    init {
        require(startNumber >= 0) { "Ordered list start number must be non-negative" }
    }

    override val type: MarkdownBlockType = MarkdownBlockType.List
    override val renderedText: String
        get() = items.joinToString("\n") { it.renderedText }
    override val semanticText: String
        get() = items.joinToString("\n") { it.semanticText }
    override val supportsRangeReveal: Boolean = false
    override val childBlocks: PersistentList<MarkdownBlock>
        get() = items

    override fun withContentVersion(contentVersion: Long): ListBlock =
        copy(contentVersion = contentVersion)

    override fun withChildBlocks(childBlocks: PersistentList<MarkdownBlock>): ListBlock = copy(
        items = childBlocks.map { child ->
            require(child is ListItemBlock) { "ListBlock children must be ListItemBlock" }
            child
        }.toPersistentList(),
    )
}

data class ListItemBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    /** Original source marker retained as parser metadata; renderers must derive visual markers. */
    val sourceMarker: String,
    val taskState: TaskListState = TaskListState.NotTask,
    override val childBlocks: PersistentList<MarkdownBlock>,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    init {
        require(sourceMarker.isNotBlank()) { "List source marker must not be blank" }
    }

    override val type: MarkdownBlockType = MarkdownBlockType.ListItem
    override val renderedText: String
        get() = childBlocks.joinToString("\n") { it.renderedText }
    override val semanticText: String
        get() = childBlocks.joinToString("\n") { it.semanticText }
    override val supportsRangeReveal: Boolean = false

    override fun withContentVersion(contentVersion: Long): ListItemBlock =
        copy(contentVersion = contentVersion)

    override fun withChildBlocks(childBlocks: PersistentList<MarkdownBlock>): ListItemBlock =
        copy(childBlocks = childBlocks)
}

data class BlockQuoteBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    override val childBlocks: PersistentList<MarkdownBlock>,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    override val type: MarkdownBlockType = MarkdownBlockType.BlockQuote
    override val renderedText: String
        get() = childBlocks.joinToString("\n") { it.renderedText }
    override val semanticText: String
        get() = childBlocks.joinToString("\n") { it.semanticText }
    override val supportsRangeReveal: Boolean = false

    override fun withContentVersion(contentVersion: Long): BlockQuoteBlock =
        copy(contentVersion = contentVersion)

    override fun withChildBlocks(childBlocks: PersistentList<MarkdownBlock>): BlockQuoteBlock =
        copy(childBlocks = childBlocks)
}

data class CodeBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val codeSourceRange: SourceRange,
    val code: String,
    val language: String? = null,
    val isFenced: Boolean = true,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    init {
        require(codeSourceRange.start >= sourceRange.start) {
            "Code source range must start inside the block"
        }
        require(codeSourceRange.endExclusive <= sourceRange.endExclusive) {
            "Code source range must end inside the block"
        }
    }

    override val type: MarkdownBlockType = MarkdownBlockType.CodeBlock
    override val renderedText: String = code
    override val supportsRangeReveal: Boolean = true

    override fun withContentVersion(contentVersion: Long): CodeBlock =
        copy(contentVersion = contentVersion)
}

enum class MarkdownTableAlignment {
    Unspecified,
    Left,
    Center,
    Right,
}

data class TableBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val alignments: PersistentList<MarkdownTableAlignment>,
    val rows: PersistentList<TableRowBlock>,
    val sourceMarkdown: String,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    init {
        require(rows.isNotEmpty()) { "A table must contain at least one row" }
        require(rows.first().isHeader) { "The first table row must be the header" }
        require(alignments.isNotEmpty()) { "A table must contain at least one column" }
        require(rows.all { it.cells.size == alignments.size }) {
            "Every table row must match the table column count"
        }
        require(sourceMarkdown.isNotEmpty()) { "Table source must not be empty" }
    }

    val columnCount: Int
        get() = alignments.size

    val cellCount: Int
        get() = rows.sumOf { it.cells.size }

    override val type: MarkdownBlockType = MarkdownBlockType.Table
    override val renderedText: String
        get() = rows.joinToString("\n") { it.renderedText }
    override val semanticText: String
        get() = rows.joinToString("\n") { it.semanticText }
    override val supportsRangeReveal: Boolean = false
    override val childBlocks: PersistentList<MarkdownBlock>
        get() = rows

    override fun withContentVersion(contentVersion: Long): TableBlock =
        copy(contentVersion = contentVersion)

    override fun withChildBlocks(childBlocks: PersistentList<MarkdownBlock>): TableBlock = copy(
        rows = childBlocks.map { child ->
            require(child is TableRowBlock) { "TableBlock children must be TableRowBlock" }
            child
        }.toPersistentList(),
    )
}

data class TableRowBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val isHeader: Boolean,
    val cells: PersistentList<TableCellBlock>,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    init {
        require(cells.isNotEmpty()) { "A table row must contain at least one cell" }
    }

    override val type: MarkdownBlockType = MarkdownBlockType.TableRow
    override val renderedText: String
        get() = cells.joinToString("\t") { it.renderedText }
    override val semanticText: String
        get() = cells.joinToString("\t") { it.semanticText }
    override val supportsRangeReveal: Boolean = false
    override val childBlocks: PersistentList<MarkdownBlock>
        get() = cells

    override fun withContentVersion(contentVersion: Long): TableRowBlock =
        copy(contentVersion = contentVersion)

    override fun withChildBlocks(childBlocks: PersistentList<MarkdownBlock>): TableRowBlock = copy(
        cells = childBlocks.map { child ->
            require(child is TableCellBlock) { "TableRowBlock children must be TableCellBlock" }
            child
        }.toPersistentList(),
    )
}

data class TableCellBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    override val content: InlineContent,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : InlineTextBlock {
    override val type: MarkdownBlockType = MarkdownBlockType.TableCell
    override val renderedText: String = content.renderedText
    override val semanticText: String = content.semanticText
    override val supportsRangeReveal: Boolean = true

    override fun withContentVersion(contentVersion: Long): TableCellBlock =
        copy(contentVersion = contentVersion)
}

data class MarkdownImage(
    val destination: String,
    val altText: String,
    val title: String? = null,
) {
    init {
        require(destination.isNotBlank()) { "Image destination must not be blank" }
    }
}

data class ImageBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val image: MarkdownImage,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    override val type: MarkdownBlockType = MarkdownBlockType.Image
    override val renderedText: String = image.altText.ifBlank { image.destination }
    override val semanticText: String = renderedText
    override val supportsRangeReveal: Boolean = false
    override val supportsBlockEnter: Boolean = true

    override fun withContentVersion(contentVersion: Long): ImageBlock =
        copy(contentVersion = contentVersion)
}

data class MathBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val expressionSourceRange: SourceRange,
    val latex: String,
    val delimiter: MarkdownMathDelimiter,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    init {
        require(latex.isNotEmpty()) { "Block math must not be empty" }
        require(expressionSourceRange.start >= sourceRange.start) {
            "Math expression must start inside the block"
        }
        require(expressionSourceRange.endExclusive <= sourceRange.endExclusive) {
            "Math expression must end inside the block"
        }
        require(
            delimiter == MarkdownMathDelimiter.DollarBlock ||
                delimiter == MarkdownMathDelimiter.Brackets,
        ) { "MathBlock requires a block delimiter" }
    }

    override val type: MarkdownBlockType = MarkdownBlockType.Math
    override val renderedText: String = latex
    override val semanticText: String = latex
    override val supportsRangeReveal: Boolean = false
    override val supportsBlockEnter: Boolean = true

    override fun withContentVersion(contentVersion: Long): MathBlock =
        copy(contentVersion = contentVersion)
}

data class ThematicBreakBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    override val type: MarkdownBlockType = MarkdownBlockType.ThematicBreak
    override val renderedText: String = ""
    override val supportsRangeReveal: Boolean = false
    override val supportsBlockEnter: Boolean = true

    override fun withContentVersion(contentVersion: Long): ThematicBreakBlock =
        copy(contentVersion = contentVersion)
}

/** Readable fallback that never exposes a third-party parser AST. */
data class UnsupportedBlock(
    override val id: BlockId,
    override val sourceRange: SourceRange,
    val fallbackText: String,
    val syntaxName: String,
    override val confidence: ParseConfidence = ParseConfidence.Canonical,
    override val contentVersion: Long = 0,
) : MarkdownBlock {
    override val type: MarkdownBlockType = MarkdownBlockType.Unsupported
    override val renderedText: String = fallbackText
    override val supportsRangeReveal: Boolean = false

    override fun withContentVersion(contentVersion: Long): UnsupportedBlock =
        copy(contentVersion = contentVersion)
}

data class MarkdownDocument(
    val blocks: PersistentList<MarkdownBlock>,
    val sourceLength: Int,
) {
    internal val index: MarkdownDocumentIndex = MarkdownDocumentIndex.build(blocks)

    init {
        require(sourceLength >= 0) { "sourceLength must be non-negative" }
        require(index.blockIds.size == index.blocksInDocumentOrder.size) {
            "Block IDs must be unique inside a document"
        }
        require(index.blocksInDocumentOrder.all { it.sourceRange.endExclusive <= sourceLength }) {
            "Block source ranges must be inside the canonical source"
        }
    }

    fun allBlocks(): Sequence<MarkdownBlock> = index.blocksInDocumentOrder.asSequence()

    companion object {
        val Empty = MarkdownDocument(persistentListOf(), 0)

        fun of(blocks: Iterable<MarkdownBlock>, sourceLength: Int): MarkdownDocument =
            MarkdownDocument(blocks.toPersistentList(), sourceLength)
    }
}

fun MarkdownBlock.depthFirst(): Sequence<MarkdownBlock> = sequence {
    val stack = ArrayDeque<MarkdownBlock>()
    stack.addLast(this@depthFirst)
    while (stack.isNotEmpty()) {
        val block = stack.removeLast()
        yield(block)
        for (index in block.childBlocks.indices.reversed()) {
            stack.addLast(block.childBlocks[index])
        }
    }
}
