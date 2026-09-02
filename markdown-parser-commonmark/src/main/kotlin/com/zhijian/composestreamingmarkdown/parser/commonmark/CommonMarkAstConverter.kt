package com.zhijian.composestreamingmarkdown.parser.commonmark

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.MarkdownLimitKind
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFeatures
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.TaskListState
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import com.zhijian.composestreamingmarkdown.core.ThematicBreakBlock
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSafetyPolicy
import com.zhijian.composestreamingmarkdown.parser.extensions.MarkdownMathScanResult
import com.zhijian.composestreamingmarkdown.parser.extensions.trimTableCellContent
import com.zhijian.composestreamingmarkdown.parser.extensions.normalizeInlineMath
import com.zhijian.composestreamingmarkdown.parser.extensions.standaloneBlockSpan
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import java.util.ArrayDeque
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.tables.TableBlock as CommonMarkTableBlock
import org.commonmark.ext.gfm.tables.TableCell as CommonMarkTableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow as CommonMarkTableRow
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak

internal class CommonMarkAstConverter {
    private val stableBlockCache = mutableMapOf<BlockId, CachedBlock>()
    private val seenBlockIds = mutableSetOf<BlockId>()
    private var features: MarkdownParseFeatures = MarkdownParseFeatures()
    private var limits: MarkdownParseLimits = MarkdownParseLimits()
    private var math: MarkdownMathScanResult = MarkdownMathScanResult("", emptyList(), emptyList())
    private var safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy()
    private var imageCount: Int = 0

    fun convert(
        source: String,
        root: Node,
        features: MarkdownParseFeatures,
        limits: MarkdownParseLimits,
        math: MarkdownMathScanResult,
        safetyPolicy: StreamingMarkdownSafetyPolicy,
    ): MarkdownDocument {
        this.features = features
        this.limits = limits
        this.math = math
        this.safetyPolicy = safetyPolicy
        imageCount = 0
        seenBlockIds.clear()
        val children = root.children().filter(::isRenderableBlock)
        val ordinals = mutableMapOf<Int, Int>()
        val blocks = children.map { node ->
            val start = node.sourceRange(source.length).start
            val ordinal = ordinals.getOrDefault(start, 0)
            ordinals[start] = ordinal + 1
            convertBlock(source, node, ROOT_PATH, ordinal, depth = 1)
        }.toList()
        stableBlockCache.keys.retainAll(seenBlockIds)
        return MarkdownDocument.of(blocks, source.length)
    }

    private fun convertBlock(
        source: String,
        node: Node,
        parentPath: String,
        ordinal: Int,
        depth: Int,
    ): MarkdownBlock {
        val range = node.sourceRange(source.length)
        val path = "$parentPath/${range.start}:$ordinal"
        val id = BlockId(path)
        seenBlockIds += id
        if (depth > safetyPolicy.maxContainerDepth) {
            return safetyUnsupported(
                source,
                id,
                range,
                MarkdownLimitKind.ContainerDepth,
            )
        }
        stableBlockCache[id]?.takeIf { cached ->
            cached.range == range &&
                source.regionMatches(
                    thisOffset = range.start,
                    other = cached.source,
                    otherOffset = 0,
                    length = cached.source.length,
                )
        }?.let {
            if (it.block is ImageBlock) {
                try {
                    registerImage()
                } catch (violation: NodeSafetyLimitExceeded) {
                    return safetyUnsupported(source, id, range, violation.kind)
                }
            }
            return it.block
        }

        return try {

        if (math.rejectedRanges.isNotEmpty() && math.rejectedRanges.any { it.overlaps(range) }) {
            return UnsupportedBlock(
                id = id,
                sourceRange = range,
                fallbackText = source.slice(range),
                syntaxName = "math_limit_exceeded",
            )
        }
        if (math.spans.isNotEmpty()) {
            math.standaloneBlockSpan(source, range)?.let { span ->
                return MathBlock(
                    id = id,
                    sourceRange = range,
                    expressionSourceRange = span.expressionRange,
                    latex = source.slice(span.expressionRange),
                    delimiter = span.delimiter,
                )
            }
        }
        if (features.blockImages && node is Paragraph) {
            standaloneImage(node, id, range)?.let { return it }
        }

        val converted = when (node) {
            is Paragraph -> ParagraphBlock(id, range, inlineContent(source, node))
            is Heading -> HeadingBlock(id, range, node.level, inlineContent(source, node))
            is BulletList -> {
                ensureDepth(depth + 2)
                convertList(source, node, id, path, MarkdownListKind.Unordered, depth)
            }
            is OrderedList -> {
                ensureDepth(depth + 2)
                convertList(source, node, id, path, MarkdownListKind.Ordered, depth)
            }
            is BlockQuote -> BlockQuoteBlock(
                id = id,
                sourceRange = range,
                childBlocks = convertChildBlocks(source, node, path, depth + 1),
            )

            is FencedCodeBlock -> convertFencedCode(source, node, id, range)
            is IndentedCodeBlock -> {
                val code = node.literal.removeSingleTerminalLineBreak()
                if (code.length > safetyPolicy.maxCodeBlockUtf16Units) {
                    safetyUnsupported(
                        source,
                        id,
                        range,
                        MarkdownLimitKind.CodeBlockUtf16Units,
                    )
                } else {
                    CodeBlock(
                        id = id,
                        sourceRange = range,
                        codeSourceRange = range,
                        code = code,
                        language = null,
                        isFenced = false,
                    )
                }
            }

            is ThematicBreak -> ThematicBreakBlock(id, range)
            is CommonMarkTableBlock -> {
                ensureDepth(depth + 2)
                convertTable(source, node, id, path)
            }
            else -> UnsupportedBlock(
                id = id,
                sourceRange = range,
                fallbackText = source.slice(range),
                syntaxName = node.javaClass.simpleName,
            )
        }
        if (range.endExclusive < source.length) {
            stableBlockCache[id] = CachedBlock(
                range = range,
                source = source.substring(range.start, range.endExclusive),
                block = converted,
            )
        } else {
            stableBlockCache.remove(id)
        }
        converted
        } catch (violation: NodeSafetyLimitExceeded) {
            stableBlockCache.remove(id)
            safetyUnsupported(source, id, range, violation.kind)
        }
    }

    private fun standaloneImage(
        paragraph: Paragraph,
        id: BlockId,
        range: SourceRange,
    ): ImageBlock? {
        val child = paragraph.children().singleOrNull() as? Image ?: return null
        val alt = buildString {
            child.depthFirst().filterIsInstance<Text>().forEach { append(it.literal) }
        }
        return child.destination.takeIf(String::isNotBlank)?.let { destination ->
            ensureLinkDestination(destination)
            registerImage()
            ImageBlock(
                id = id,
                sourceRange = range,
                image = MarkdownImage(destination, alt, child.title),
            )
        }
    }

    private fun convertTable(
        source: String,
        node: CommonMarkTableBlock,
        id: BlockId,
        path: String,
    ): MarkdownBlock {
        val rowNodes = node.depthFirst().filterIsInstance<CommonMarkTableRow>().toList()
        val headerNode = node.depthFirst().filterIsInstance<TableHead>().firstOrNull()
            ?.children()?.filterIsInstance<CommonMarkTableRow>()?.firstOrNull()
            ?: rowNodes.firstOrNull()
            ?: return unsupportedTable(source, node, id)
        val columnCount = headerNode.children().filterIsInstance<CommonMarkTableCell>().count()
        val totalCells = rowNodes.sumOf { row ->
            row.children().filterIsInstance<CommonMarkTableCell>().count()
        }
        if (
            columnCount == 0 ||
            columnCount > limits.maxTableColumns ||
            totalCells > limits.maxTableCells ||
            rowNodes.any {
                it.children().filterIsInstance<CommonMarkTableCell>().count() != columnCount
            }
        ) {
            return unsupportedTable(source, node, id)
        }
        val headerCells = headerNode.children().filterIsInstance<CommonMarkTableCell>().toList()
        val alignments = headerCells.map { it.alignment.toCoreAlignment() }.toPersistentList()
        val rows = rowNodes.mapIndexed { rowIndex, row ->
            val rowRange = row.sourceRange(source.length)
            val rowPath = "$path/${rowRange.start}:$rowIndex"
            val cells = row.children().filterIsInstance<CommonMarkTableCell>()
                .mapIndexed { cellIndex, cell ->
                    val cellRange = cell.sourceRange(source.length)
                    TableCellBlock(
                        id = BlockId("$rowPath/column:$cellIndex"),
                        sourceRange = cellRange,
                        content = trimTableCellContent(inlineContent(source, cell)),
                    )
                }.toPersistentList()
            TableRowBlock(
                id = BlockId(rowPath),
                sourceRange = rowRange,
                isHeader = row === headerNode,
                cells = cells,
            )
        }.toPersistentList()
        val range = node.sourceRange(source.length)
        return TableBlock(
            id = id,
            sourceRange = range,
            alignments = alignments,
            rows = rows,
            sourceMarkdown = source.slice(range),
        )
    }

    private fun unsupportedTable(source: String, node: Node, id: BlockId): UnsupportedBlock {
        val range = node.sourceRange(source.length)
        return UnsupportedBlock(id, range, source.slice(range), "gfm_table_limit_or_shape")
    }

    private fun convertList(
        source: String,
        node: Node,
        id: BlockId,
        path: String,
        kind: MarkdownListKind,
        depth: Int,
    ): ListBlock {
        val items = node.children().filterIsInstance<ListItem>().mapIndexed { index, item ->
            convertListItem(source, item, path, index, kind, depth + 1)
        }.toPersistentList()
        return ListBlock(
            id = id,
            sourceRange = node.sourceRange(source.length),
            listKind = kind,
            startNumber = if (kind == MarkdownListKind.Ordered) {
                listMarker(source, node.sourceRange(source.length)).takeWhile(Char::isDigit)
                    .toIntOrNull() ?: 1
            } else {
                1
            },
            items = items,
        )
    }

    private fun convertListItem(
        source: String,
        node: ListItem,
        parentPath: String,
        ordinal: Int,
        listKind: MarkdownListKind,
        depth: Int,
    ): ListItemBlock {
        val range = node.sourceRange(source.length)
        val path = "$parentPath/${range.start}:$ordinal"
        val taskMarker = node.children().filterIsInstance<TaskListItemMarker>().firstOrNull()
        val taskState = when {
            taskMarker == null -> TaskListState.NotTask
            taskMarker.isChecked -> TaskListState.Checked
            else -> TaskListState.Unchecked
        }
        return ListItemBlock(
            id = BlockId(path),
            sourceRange = range,
            sourceMarker = listMarker(source, range).ifBlank {
                if (listKind == MarkdownListKind.Ordered) "1." else "-"
            },
            taskState = taskState,
            childBlocks = convertChildBlocks(source, node, path, depth + 1),
        )
    }

    private fun convertChildBlocks(
        source: String,
        parent: Node,
        parentPath: String,
        depth: Int,
    ): PersistentList<MarkdownBlock> {
        val children = parent.children().filter(::isRenderableBlock)
        val ordinals = mutableMapOf<Int, Int>()
        return children.map { child ->
            val start = child.sourceRange(source.length).start
            val ordinal = ordinals.getOrDefault(start, 0)
            ordinals[start] = ordinal + 1
            convertBlock(source, child, parentPath, ordinal, depth)
        }.toPersistentList()
    }

    private fun convertFencedCode(
        source: String,
        node: FencedCodeBlock,
        id: BlockId,
        range: SourceRange,
    ): MarkdownBlock {
        val code = node.literal.removeSingleTerminalLineBreak()
        if (code.length > safetyPolicy.maxCodeBlockUtf16Units) {
            return safetyUnsupported(
                source,
                id,
                range,
                MarkdownLimitKind.CodeBlockUtf16Units,
            )
        }
        val firstLineEnd = source.indexOf('\n', range.start)
            .takeIf { it in range.start until range.endExclusive }
            ?.plus(1)
            ?: range.endExclusive
        val locatedStart = source.indexOf(code, firstLineEnd)
            .takeIf { it in firstLineEnd..range.endExclusive }
            ?: firstLineEnd
        val codeEnd = (locatedStart + code.length).coerceAtMost(range.endExclusive)
        return CodeBlock(
            id = id,
            sourceRange = range,
            codeSourceRange = SourceRange(locatedStart.coerceAtMost(codeEnd), codeEnd),
            code = code,
            language = node.info?.trim()?.takeIf(String::isNotEmpty)?.substringBefore(' '),
            isFenced = true,
        )
    }

    private fun inlineContent(source: String, parent: Node): InlineContent {
        val builder = InlineBuilder(safetyPolicy.maxInlineNodes)
        parent.children().forEach { child ->
            appendInline(source, child, InlineStyleSet(), builder, depth = 1)
        }
        if (builder.isEmpty && parent.firstChild == null) {
            val range = parent.sourceRange(source.length)
            builder.append(range, source.slice(range), InlineKind.Text, InlineStyleSet())
        }
        val withMath = normalizeInlineMath(builder.build(), source, math)
        if (withMath.nodes.size > safetyPolicy.maxInlineNodes) {
            throw NodeSafetyLimitExceeded(MarkdownLimitKind.InlineNodeCount)
        }
        return withMath
    }

    private fun appendInline(
        source: String,
        node: Node,
        styles: InlineStyleSet,
        builder: InlineBuilder,
        depth: Int,
    ) {
        ensureDepth(depth)
        when (node) {
            is Emphasis -> node.children().forEach {
                appendInline(source, it, styles.copy(isEmphasis = true), builder, depth + 1)
            }

            is StrongEmphasis -> node.children().forEach {
                appendInline(source, it, styles.copy(isStrong = true), builder, depth + 1)
            }

            is Strikethrough -> node.children().forEach {
                appendInline(source, it, styles.copy(isStrikethrough = true), builder, depth + 1)
            }

            is Link -> {
                ensureLinkDestination(node.destination)
                val link = node.destination.takeIf(String::isNotBlank)?.let { destination ->
                    MarkdownLink(destination, node.title)
                }
                node.children().forEach {
                    appendInline(source, it, styles.copy(link = link), builder, depth + 1)
                }
            }

            is Image -> {
                ensureLinkDestination(node.destination)
                builder.append(
                    node.sourceRange(source.length),
                    buildString {
                        node.depthFirst().filterIsInstance<Text>().forEach { append(it.literal) }
                    }.ifBlank { "图片" },
                    InlineKind.Text,
                    styles,
                )
            }

            is Code -> builder.append(
                node.sourceRange(source.length),
                node.literal,
                InlineKind.Code,
                styles.copy(isCode = true),
            )

            is Text -> builder.append(
                node.sourceRange(source.length),
                node.literal.takeUnless { '\uE000' in it }
                    ?: source.slice(node.sourceRange(source.length)),
                InlineKind.Text,
                styles,
            )

            is SoftLineBreak -> builder.append(
                node.sourceRange(source.length),
                "\n",
                InlineKind.SoftBreak,
                styles,
            )

            is HardLineBreak -> builder.append(
                node.sourceRange(source.length),
                "\n",
                InlineKind.HardBreak,
                styles,
            )

            is TaskListItemMarker -> Unit
            is HtmlInline -> builder.append(
                node.sourceRange(source.length),
                node.literal,
                InlineKind.Text,
                styles,
            )

            else -> if (node.firstChild != null) {
                node.children().forEach {
                    appendInline(source, it, styles, builder, depth + 1)
                }
            } else {
                val range = node.sourceRange(source.length)
                builder.append(range, source.slice(range), InlineKind.Text, styles)
            }
        }
    }

    private fun listMarker(source: String, range: SourceRange): String {
        val lineEnd = source.indexOf('\n', range.start).let { index ->
            if (index == -1 || index > range.endExclusive) range.endExclusive else index
        }
        val prefix = source.substring(range.start, lineEnd).trimStart()
        return when {
            prefix.startsWith("-") || prefix.startsWith("+") || prefix.startsWith("*") ->
                prefix.take(1)

            else -> prefix.takeWhile { it.isDigit() }.let { digits ->
                val delimiter = prefix.getOrNull(digits.length)
                if (digits.isNotEmpty() && (delimiter == '.' || delimiter == ')')) {
                    digits + delimiter
                } else {
                    ""
                }
            }
        }
    }

    private fun isRenderableBlock(node: Node): Boolean = when (node) {
        is Paragraph,
        is Heading,
        is BulletList,
        is OrderedList,
        is BlockQuote,
        is FencedCodeBlock,
        is IndentedCodeBlock,
        is ThematicBreak,
        is HtmlBlock,
        is CommonMarkTableBlock,
        -> true

        is LinkReferenceDefinition,
        is TaskListItemMarker,
        -> false
        else -> node.firstChild == null
    }

    private data class CachedBlock(
        val range: SourceRange,
        val source: String,
        val block: MarkdownBlock,
    )

    private fun ensureDepth(depth: Int) {
        if (depth > safetyPolicy.maxContainerDepth) {
            throw NodeSafetyLimitExceeded(MarkdownLimitKind.ContainerDepth)
        }
    }

    private fun ensureLinkDestination(destination: String) {
        if (destination.length > safetyPolicy.maxLinkDestinationUtf16Units) {
            throw NodeSafetyLimitExceeded(MarkdownLimitKind.LinkDestinationUtf16Units)
        }
    }

    private fun registerImage() {
        imageCount += 1
        if (imageCount > safetyPolicy.maxImages) {
            throw NodeSafetyLimitExceeded(MarkdownLimitKind.ImageCount)
        }
    }

    private fun safetyUnsupported(
        source: String,
        id: BlockId,
        range: SourceRange,
        kind: MarkdownLimitKind,
    ): UnsupportedBlock = UnsupportedBlock(
        id = id,
        sourceRange = range,
        fallbackText = source.slice(range),
        syntaxName = "safety_${kind.name.lowercase()}",
    )
}

private class InlineBuilder(
    private val maximumNodes: Int,
) {
    private val nodes = mutableListOf<MarkdownInline>()
    private var renderedOffset = 0

    val isEmpty: Boolean
        get() = nodes.isEmpty()

    fun append(
        sourceRange: SourceRange,
        text: String,
        kind: InlineKind,
        styles: InlineStyleSet,
    ) {
        if (text.isEmpty()) return
        if (nodes.size >= maximumNodes) {
            throw NodeSafetyLimitExceeded(MarkdownLimitKind.InlineNodeCount)
        }
        nodes += MarkdownInline(
            sourceRange = sourceRange,
            renderedRange = RenderedRange(renderedOffset, renderedOffset + text.length),
            text = text,
            kind = kind,
            styles = styles,
        )
        renderedOffset += text.length
    }

    fun build(): InlineContent = InlineContent.of(nodes)
}

private class NodeSafetyLimitExceeded(
    val kind: MarkdownLimitKind,
) : RuntimeException(null, null, false, false)

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }

private fun Node.depthFirst(): Sequence<Node> = sequence {
    val stack = ArrayDeque<Node>()
    stack.addLast(this@depthFirst)
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        yield(node)
        val children = node.children().toList()
        for (index in children.indices.reversed()) stack.addLast(children[index])
    }
}

private fun Node.sourceRange(sourceLength: Int): SourceRange {
    val spans = sourceSpans
    if (spans.isEmpty()) return SourceRange(0, 0)
    val start = spans.minOf { it.inputIndex }.coerceIn(0, sourceLength)
    val end = spans.maxOf { it.inputIndex + it.length }.coerceIn(start, sourceLength)
    return SourceRange(start, end)
}

private fun String.slice(range: SourceRange): String = substring(range.start, range.endExclusive)

private fun SourceRange.overlaps(other: SourceRange): Boolean =
    start < other.endExclusive && other.start < endExclusive

private fun CommonMarkTableCell.Alignment?.toCoreAlignment(): MarkdownTableAlignment = when (this) {
    CommonMarkTableCell.Alignment.LEFT -> MarkdownTableAlignment.Left
    CommonMarkTableCell.Alignment.CENTER -> MarkdownTableAlignment.Center
    CommonMarkTableCell.Alignment.RIGHT -> MarkdownTableAlignment.Right
    null -> MarkdownTableAlignment.Unspecified
}

private fun String.removeSingleTerminalLineBreak(): String = when {
    endsWith("\r\n") -> dropLast(2)
    endsWith('\n') || endsWith('\r') -> dropLast(1)
    else -> this
}

private const val ROOT_PATH = "root"
