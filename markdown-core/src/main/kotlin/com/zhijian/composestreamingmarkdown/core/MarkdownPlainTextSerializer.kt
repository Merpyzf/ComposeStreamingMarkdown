package com.zhijian.composestreamingmarkdown.core

/**
 * Serializes an immutable Markdown document into readable semantic plain text.
 *
 * This is intentionally independent from renderer chrome. List markers, quote prefixes and table
 * separators describe document meaning; language labels, copy buttons and visual decorations do
 * not enter the result.
 */
object MarkdownPlainTextSerializer {
    fun serialize(document: MarkdownDocument): String = document.blocks
        .mapNotNull { block -> serializeBlock(block, listDepth = 0, depth = 1) }
        .filter(String::isNotEmpty)
        .joinToString(BlockSeparator)

    private fun serializeBlock(
        block: MarkdownBlock,
        listDepth: Int,
        depth: Int,
    ): String? {
        if (depth > MaximumSerializationDepth) return flattenDescendantText(block)
        return when (block) {
        is ParagraphBlock,
        is HeadingBlock,
        is UnsupportedBlock,
        -> block.semanticText

        is ListBlock -> serializeList(block, listDepth, depth)
        is ListItemBlock -> serializeListItem(
            item = block,
            marker = unorderedMarker(block.taskState),
            listDepth = listDepth,
            depth = depth,
        )

        is BlockQuoteBlock -> serializeQuote(block, listDepth, depth)
        is CodeBlock -> block.code
        is TableBlock -> block.rows.joinToString(LineSeparator) { row ->
            row.cells.joinToString(TableSeparator) { cell -> cell.semanticText }
        }

        is TableRowBlock -> block.cells.joinToString(TableSeparator) { it.semanticText }
        is TableCellBlock -> block.semanticText
        is ImageBlock -> block.image.altText.ifBlank { block.image.destination }
        is MathBlock -> block.latex
        is ThematicBreakBlock -> null
        }
    }

    private fun serializeList(list: ListBlock, listDepth: Int, depth: Int): String = list.items
        .mapIndexed { index, item ->
            val marker = when (item.taskState) {
                TaskListState.Checked -> "- [x]"
                TaskListState.Unchecked -> "- [ ]"
                TaskListState.NotTask -> when (list.listKind) {
                    MarkdownListKind.Ordered -> "${list.startNumber + index}."
                    MarkdownListKind.Unordered -> "-"
                }
            }
            serializeListItem(item, marker, listDepth, depth + 1)
        }
        .joinToString(LineSeparator)

    private fun serializeListItem(
        item: ListItemBlock,
        marker: String,
        listDepth: Int,
        depth: Int,
    ): String {
        val itemIndent = Indent.repeat(listDepth)
        val continuationIndent = itemIndent + " ".repeat(marker.length + 1)
        val lines = mutableListOf<String>()
        var hasAttachedFirstLine = false

        item.childBlocks.forEach { child ->
            if (child is ListBlock) {
                lines += serializeList(child, listDepth + 1, depth + 1).lineSequence().toList()
                return@forEach
            }

            val childText = serializeBlock(child, listDepth + 1, depth + 1).orEmpty()
            if (childText.isEmpty()) return@forEach
            val childLines = childText.lineSequence().toList()
            if (!hasAttachedFirstLine) {
                lines += "$itemIndent$marker ${childLines.first()}"
                childLines.drop(1).forEach { line -> lines += continuationIndent + line }
                hasAttachedFirstLine = true
            } else {
                childLines.forEach { line -> lines += continuationIndent + line }
            }
        }

        if (!hasAttachedFirstLine) {
            lines.add(0, "$itemIndent$marker")
        }
        return lines.joinToString(LineSeparator)
    }

    private fun serializeQuote(block: BlockQuoteBlock, listDepth: Int, depth: Int): String {
        val content = block.childBlocks
            .mapNotNull { child -> serializeBlock(child, listDepth, depth + 1) }
            .filter(String::isNotEmpty)
            .joinToString(BlockSeparator)
        return content.lineSequence().joinToString(LineSeparator) { line ->
            if (line.isEmpty()) ">" else "> $line"
        }
    }

    private fun unorderedMarker(taskState: TaskListState): String = when (taskState) {
        TaskListState.Checked -> "- [x]"
        TaskListState.Unchecked -> "- [ ]"
        TaskListState.NotTask -> "-"
    }

    /** Last-resort protection for externally constructed documents that bypass parser budgets. */
    private fun flattenDescendantText(root: MarkdownBlock): String {
        val stack = java.util.ArrayDeque<MarkdownBlock>()
        stack.addLast(root)
        val leaves = mutableListOf<String>()
        while (stack.isNotEmpty()) {
            val block = stack.removeLast()
            if (block.childBlocks.isNotEmpty()) {
                for (index in block.childBlocks.indices.reversed()) {
                    stack.addLast(block.childBlocks[index])
                }
                continue
            }
            val text = when (block) {
                is CodeBlock -> block.code
                is ImageBlock -> block.image.altText.ifBlank { block.image.destination }
                is MathBlock -> block.latex
                is ThematicBreakBlock -> ""
                else -> block.semanticText
            }
            if (text.isNotEmpty()) leaves += text
        }
        return leaves.joinToString(BlockSeparator)
    }

    private const val Indent = "  "
    private const val LineSeparator = "\n"
    private const val BlockSeparator = "\n\n"
    private const val TableSeparator = "\t"
    private const val MaximumSerializationDepth = 32
}
