package com.zhijian.composestreamingmarkdown.core

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

class DocumentDifferTest {
    private val differ = DocumentDiffer(Locale.US)

    @Test
    fun `new block is inserted and starts at version zero`() {
        val result = differ.diff(MarkdownDocument.Empty, paragraphDocument("Hello"))

        assertTrue(result.changes.single() is BlockChange.Inserted)
        assertEquals(0, result.document.blocks.single().contentVersion)
    }

    @Test
    fun `strict suffix append is classified and increments content version`() {
        val previous = differ.diff(MarkdownDocument.Empty, paragraphDocument("Hello")).document
        val result = differ.diff(previous, paragraphDocument("Hello world"))

        val change = result.changes.single() as BlockChange.AppendedText
        assertEquals(RenderedRange(5, 11), change.appendedRange)
        assertEquals(1, change.current.contentVersion)
    }

    @Test
    fun `replacement and shortening never masquerade as append`() {
        val previous = paragraphDocument("Hello world")

        val replacement = differ.diff(previous, paragraphDocument("Hello there!"))
        val shortening = differ.diff(previous, paragraphDocument("Hello"))

        assertEquals(
            ReplacementReason.NonPrefixText,
            (replacement.changes.single() as BlockChange.Replaced).reason,
        )
        assertEquals(
            ReplacementReason.Shortened,
            (shortening.changes.single() as BlockChange.Replaced).reason,
        )
    }

    @Test
    fun `prefix whose existing style changes is a structural replacement`() {
        val previous = paragraphDocument("Hello")
        val current = paragraphDocument(
            "Hello world",
            styles = InlineStyleSet(isEmphasis = true),
        )

        val change = differ.diff(previous, current).changes.single() as BlockChange.Replaced

        assertEquals(ReplacementReason.PrefixStructureChanged, change.reason)
    }

    @Test
    fun `extending an existing grapheme is not a safe visible append`() {
        val previous = paragraphDocument("👨")
        val current = paragraphDocument("👨‍👩")

        assertTrue(differ.diff(previous, current).changes.single() is BlockChange.Replaced)
    }

    @Test
    fun `unchanged parser output reuses the stable block object`() {
        val previous = paragraphDocument("stable")
        val reparsed = paragraphDocument("stable")

        val result = differ.diff(previous, reparsed)

        assertSame(previous.blocks.single(), result.document.blocks.single())
        assertNotSame(reparsed.blocks.single(), result.document.blocks.single())
    }

    @Test
    fun `nested list tail append versions only the text leaf`() {
        fun document(text: String): MarkdownDocument {
            val paragraph = ParagraphBlock(
                id = BlockId("list/0/item/0/text"),
                sourceRange = SourceRange(2, 2 + text.length),
                content = InlineContent.plain(text, sourceStart = 2),
            )
            val item = ListItemBlock(
                id = BlockId("list/0/item/0"),
                sourceRange = SourceRange(0, 2 + text.length),
                sourceMarker = "-",
                childBlocks = persistentListOf(paragraph),
            )
            return MarkdownDocument.of(
                blocks = listOf(
                    ListBlock(
                        id = BlockId("list/0"),
                        sourceRange = SourceRange(0, 2 + text.length),
                        listKind = MarkdownListKind.Unordered,
                        items = persistentListOf(item),
                    ),
                ),
                sourceLength = 2 + text.length,
            )
        }

        val previous = differ.diff(MarkdownDocument.Empty, document("one")).document
        val result = differ.diff(previous, document("one more"))

        val append = result.changes.filterIsInstance<BlockChange.AppendedText>().single()
        assertEquals(BlockId("list/0/item/0/text"), append.blockId)
        assertEquals(1, append.current.contentVersion)
        assertTrue(
            result.changes.any {
                it is BlockChange.Unchanged && it.blockId == BlockId("list/0")
            },
        )
        assertEquals(0, result.document.blocks.single().contentVersion)
    }

    @Test
    fun `appending a list item inserts only the new item subtree`() {
        val previous = differ.diff(
            MarkdownDocument.Empty,
            listWithItems(listOf("one")),
        ).document

        val result = differ.diff(previous, listWithItems(listOf("one", "two")))

        assertTrue(result.changes.any {
            it is BlockChange.Unchanged && it.blockId == BlockId("list")
        })
        assertTrue(result.changes.any {
            it is BlockChange.Inserted && it.blockId == BlockId("list/item/1")
        })
        assertTrue(result.changes.none {
            it is BlockChange.Replaced &&
                (it.blockId == BlockId("list") || it.blockId == BlockId("list/item/0"))
        })
        assertSame(
            (previous.blocks.single() as ListBlock).items.first(),
            (result.document.blocks.single() as ListBlock).items.first(),
        )
    }

    @Test
    fun `appending list item and quote children preserves existing container identity`() {
        val oldListItem = listItemWithChildren(listOf("first"))
        val newListItem = listItemWithChildren(listOf("first", "second"))
        val oldQuote = quoteWithChildren(listOf("first"))
        val newQuote = quoteWithChildren(listOf("first", "second"))
        val previous = differ.diff(
            MarkdownDocument.Empty,
            MarkdownDocument.of(listOf(oldListItem, oldQuote), sourceLength = 64),
        ).document

        val result = differ.diff(
            previous,
            MarkdownDocument.of(listOf(newListItem, newQuote), sourceLength = 64),
        )

        assertTrue(result.changes.any {
            it is BlockChange.Unchanged && it.blockId == BlockId("item")
        })
        assertTrue(result.changes.any {
            it is BlockChange.Unchanged && it.blockId == BlockId("quote")
        })
        assertTrue(result.changes.none {
            it is BlockChange.Replaced &&
                (it.blockId == BlockId("item") || it.blockId == BlockId("quote"))
        })
    }

    @Test
    fun `source marker metadata change keeps the same visual container version`() {
        val previous = differ.diff(
            MarkdownDocument.Empty,
            listDocument(sourceMarker = "-"),
        ).document

        val result = differ.diff(previous, listDocument(sourceMarker = "*"))
        val item = (result.document.blocks.single() as ListBlock).items.single()

        assertEquals("*", item.sourceMarker)
        assertEquals(0, item.contentVersion)
        assertTrue(
            result.changes.any {
                it is BlockChange.Unchanged && it.blockId == item.id
            },
        )
    }

    @Test
    fun `task state change remains a visual structure replacement`() {
        val previous = differ.diff(
            MarkdownDocument.Empty,
            listDocument(taskState = TaskListState.Unchecked),
        ).document

        val change = differ.diff(
            previous,
            listDocument(taskState = TaskListState.Checked),
        ).changes.filterIsInstance<BlockChange.Replaced>().single()

        assertEquals(BlockId("list/0/item/0"), change.blockId)
        assertEquals(ReplacementReason.ContainerStructureChanged, change.reason)
    }

    @Test
    fun `ordered list start change remains a visual structure replacement`() {
        val previous = differ.diff(
            MarkdownDocument.Empty,
            listDocument(listKind = MarkdownListKind.Ordered, startNumber = 3),
        ).document

        val change = differ.diff(
            previous,
            listDocument(listKind = MarkdownListKind.Ordered, startNumber = 8),
        ).changes.filterIsInstance<BlockChange.Replaced>().single()

        assertEquals(BlockId("list/0"), change.blockId)
        assertEquals(ReplacementReason.ContainerStructureChanged, change.reason)
    }

    @Test
    fun `tail block structural reinterpretation is replacement with stable identity`() {
        val previous = paragraphDocument("title", id = "b/0:0")
        val heading = MarkdownDocument.of(
            blocks = listOf(
                HeadingBlock(
                    id = BlockId("b/0:0"),
                    sourceRange = SourceRange(0, 7),
                    level = 1,
                    content = InlineContent.plain("title", sourceStart = 2),
                ),
            ),
            sourceLength = 7,
        )

        val change = differ.diff(previous, heading).changes.single() as BlockChange.Replaced

        assertEquals(ReplacementReason.DifferentType, change.reason)
    }

    @Test
    fun `changing a link target in the visible prefix is structural replacement`() {
        val previous = paragraphDocument(
            "link",
            styles = InlineStyleSet(link = MarkdownLink("https://old.example")),
        )
        val current = paragraphDocument(
            "link suffix",
            styles = InlineStyleSet(link = MarkdownLink("https://new.example")),
        )

        val change = differ.diff(previous, current).changes.single() as BlockChange.Replaced

        assertEquals(ReplacementReason.PrefixStructureChanged, change.reason)
    }

    @Test
    fun `appending a table row inserts only the new row and cells`() {
        val previous = differ.diff(MarkdownDocument.Empty, tableDocument(listOf("h", "one"))).document

        val result = differ.diff(previous, tableDocument(listOf("h", "one", "two")))

        assertTrue(result.changes.any {
            it is BlockChange.Unchanged && it.blockId == BlockId("table")
        })
        assertTrue(result.changes.any {
            it is BlockChange.Inserted && it.blockId == BlockId("table/row/2")
        })
        assertTrue(result.changes.none {
            it is BlockChange.Replaced && it.blockId == BlockId("table/row/1")
        })
    }

    @Test
    fun `table alignment change is structural replacement`() {
        val previous = differ.diff(
            MarkdownDocument.Empty,
            tableDocument(listOf("h", "one"), MarkdownTableAlignment.Left),
        ).document

        val result = differ.diff(
            previous,
            tableDocument(listOf("h", "one"), MarkdownTableAlignment.Right),
        )

        val tableChange = result.changes.filterIsInstance<BlockChange.Replaced>()
            .single { it.blockId == BlockId("table") }
        assertEquals(ReplacementReason.ContainerStructureChanged, tableChange.reason)
    }

    @Test
    fun `changed inline formula cannot masquerade as unchanged placeholder`() {
        fun formula(latex: String): MarkdownDocument {
            val inline = MarkdownInline(
                sourceRange = SourceRange(0, latex.length + 2),
                renderedRange = RenderedRange(0, 1),
                text = "\uFFFC",
                kind = InlineKind.Math,
                semanticRange = RenderedRange(0, latex.length),
                semanticText = latex,
                embeddedContent = InlineEmbeddedContent.Math(
                    latex = latex,
                    expressionSourceRange = SourceRange(1, latex.length + 1),
                    delimiter = MarkdownMathDelimiter.DollarInline,
                ),
            )
            return MarkdownDocument.of(
                listOf(
                    ParagraphBlock(
                        BlockId("formula"),
                        SourceRange(0, latex.length + 2),
                        InlineContent.of(listOf(inline)),
                    ),
                ),
                latex.length + 2,
            )
        }
        val previous = differ.diff(MarkdownDocument.Empty, formula("x")).document

        val change = differ.diff(previous, formula("y")).changes.single() as BlockChange.Replaced

        assertEquals(ReplacementReason.NonPrefixText, change.reason)
    }

    private fun tableDocument(
        values: List<String>,
        alignment: MarkdownTableAlignment = MarkdownTableAlignment.Left,
    ): MarkdownDocument {
        var sourceOffset = 0
        val rows = values.mapIndexed { index, value ->
            val cellStart = sourceOffset
            sourceOffset += value.length + 1
            val cell = TableCellBlock(
                id = BlockId("table/row/$index/cell/0"),
                sourceRange = SourceRange(cellStart, cellStart + value.length),
                content = InlineContent.plain(value, cellStart),
            )
            TableRowBlock(
                id = BlockId("table/row/$index"),
                sourceRange = SourceRange(cellStart, sourceOffset),
                isHeader = index == 0,
                cells = persistentListOf(cell),
            )
        }.toPersistentList()
        return MarkdownDocument.of(
            listOf(
                TableBlock(
                    id = BlockId("table"),
                    sourceRange = SourceRange(0, sourceOffset),
                    alignments = persistentListOf(alignment),
                    rows = rows,
                    sourceMarkdown = values.joinToString("\n"),
                ),
            ),
            sourceOffset,
        )
    }

    private fun listDocument(
        sourceMarker: String = "-",
        taskState: TaskListState = TaskListState.NotTask,
        listKind: MarkdownListKind = MarkdownListKind.Unordered,
        startNumber: Int = 1,
    ): MarkdownDocument {
        val paragraph = ParagraphBlock(
            id = BlockId("list/0/item/0/text"),
            sourceRange = SourceRange(2, 6),
            content = InlineContent.plain("item", sourceStart = 2),
        )
        val item = ListItemBlock(
            id = BlockId("list/0/item/0"),
            sourceRange = SourceRange(0, 6),
            sourceMarker = sourceMarker,
            taskState = taskState,
            childBlocks = persistentListOf(paragraph),
        )
        return MarkdownDocument.of(
            blocks = listOf(
                ListBlock(
                    id = BlockId("list/0"),
                    sourceRange = SourceRange(0, 6),
                    listKind = listKind,
                    startNumber = startNumber,
                    items = persistentListOf(item),
                ),
            ),
            sourceLength = 6,
        )
    }

    private fun listWithItems(values: List<String>): MarkdownDocument {
        val items = values.mapIndexed { index, text ->
            val start = index * 16
            val paragraph = ParagraphBlock(
                id = BlockId("list/item/$index/text"),
                sourceRange = SourceRange(start + 2, start + 2 + text.length),
                content = InlineContent.plain(text, start + 2),
            )
            ListItemBlock(
                id = BlockId("list/item/$index"),
                sourceRange = SourceRange(start, start + 2 + text.length),
                sourceMarker = "-",
                childBlocks = persistentListOf(paragraph),
            )
        }.toPersistentList()
        return MarkdownDocument.of(
            listOf(
                ListBlock(
                    id = BlockId("list"),
                    sourceRange = SourceRange(0, values.size * 16),
                    listKind = MarkdownListKind.Unordered,
                    items = items,
                ),
            ),
            sourceLength = values.size * 16,
        )
    }

    private fun listItemWithChildren(values: List<String>): ListItemBlock = ListItemBlock(
        id = BlockId("item"),
        sourceRange = SourceRange(0, 32),
        sourceMarker = "-",
        childBlocks = values.mapIndexed { index, text ->
            ParagraphBlock(
                id = BlockId("item/text/$index"),
                sourceRange = SourceRange(index * 8, index * 8 + text.length),
                content = InlineContent.plain(text, index * 8),
            )
        }.toPersistentList(),
    )

    private fun quoteWithChildren(values: List<String>): BlockQuoteBlock = BlockQuoteBlock(
        id = BlockId("quote"),
        sourceRange = SourceRange(32, 64),
        childBlocks = values.mapIndexed { index, text ->
            ParagraphBlock(
                id = BlockId("quote/text/$index"),
                sourceRange = SourceRange(32 + index * 8, 32 + index * 8 + text.length),
                content = InlineContent.plain(text, 32 + index * 8),
            )
        }.toPersistentList(),
    )
}
