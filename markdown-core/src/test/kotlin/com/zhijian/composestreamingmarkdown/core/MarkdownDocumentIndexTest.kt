package com.zhijian.composestreamingmarkdown.core

import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownDocumentIndexTest {
    @Test
    fun `index preserves depth first order and top level ownership`() {
        val paragraph = paragraphBlock("root/quote/p", 4, "text")
        val quote = BlockQuoteBlock(
            id = BlockId("root/quote"),
            sourceRange = SourceRange(0, 4),
            childBlocks = persistentListOf(paragraph),
        )
        val code = CodeBlock(
            id = BlockId("root/code"),
            sourceRange = SourceRange(4, 8),
            codeSourceRange = SourceRange(4, 8),
            code = "code",
            language = "kotlin",
            isFenced = true,
        )
        val document = MarkdownDocument.of(listOf(quote, code), sourceLength = 8)

        assertEquals(listOf(quote, paragraph, code), document.index.blocksInDocumentOrder)
        assertSame(paragraph, document.index.block(paragraph.id))
        assertEquals(quote.id, document.index.topLevelBlockIdOf(paragraph.id))
        assertEquals(0, document.index.topLevelOrderOf(paragraph.id))
        assertEquals(1, document.index.orderOf(paragraph.id))
        assertTrue(code.id in document.index.codeBlockIds)
        assertEquals(document.index.blocksInDocumentOrder, document.allBlocks().toList())
    }

    private fun paragraphBlock(id: String, sourceLength: Int, text: String): ParagraphBlock {
        val range = SourceRange(0, sourceLength)
        return ParagraphBlock(
            id = BlockId(id),
            sourceRange = range,
            content = InlineContent.plain(text, sourceStart = 0),
        )
    }
}
