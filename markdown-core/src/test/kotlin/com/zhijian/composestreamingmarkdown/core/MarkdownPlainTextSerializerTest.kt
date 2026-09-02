package com.zhijian.composestreamingmarkdown.core

import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownPlainTextSerializerTest {
    @Test
    fun `serializes semantic blocks without renderer chrome`() {
        val sourceLength = 200
        val document = MarkdownDocument.of(
            blocks = listOf(
                heading("标题", "heading", sourceLength),
                paragraph("正文 😀", "paragraph", sourceLength),
                quote("引用\n第二行", sourceLength),
                CodeBlock(
                    id = BlockId("code"),
                    sourceRange = SourceRange(0, sourceLength),
                    codeSourceRange = SourceRange(0, sourceLength),
                    code = "val answer = 42",
                    language = "kotlin",
                ),
                ImageBlock(
                    id = BlockId("image"),
                    sourceRange = SourceRange(0, sourceLength),
                    image = MarkdownImage("https://example.com/a.png", "示意图"),
                ),
                MathBlock(
                    id = BlockId("math"),
                    sourceRange = SourceRange(0, sourceLength),
                    expressionSourceRange = SourceRange(0, 3),
                    latex = "x^2",
                    delimiter = MarkdownMathDelimiter.DollarBlock,
                ),
                ThematicBreakBlock(BlockId("break"), SourceRange(0, 1)),
            ),
            sourceLength = sourceLength,
        )

        assertEquals(
            "标题\n\n正文 😀\n\n> 引用\n> 第二行\n\nval answer = 42\n\n示意图\n\nx^2",
            MarkdownPlainTextSerializer.serialize(document),
        )
    }

    @Test
    fun `serializes canonical list markers nesting tasks and table tsv`() {
        val sourceLength = 300
        val nested = ListBlock(
            id = BlockId("nested-list"),
            sourceRange = SourceRange(0, sourceLength),
            listKind = MarkdownListKind.Unordered,
            items = persistentListOf(
                listItem("nested-item", TaskListState.Checked, "完成", sourceLength),
            ),
        )
        val ordered = ListBlock(
            id = BlockId("ordered-list"),
            sourceRange = SourceRange(0, sourceLength),
            listKind = MarkdownListKind.Ordered,
            startNumber = 9,
            items = persistentListOf(
                listItem("item-1", TaskListState.NotTask, "第一项", sourceLength),
                ListItemBlock(
                    id = BlockId("item-2"),
                    sourceRange = SourceRange(0, sourceLength),
                    sourceMarker = "10.",
                    childBlocks = persistentListOf(
                        paragraph("第二项", "item-2-text", sourceLength),
                        nested,
                    ),
                ),
            ),
        )
        val table = TableBlock(
            id = BlockId("table"),
            sourceRange = SourceRange(0, sourceLength),
            alignments = persistentListOf(
                MarkdownTableAlignment.Left,
                MarkdownTableAlignment.Right,
            ),
            rows = persistentListOf(
                tableRow("header", true, "名称", "数值", sourceLength),
                tableRow("row", false, "甲", "10", sourceLength),
            ),
            sourceMarkdown = "| 名称 | 数值 |",
        )

        val document = MarkdownDocument.of(listOf(ordered, table), sourceLength)

        assertEquals(
            "9. 第一项\n10. 第二项\n  - [x] 完成\n\n名称\t数值\n甲\t10",
            MarkdownPlainTextSerializer.serialize(document),
        )
    }

    @Test
    fun `uses image destination when alt is empty and preserves unsupported fallback`() {
        val sourceLength = 40
        val document = MarkdownDocument.of(
            listOf(
                ImageBlock(
                    BlockId("image"),
                    SourceRange(0, sourceLength),
                    MarkdownImage("https://example.com/fallback.png", ""),
                ),
                UnsupportedBlock(
                    BlockId("unsupported"),
                    SourceRange(0, sourceLength),
                    fallbackText = "<自定义>مرحبا</自定义>",
                    syntaxName = "html",
                ),
            ),
            sourceLength,
        )

        assertEquals(
            "https://example.com/fallback.png\n\n<自定义>مرحبا</自定义>",
            MarkdownPlainTextSerializer.serialize(document),
        )
    }

    private fun paragraph(text: String, id: String, sourceLength: Int) = ParagraphBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, sourceLength),
        content = InlineContent.plain(text),
    )

    private fun heading(text: String, id: String, sourceLength: Int) = HeadingBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, sourceLength),
        level = 1,
        content = InlineContent.plain(text),
    )

    private fun quote(text: String, sourceLength: Int) = BlockQuoteBlock(
        id = BlockId("quote"),
        sourceRange = SourceRange(0, sourceLength),
        childBlocks = persistentListOf(paragraph(text, "quote-text", sourceLength)),
    )

    private fun listItem(
        id: String,
        taskState: TaskListState,
        text: String,
        sourceLength: Int,
    ) = ListItemBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, sourceLength),
        sourceMarker = "-",
        taskState = taskState,
        childBlocks = persistentListOf(paragraph(text, "$id-text", sourceLength)),
    )

    private fun tableRow(
        id: String,
        isHeader: Boolean,
        first: String,
        second: String,
        sourceLength: Int,
    ) = TableRowBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, sourceLength),
        isHeader = isHeader,
        cells = persistentListOf(
            TableCellBlock(
                BlockId("$id-0"),
                SourceRange(0, sourceLength),
                InlineContent.plain(first),
            ),
            TableCellBlock(
                BlockId("$id-1"),
                SourceRange(0, sourceLength),
                InlineContent.plain(second),
            ),
        ),
    )
}
