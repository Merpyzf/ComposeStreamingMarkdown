package com.zhijian.composestreamingmarkdown.compose

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownPresentationIndexTest {
    @Test
    fun `index preserves recursive order and top level ownership`() {
        val paragraph = ParagraphBlock(
            id = BlockId("root/quote/paragraph"),
            sourceRange = SourceRange(0, 4),
            content = InlineContent.plain("text"),
        )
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

        val index = MarkdownPresentationIndex.create(
            MarkdownDocument.of(listOf(quote, code), sourceLength = 8),
        )

        assertEquals(listOf(quote, paragraph, code), index.blocksInDocumentOrder)
        assertSame(paragraph, index.block(paragraph.id))
        assertEquals(quote.id, index.topLevelBlockIdOf(paragraph.id))
        assertEquals(0, index.topLevelOrderOf(paragraph.id))
        assertEquals(1, index.orderOf(paragraph.id))
        assertTrue(code.id in index.codeBlockIds)
        assertTrue(paragraph.id in index)
    }
}
