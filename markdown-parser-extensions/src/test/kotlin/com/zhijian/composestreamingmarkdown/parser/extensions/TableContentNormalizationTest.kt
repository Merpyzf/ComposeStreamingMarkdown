package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import org.junit.Assert.assertEquals
import org.junit.Test

class TableContentNormalizationTest {
    @Test
    fun `table escape is removed inside code while cell padding is trimmed`() {
        val content = InlineContent.of(
            listOf(
                inline(" ", InlineKind.Text, 0, SourceRange(0, 1)),
                inline("a\\|b", InlineKind.Code, 1, SourceRange(1, 7)),
                inline(" ", InlineKind.Text, 5, SourceRange(7, 8)),
            ),
        )

        val normalized = trimTableCellContent(content)

        assertEquals("a|b", normalized.renderedText)
        assertEquals("a|b", normalized.semanticText)
        assertEquals(1, normalized.nodes.size)
        assertEquals(RenderedRange(0, 3), normalized.nodes.single().renderedRange)
        assertEquals(SourceRange(1, 7), normalized.nodes.single().sourceRange)
    }

    @Test
    fun `only one backslash is consumed for a table pipe`() {
        val content = InlineContent.of(
            listOf(inline("a\\\\|b", InlineKind.Code, 0, SourceRange(0, 7))),
        )

        assertEquals("a\\|b", trimTableCellContent(content).renderedText)
    }

    private fun inline(
        text: String,
        kind: InlineKind,
        renderedStart: Int,
        sourceRange: SourceRange,
    ) = MarkdownInline(
        sourceRange = sourceRange,
        renderedRange = RenderedRange(renderedStart, renderedStart + text.length),
        text = text,
        kind = kind,
        styles = InlineStyleSet(isCode = kind == InlineKind.Code),
    )
}
