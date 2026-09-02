package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.MarkdownLimitKind
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFeatures
import com.zhijian.composestreamingmarkdown.core.MarkdownParseLimits
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.ImageBlock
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
import java.util.IdentityHashMap
import java.util.ArrayDeque
import kotlinx.collections.immutable.toPersistentList
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

internal class JetBrainsMarkdownAstConverter {
    private var features: MarkdownParseFeatures = MarkdownParseFeatures()
    private var limits: MarkdownParseLimits = MarkdownParseLimits()
    private var math: MarkdownMathScanResult = MarkdownMathScanResult("", emptyList(), emptyList())
    private var safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy()
    private var imageCount: Int = 0

    fun convert(
        source: String,
        topLevelNodes: List<ASTNode>,
        stableNodes: Set<ASTNode>,
        stableCache: IdentityHashMap<ASTNode, MarkdownBlock>?,
        allowSpeculation: Boolean,
        unstableStartOffset: Int? = null,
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
        val renderableNodes = topLevelNodes.filter(::isRenderableBlockNode)
        val ordinalByStart = mutableMapOf<Int, Int>()
        val blocks = renderableNodes.map { node ->
            val ordinal = ordinalByStart.getOrDefault(node.startOffset, 0)
            ordinalByStart[node.startOffset] = ordinal + 1
            val cached = stableCache?.get(node)
            if (cached != null) {
                if (cached is ImageBlock) {
                    try {
                        registerImage()
                        cached
                    } catch (violation: NodeSafetyLimitExceeded) {
                        safetyUnsupported(
                            source,
                            cached.id,
                            cached.sourceRange,
                            violation.kind,
                        )
                    }
                } else {
                    cached
                }
            } else {
                convertBlock(source, node, ROOT_PATH, ordinal, depth = 1).also { converted ->
                    if (node in stableNodes) stableCache?.put(node, converted)
                }
            }
        }.toMutableList()

        if (allowSpeculation && blocks.isNotEmpty()) {
            val index = unstableStartOffset?.let { startOffset ->
                blocks.indexOfLast { it.sourceRange.endExclusive > startOffset }
            } ?: blocks.lastIndex
            if (index >= 0) {
                blocks[index] = ControlledInlineSpeculator.transform(blocks[index], source)
            }
        } else if (!allowSpeculation) {
            blocks.indices.forEach { index ->
                blocks[index] = restoreCanonicalTree(blocks[index], source)
            }
        }

        return MarkdownDocument.of(blocks, source.length)
    }

    private fun restoreCanonicalTree(block: MarkdownBlock, source: String): MarkdownBlock {
        val restoredChildren = block.childBlocks.map { child ->
            restoreCanonicalTree(child, source)
        }.toPersistentList()
        val withChildren = block.withChildBlocks(restoredChildren)
        return ControlledInlineSpeculator.restoreCanonicalLiterals(withChildren, source)
    }

    private fun convertBlock(
        source: String,
        node: ASTNode,
        parentPath: String,
        ordinal: Int,
        depth: Int,
    ): MarkdownBlock {
        val blockPath = "$parentPath/${node.startOffset}:$ordinal"
        val id = BlockId(blockPath)
        val range = node.sourceRange(source.length)
        if (depth > safetyPolicy.maxContainerDepth) {
            return safetyUnsupported(
                source = source,
                id = id,
                range = range,
                kind = MarkdownLimitKind.ContainerDepth,
            )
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
        if (
            features.blockImages &&
            node.type == MarkdownElementTypes.PARAGRAPH &&
            source.mayContainImage(range)
        ) {
            standaloneImage(source, node, id, range)?.let { return it }
        }
        when (node.type) {
            MarkdownElementTypes.PARAGRAPH -> ParagraphBlock(
                id = id,
                sourceRange = range,
                content = inlineContent(source, node),
            )

            MarkdownElementTypes.ATX_1,
            MarkdownElementTypes.ATX_2,
            MarkdownElementTypes.ATX_3,
            MarkdownElementTypes.ATX_4,
            MarkdownElementTypes.ATX_5,
            MarkdownElementTypes.ATX_6,
            MarkdownElementTypes.SETEXT_1,
            MarkdownElementTypes.SETEXT_2,
            -> HeadingBlock(
                id = id,
                sourceRange = range,
                level = headingLevel(node.type),
                content = inlineContent(source, node, trimLeadingHeadingSpace = true),
            )

            MarkdownElementTypes.UNORDERED_LIST,
            MarkdownElementTypes.ORDERED_LIST,
            -> {
                ensureDepth(depth + 2)
                convertList(source, node, id, blockPath, depth)
            }

            MarkdownElementTypes.BLOCK_QUOTE -> BlockQuoteBlock(
                id = id,
                sourceRange = range,
                childBlocks = convertChildBlocks(source, node, blockPath, depth + 1),
            )

            MarkdownElementTypes.CODE_FENCE -> convertFencedCode(source, node, id)
            MarkdownElementTypes.CODE_BLOCK -> convertIndentedCode(source, node, id)
            MarkdownTokenTypes.HORIZONTAL_RULE -> ThematicBreakBlock(id, range)
            GFMElementTypes.TABLE -> {
                ensureDepth(depth + 2)
                convertTable(source, node, id, blockPath)
            }
            else -> UnsupportedBlock(
                id = id,
                sourceRange = range,
                fallbackText = source.slice(range),
                syntaxName = node.type.name,
            )
        }
        } catch (violation: NodeSafetyLimitExceeded) {
            safetyUnsupported(source, id, range, violation.kind)
        }
    }

    private fun standaloneImage(
        source: String,
        paragraph: ASTNode,
        id: BlockId,
        range: SourceRange,
    ): ImageBlock? {
        val images = paragraph.depthFirst().filter {
            it.type == MarkdownElementTypes.IMAGE
        }.toList()
        val imageNode = images.singleOrNull() ?: return null
        val outside = source.substring(range.start, imageNode.startOffset) +
            source.substring(imageNode.endOffset, range.endExclusive)
        if (outside.isNotBlank()) return null
        val destination = imageNode.depthFirst().firstOrNull {
            it.type == MarkdownElementTypes.LINK_DESTINATION
        }?.let { source.substring(it.startOffset, it.endOffset) }
            ?.trim()
            ?.removeSurrounding("<", ">")
            ?.let(::decodeMarkdownText)
            ?.takeIf(String::isNotBlank)
            ?: return null
        ensureLinkDestination(destination)
        registerImage()
        val title = imageNode.depthFirst().firstOrNull {
            it.type == MarkdownTokenTypes.LINK_TITLE
        }?.let { source.substring(it.startOffset, it.endOffset).trim() }
            ?.trim('"', '\'', '(', ')')
            ?.takeIf(String::isNotBlank)
        val alt = imageAltText(source, imageNode)
        return ImageBlock(id, range, MarkdownImage(destination, alt, title))
    }

    private fun convertTable(
        source: String,
        node: ASTNode,
        id: BlockId,
        blockPath: String,
    ): MarkdownBlock {
        val rowNodes = node.children.filter {
            it.type == GFMElementTypes.HEADER || it.type == GFMElementTypes.ROW
        }
        val header = rowNodes.firstOrNull() ?: return unsupportedTable(source, node, id)
        val headerCells = header.children.filter { it.type == GFMTokenTypes.CELL }
        val columnCount = headerCells.size
        val totalCells = rowNodes.sumOf { row ->
            row.children.count { it.type == GFMTokenTypes.CELL }
        }
        if (
            columnCount == 0 ||
            columnCount > limits.maxTableColumns ||
            totalCells > limits.maxTableCells ||
            rowNodes.any { row -> row.children.count { it.type == GFMTokenTypes.CELL } != columnCount }
        ) {
            return unsupportedTable(source, node, id)
        }
        val alignments = tableAlignments(source.slice(node.sourceRange(source.length)), columnCount)
            .toPersistentList()
        val rows = rowNodes.mapIndexed { rowIndex, row ->
            val rowPath = "$blockPath/${row.startOffset}:$rowIndex"
            val cells = row.children.filter { it.type == GFMTokenTypes.CELL }
                .mapIndexed { cellIndex, cell ->
                    TableCellBlock(
                        id = BlockId("$rowPath/column:$cellIndex"),
                        sourceRange = cell.sourceRange(source.length),
                        content = trimTableCellContent(inlineContent(source, cell)),
                    )
                }.toPersistentList()
            TableRowBlock(
                id = BlockId(rowPath),
                sourceRange = row.sourceRange(source.length),
                isHeader = row === header,
                cells = cells,
            )
        }.toPersistentList()
        return TableBlock(
            id = id,
            sourceRange = node.sourceRange(source.length),
            alignments = alignments,
            rows = rows,
            sourceMarkdown = source.slice(node.sourceRange(source.length)),
        )
    }

    private fun unsupportedTable(source: String, node: ASTNode, id: BlockId): UnsupportedBlock {
        val range = node.sourceRange(source.length)
        return UnsupportedBlock(id, range, source.slice(range), "gfm_table_limit_or_shape")
    }

    private fun convertList(
        source: String,
        node: ASTNode,
        id: BlockId,
        blockPath: String,
        depth: Int,
    ): ListBlock {
        val items = node.children
            .filter { it.type == MarkdownElementTypes.LIST_ITEM }
            .mapIndexed { index, item ->
                convertListItem(source, item, blockPath, index, depth + 1)
            }
            .toPersistentList()
        val listKind = if (node.type == MarkdownElementTypes.ORDERED_LIST) {
            MarkdownListKind.Ordered
        } else {
            MarkdownListKind.Unordered
        }
        val startNumber = if (listKind == MarkdownListKind.Ordered) {
            node.children.firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }
                ?.children
                ?.firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }
                ?.let { source.substring(it.startOffset, it.endOffset) }
                ?.takeWhile(Char::isDigit)
                ?.toIntOrNull()
                ?: 1
        } else {
            1
        }
        return ListBlock(
            id = id,
            sourceRange = node.sourceRange(source.length),
            listKind = listKind,
            startNumber = startNumber,
            items = items,
        )
    }

    private fun convertListItem(
        source: String,
        node: ASTNode,
        parentPath: String,
        ordinal: Int,
        depth: Int,
    ): ListItemBlock {
        val blockPath = "$parentPath/${node.startOffset}:$ordinal"
        val markerNode = node.children.firstOrNull {
            it.type == MarkdownTokenTypes.LIST_BULLET || it.type == MarkdownTokenTypes.LIST_NUMBER
        }
        val marker = markerNode
            ?.let { source.substring(it.startOffset, it.endOffset).trim() }
            ?.takeIf(String::isNotEmpty)
            ?: "-"
        val checkBox = node.children.firstOrNull { it.type == GFMTokenTypes.CHECK_BOX }
            ?.let { source.substring(it.startOffset, it.endOffset).trim() }
        val taskState = when {
            checkBox == null -> TaskListState.NotTask
            checkBox.equals("[x]", ignoreCase = true) -> TaskListState.Checked
            else -> TaskListState.Unchecked
        }
        return ListItemBlock(
            id = BlockId(blockPath),
            sourceRange = node.sourceRange(source.length),
            sourceMarker = marker,
            taskState = taskState,
            childBlocks = convertChildBlocks(source, node, blockPath, depth + 1),
        )
    }

    private fun convertChildBlocks(
        source: String,
        parent: ASTNode,
        parentPath: String,
        depth: Int,
    ): kotlinx.collections.immutable.PersistentList<MarkdownBlock> {
        val children = parent.children.filter(::isRenderableBlockNode)
        val ordinalByStart = mutableMapOf<Int, Int>()
        return children.map { child ->
            val ordinal = ordinalByStart.getOrDefault(child.startOffset, 0)
            ordinalByStart[child.startOffset] = ordinal + 1
            convertBlock(source, child, parentPath, ordinal, depth)
        }.toPersistentList()
    }

    private fun convertFencedCode(source: String, node: ASTNode, id: BlockId): MarkdownBlock {
        val language = node.children.firstOrNull { it.type == MarkdownTokenTypes.FENCE_LANG }
            ?.let { source.substring(it.startOffset, it.endOffset).trim() }
            ?.takeIf(String::isNotEmpty)
        val openingLineEnd = node.children.firstOrNull { child ->
            child.type == MarkdownTokenTypes.EOL &&
                child.startOffset >= (node.children.firstOrNull {
                    it.type == MarkdownTokenTypes.FENCE_LANG
                }?.endOffset ?: node.startOffset)
        }?.endOffset ?: node.endOffset
        val closingStart = node.children.firstOrNull {
            it.type == MarkdownTokenTypes.CODE_FENCE_END
        }?.startOffset ?: node.endOffset
        var codeStart = openingLineEnd.coerceAtMost(closingStart)
        var codeEnd = closingStart
        if (codeEnd >= 2 && source.substring(codeEnd - 2, codeEnd) == "\r\n") {
            codeEnd -= 2
        } else if (codeEnd > codeStart && source[codeEnd - 1] == '\n') {
            codeEnd -= 1
        }
        codeStart = codeStart.coerceAtMost(codeEnd)
        val contentNodes = node.children.filter {
            it.type == MarkdownTokenTypes.CODE_FENCE_CONTENT
        }
        val normalizedCode = if (contentNodes.isNotEmpty()) {
            joinFenceContent(source, contentNodes).removeSingleTerminalLineBreak()
        } else {
            source.substring(codeStart, codeEnd)
        }
        if (normalizedCode.length > safetyPolicy.maxCodeBlockUtf16Units) {
            return safetyUnsupported(
                source,
                id,
                node.sourceRange(source.length),
                MarkdownLimitKind.CodeBlockUtf16Units,
            )
        }
        return CodeBlock(
            id = id,
            sourceRange = node.sourceRange(source.length),
            codeSourceRange = SourceRange(
                contentNodes.firstOrNull()?.startOffset ?: codeStart,
                contentNodes.lastOrNull()?.endOffset?.coerceAtMost(codeEnd) ?: codeEnd,
            ),
            code = normalizedCode,
            language = language,
            isFenced = true,
        )
    }

    private fun convertIndentedCode(source: String, node: ASTNode, id: BlockId): MarkdownBlock {
        val range = node.sourceRange(source.length)
        val lines = source.slice(range).lineSequence().map { line ->
            when {
                line.startsWith("    ") -> line.drop(4)
                line.startsWith('\t') -> line.drop(1)
                else -> line
            }
        }.joinToString("\n")
        if (lines.length > safetyPolicy.maxCodeBlockUtf16Units) {
            return safetyUnsupported(
                source,
                id,
                range,
                MarkdownLimitKind.CodeBlockUtf16Units,
            )
        }
        return CodeBlock(
            id = id,
            sourceRange = range,
            codeSourceRange = range,
            code = lines,
            language = null,
            isFenced = false,
        )
    }

    private fun inlineContent(
        source: String,
        node: ASTNode,
        trimLeadingHeadingSpace: Boolean = false,
    ): InlineContent {
        val builder = InlineBuilder(safetyPolicy.maxInlineNodes)
        node.children.forEach { child ->
            appendInline(
                source,
                child,
                InlineStyleSet(),
                builder,
                suppressLinkMarkup = false,
                depth = 1,
            )
        }
        if (builder.isEmpty && node.endOffset > node.startOffset) {
            builder.append(
                sourceRange = node.sourceRange(source.length),
                text = source.substring(node.startOffset, node.endOffset),
                kind = InlineKind.Text,
                styles = InlineStyleSet(),
            )
        }
        val normalized = normalizeInlineContent(
            content = builder.build(),
            trimLeadingHeadingSpace = trimLeadingHeadingSpace,
        )
        val withMath = normalizeInlineMath(normalized, source, math)
        if (withMath.nodes.size > safetyPolicy.maxInlineNodes) {
            throw NodeSafetyLimitExceeded(MarkdownLimitKind.InlineNodeCount)
        }
        return withMath
    }

    private fun appendInline(
        source: String,
        node: ASTNode,
        styles: InlineStyleSet,
        builder: InlineBuilder,
        suppressLinkMarkup: Boolean,
        depth: Int,
    ) {
        ensureDepth(depth)
        when (node.type) {
            MarkdownElementTypes.EMPH -> node.children.forEach { child ->
                appendInline(
                    source,
                    child,
                    styles.copy(isEmphasis = true),
                    builder,
                    suppressLinkMarkup,
                    depth + 1,
                )
            }

            MarkdownElementTypes.STRONG -> node.children.forEach { child ->
                appendInline(
                    source,
                    child,
                    styles.copy(isStrong = true),
                    builder,
                    suppressLinkMarkup,
                    depth + 1,
                )
            }

            GFMElementTypes.STRIKETHROUGH -> node.children.forEach { child ->
                appendInline(
                    source,
                    child,
                    styles.copy(isStrikethrough = true),
                    builder,
                    suppressLinkMarkup,
                    depth + 1,
                )
            }

            MarkdownElementTypes.CODE_SPAN -> appendCodeSpan(source, node, styles, builder)
            MarkdownElementTypes.INLINE_LINK -> appendInlineLink(
                source,
                node,
                styles,
                builder,
                depth,
            )
            MarkdownElementTypes.AUTOLINK -> appendAutolink(source, node, styles, builder)
            MarkdownElementTypes.FULL_REFERENCE_LINK,
            MarkdownElementTypes.SHORT_REFERENCE_LINK,
            -> appendReferenceLinkText(source, node, styles, builder, depth)

            MarkdownElementTypes.IMAGE -> {
                registerImage()
                node.depthFirst().firstOrNull {
                    it.type == MarkdownElementTypes.LINK_DESTINATION
                }?.let { destinationNode ->
                    ensureLinkDestination(
                        source.substring(destinationNode.startOffset, destinationNode.endOffset),
                    )
                }
                builder.append(
                    node.sourceRange(source.length),
                    imageAltText(source, node).ifBlank { "图片" },
                    InlineKind.Text,
                    styles,
                )
            }

            MarkdownTokenTypes.HARD_LINE_BREAK -> builder.append(
                node.sourceRange(source.length),
                "\n",
                InlineKind.HardBreak,
                styles,
            )

            MarkdownTokenTypes.EOL -> builder.append(
                node.sourceRange(source.length),
                "\n",
                InlineKind.SoftBreak,
                styles,
            )

            GFMTokenTypes.GFM_AUTOLINK,
            MarkdownTokenTypes.AUTOLINK,
            MarkdownTokenTypes.EMAIL_AUTOLINK,
            -> {
                val visible = source.substring(node.startOffset, node.endOffset)
                    .removeSurrounding("<", ">")
                val destination = if ('@' in visible && !visible.contains("://")) {
                    "mailto:$visible"
                } else {
                    visible
                }
                ensureLinkDestination(destination)
                builder.append(
                    node.sourceRange(source.length),
                    visible,
                    InlineKind.Text,
                    styles.copy(link = destination.takeIf(String::isNotBlank)?.let(::MarkdownLink)),
                )
            }

            MarkdownTokenTypes.EMPH,
            GFMTokenTypes.TILDE,
            MarkdownTokenTypes.BACKTICK,
            MarkdownTokenTypes.ESCAPED_BACKTICKS,
            MarkdownTokenTypes.ATX_HEADER,
            MarkdownTokenTypes.SETEXT_1,
            MarkdownTokenTypes.SETEXT_2,
            MarkdownTokenTypes.LINK_TITLE,
            MarkdownElementTypes.LINK_DESTINATION,
            -> Unit

            else -> if (node.children.isNotEmpty()) {
                node.children.forEach { child ->
                    appendInline(source, child, styles, builder, suppressLinkMarkup, depth + 1)
                }
            } else if (!(suppressLinkMarkup && node.type.name in LINK_MARKUP_NAMES)) {
                val raw = source.substring(node.startOffset, node.endOffset)
                builder.append(
                    node.sourceRange(source.length),
                    decodeMarkdownText(raw),
                    InlineKind.Text,
                    styles,
                )
            }
        }
    }

    private fun appendCodeSpan(
        source: String,
        node: ASTNode,
        styles: InlineStyleSet,
        builder: InlineBuilder,
    ) {
        val raw = source.substring(node.startOffset, node.endOffset)
        val delimiterLength = raw.takeWhile { it == '`' }.length
        val hasClosingDelimiter = delimiterLength > 0 &&
            raw.takeLast(delimiterLength).all { it == '`' } &&
            raw.length >= delimiterLength * 2
        val innerStart = node.startOffset + delimiterLength
        val innerEnd = if (hasClosingDelimiter) node.endOffset - delimiterLength else node.endOffset
        val normalized = normalizeCodeSpan(source.substring(innerStart, innerEnd))
        builder.append(
            SourceRange(innerStart, innerEnd),
            normalized,
            InlineKind.Code,
            styles.copy(isCode = true),
        )
    }

    private fun appendInlineLink(
        source: String,
        node: ASTNode,
        styles: InlineStyleSet,
        builder: InlineBuilder,
        depth: Int,
    ) {
        val destination = node.children.firstOrNull {
            it.type == MarkdownElementTypes.LINK_DESTINATION
        }?.let { source.substring(it.startOffset, it.endOffset) }
            ?.trim()
            ?.removeSurrounding("<", ">")
            ?.let(::decodeMarkdownText)
            ?.takeIf(String::isNotBlank)
        destination?.let(::ensureLinkDestination)
        val title = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TITLE }
            ?.let { source.substring(it.startOffset, it.endOffset).trim() }
            ?.trim('"', '\'', '(', ')')
            ?.takeIf(String::isNotBlank)
        val linkText = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
        if (linkText == null) {
            builder.append(
                node.sourceRange(source.length),
                source.substring(node.startOffset, node.endOffset),
                InlineKind.Text,
                styles,
            )
            return
        }
        val link = destination?.let { MarkdownLink(it, title) }
        linkText.children.forEach { child ->
            appendInline(
                source,
                child,
                styles.copy(link = link),
                builder,
                suppressLinkMarkup = true,
                depth = depth + 1,
            )
        }
    }

    private fun appendAutolink(
        source: String,
        node: ASTNode,
        styles: InlineStyleSet,
        builder: InlineBuilder,
    ) {
        val raw = source.substring(node.startOffset, node.endOffset)
        val visible = raw.removeSurrounding("<", ">")
        val destination = if ('@' in visible && !visible.contains("://")) {
            "mailto:$visible"
        } else {
            visible
        }
        ensureLinkDestination(destination)
        builder.append(
            node.sourceRange(source.length),
            visible,
            InlineKind.Text,
            styles.copy(link = destination.takeIf(String::isNotBlank)?.let(::MarkdownLink)),
        )
    }

    private fun appendReferenceLinkText(
        source: String,
        node: ASTNode,
        styles: InlineStyleSet,
        builder: InlineBuilder,
        depth: Int,
    ) {
        val linkText = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }
        if (linkText == null) {
            builder.append(
                node.sourceRange(source.length),
                source.substring(node.startOffset, node.endOffset),
                InlineKind.Text,
                styles,
            )
        } else {
            linkText.children.forEach { child ->
                appendInline(
                    source,
                    child,
                    styles,
                    builder,
                    suppressLinkMarkup = true,
                    depth = depth + 1,
                )
            }
        }
    }

    private fun headingLevel(type: IElementType): Int = when (type) {
        MarkdownElementTypes.ATX_1, MarkdownElementTypes.SETEXT_1 -> 1
        MarkdownElementTypes.ATX_2, MarkdownElementTypes.SETEXT_2 -> 2
        MarkdownElementTypes.ATX_3 -> 3
        MarkdownElementTypes.ATX_4 -> 4
        MarkdownElementTypes.ATX_5 -> 5
        MarkdownElementTypes.ATX_6 -> 6
        else -> error("Not a heading type: ${type.name}")
    }

    private fun isRenderableBlockNode(node: ASTNode): Boolean = when (node.type) {
        MarkdownElementTypes.PARAGRAPH,
        MarkdownElementTypes.ATX_1,
        MarkdownElementTypes.ATX_2,
        MarkdownElementTypes.ATX_3,
        MarkdownElementTypes.ATX_4,
        MarkdownElementTypes.ATX_5,
        MarkdownElementTypes.ATX_6,
        MarkdownElementTypes.SETEXT_1,
        MarkdownElementTypes.SETEXT_2,
        MarkdownElementTypes.UNORDERED_LIST,
        MarkdownElementTypes.ORDERED_LIST,
        MarkdownElementTypes.BLOCK_QUOTE,
        MarkdownElementTypes.CODE_FENCE,
        MarkdownElementTypes.CODE_BLOCK,
        MarkdownTokenTypes.HORIZONTAL_RULE,
        MarkdownElementTypes.HTML_BLOCK,
        GFMElementTypes.TABLE,
        GFMElementTypes.BLOCK_MATH,
        GFMElementTypes.ALERT,
        -> true

        else -> false
    }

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

    private class InlineBuilder(
        private val maximumNodes: Int,
    ) {
        private val nodes = mutableListOf<MarkdownInline>()
        private var renderedLength = 0

        val isEmpty: Boolean
            get() = nodes.isEmpty()

        fun append(
            sourceRange: SourceRange,
            text: String,
            kind: InlineKind,
            styles: InlineStyleSet,
        ) {
            if (text.isEmpty()) return
            val range = RenderedRange(renderedLength, renderedLength + text.length)
            val previous = nodes.lastOrNull()
            if (
                previous != null &&
                previous.sourceRange.endExclusive == sourceRange.start &&
                previous.renderedRange.endExclusive == range.start &&
                previous.kind == kind &&
                previous.styles == styles
            ) {
                val mergedText = previous.text + text
                nodes[nodes.lastIndex] = previous.copy(
                    sourceRange = SourceRange(previous.sourceRange.start, sourceRange.endExclusive),
                    renderedRange = RenderedRange(
                        previous.renderedRange.start,
                        range.endExclusive,
                    ),
                    text = mergedText,
                    semanticRange = RenderedRange(
                        previous.semanticRange.start,
                        range.endExclusive,
                    ),
                    semanticText = mergedText,
                )
            } else {
                if (nodes.size >= maximumNodes) {
                    throw NodeSafetyLimitExceeded(MarkdownLimitKind.InlineNodeCount)
                }
                nodes += MarkdownInline(sourceRange, range, text, kind, styles)
            }
            renderedLength = range.endExclusive
        }

        fun build(): InlineContent = InlineContent.of(nodes)
    }

    private companion object {
        const val ROOT_PATH = "b"
        val LINK_MARKUP_NAMES = setOf("[", "]")
    }
}

private class NodeSafetyLimitExceeded(
    val kind: MarkdownLimitKind,
) : RuntimeException(null, null, false, false)

private fun ASTNode.sourceRange(sourceLength: Int): SourceRange = SourceRange(
    start = startOffset.coerceIn(0, sourceLength),
    endExclusive = endOffset.coerceIn(startOffset.coerceAtLeast(0), sourceLength),
)

private fun ASTNode.depthFirst(): Sequence<ASTNode> = sequence {
    val stack = ArrayDeque<ASTNode>()
    stack.addLast(this@depthFirst)
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        yield(node)
        for (index in node.children.indices.reversed()) stack.addLast(node.children[index])
    }
}

private fun String.mayContainImage(range: SourceRange): Boolean =
    indexOf("![", range.start).let { marker -> marker >= 0 && marker < range.endExclusive }

private fun imageAltText(source: String, imageNode: ASTNode): String =
    imageNode.depthFirst().firstOrNull {
        it.type == MarkdownElementTypes.LINK_TEXT
    }?.let {
        source.substring(it.startOffset, it.endOffset)
            .removePrefix("[")
            .removeSuffix("]")
            .let(::decodeMarkdownText)
    }.orEmpty()

private fun SourceRange.overlaps(other: SourceRange): Boolean =
    start < other.endExclusive && other.start < endExclusive

private fun tableAlignments(source: String, columnCount: Int): List<MarkdownTableAlignment> {
    val delimiter = source.lineSequence().drop(1).firstOrNull().orEmpty()
    val cells = splitTableLine(delimiter)
    return List(columnCount) { index ->
        val marker = cells.getOrNull(index)?.trim().orEmpty()
        when {
            marker.startsWith(':') && marker.endsWith(':') -> MarkdownTableAlignment.Center
            marker.startsWith(':') -> MarkdownTableAlignment.Left
            marker.endsWith(':') -> MarkdownTableAlignment.Right
            else -> MarkdownTableAlignment.Unspecified
        }
    }
}

private fun splitTableLine(line: String): List<String> {
    val result = mutableListOf<String>()
    var start = if (line.trimStart().startsWith('|')) line.indexOf('|') + 1 else 0
    var index = start
    while (index < line.length) {
        if (line[index] == '|' && (index == 0 || line[index - 1] != '\\')) {
            result += line.substring(start, index)
            start = index + 1
        }
        index++
    }
    if (start < line.length) result += line.substring(start)
    if (result.lastOrNull()?.isBlank() == true && line.trimEnd().endsWith('|')) {
        result.removeAt(result.lastIndex)
    }
    return result
}

private fun String.slice(range: SourceRange): String = substring(range.start, range.endExclusive)

private fun String.removeSingleTerminalLineBreak(): String = when {
    endsWith("\r\n") -> dropLast(2)
    endsWith('\n') || endsWith('\r') -> dropLast(1)
    else -> this
}

private fun joinFenceContent(source: String, nodes: List<ASTNode>): String = buildString {
    var previousEnd: Int? = null
    nodes.forEach { node ->
        previousEnd?.let { end ->
            val gap = source.substring(end.coerceAtMost(node.startOffset), node.startOffset)
            var index = 0
            while (index < gap.length) {
                when (gap[index]) {
                    '\r' -> {
                        if (gap.getOrNull(index + 1) == '\n') {
                            append("\r\n")
                            index += 2
                        } else {
                            append('\r')
                            index += 1
                        }
                    }

                    '\n' -> {
                        append('\n')
                        index += 1
                    }

                    else -> index += 1
                }
            }
        }
        append(source, node.startOffset, node.endOffset)
        previousEnd = node.endOffset
    }
}

private fun normalizeCodeSpan(value: String): String {
    val normalized = value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
    return if (
        normalized.length >= 2 &&
        normalized.first() == ' ' &&
        normalized.last() == ' ' &&
        normalized.any { it != ' ' }
    ) {
        normalized.substring(1, normalized.length - 1)
    } else {
        normalized
    }
}

private fun normalizeInlineContent(
    content: InlineContent,
    trimLeadingHeadingSpace: Boolean,
): InlineContent {
    if (content.nodes.isEmpty()) return content
    val result = mutableListOf<MarkdownInline>()
    var renderedOffset = 0
    var semanticOffset = 0
    content.nodes.forEachIndexed { index, original ->
        var node = original
        if (
            trimLeadingHeadingSpace &&
            index == 0 &&
            node.text.firstOrNull()?.isWhitespace() == true
        ) {
            val trimmedText = node.text.drop(1)
            if (trimmedText.isEmpty()) return@forEachIndexed
            val sourceStart = if (node.sourceRange.length == node.text.length) {
                node.sourceRange.start + 1
            } else {
                node.sourceRange.start
            }
            node = node.copy(
                sourceRange = SourceRange(sourceStart, node.sourceRange.endExclusive),
                renderedRange = RenderedRange(
                    node.renderedRange.start,
                    node.renderedRange.start + trimmedText.length,
                ),
                text = trimmedText,
                semanticRange = RenderedRange(
                    node.semanticRange.start,
                    node.semanticRange.start + trimmedText.length,
                ),
                semanticText = node.semanticText.drop(1),
            )
        }
        if (node.kind == InlineKind.SoftBreak && result.lastOrNull()?.kind == InlineKind.HardBreak) {
            return@forEachIndexed
        }
        val renderedRange = RenderedRange(renderedOffset, renderedOffset + node.text.length)
        val semanticRange = RenderedRange(
            semanticOffset,
            semanticOffset + node.semanticText.length,
        )
        result += node.copy(renderedRange = renderedRange, semanticRange = semanticRange)
        renderedOffset = renderedRange.endExclusive
        semanticOffset = semanticRange.endExclusive
    }
    return InlineContent.of(result)
}

private fun decodeMarkdownText(raw: String): String {
    if ('\\' !in raw && '&' !in raw) return raw
    val result = StringBuilder(raw.length)
    var index = 0
    while (index < raw.length) {
        val current = raw[index]
        if (
            current == '\\' &&
            index + 1 < raw.length &&
            raw[index + 1] in ASCII_PUNCTUATION
        ) {
            result.append(raw[index + 1])
            index += 2
            continue
        }
        if (current == '&') {
            val semicolon = raw.indexOf(';', startIndex = index + 1)
            if (semicolon in (index + 2)..(index + 12)) {
                decodeEntity(raw.substring(index + 1, semicolon))?.let { decoded ->
                    result.append(decoded)
                    index = semicolon + 1
                    continue
                }
            }
        }
        result.append(current)
        index += 1
    }
    return result.toString()
}

private fun decodeEntity(entity: String): String? = when (entity) {
    "amp" -> "&"
    "lt" -> "<"
    "gt" -> ">"
    "quot" -> "\""
    "apos", "#39" -> "'"
    else -> when {
        entity.startsWith("#x", ignoreCase = true) ->
            entity.drop(2).toIntOrNull(16)?.let(Character::toChars)?.concatToString()
        entity.startsWith('#') ->
            entity.drop(1).toIntOrNull()?.let(Character::toChars)?.concatToString()
        else -> null
    }
}

private val ASCII_PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~".toSet()
