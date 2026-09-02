package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontWeight
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownAnnotatedTextTest {
    @Test
    fun `shared cache reuses premeasured table annotation until content identity changes`() {
        val cache = MarkdownAnnotatedContentCache()
        val blockId = BlockId("table/cell")
        val content = InlineContent.plain("stable cell")
        val theme = MarkdownTheme()

        val premeasured = cache.resolve(blockId, content, theme, MarkdownInteractionHandler.None)
        val rendered = cache.resolve(blockId, content, theme, MarkdownInteractionHandler.None)
        val replaced = cache.resolve(
            blockId,
            InlineContent.plain("stable cell"),
            theme,
            MarkdownInteractionHandler.None,
        )

        assertSame(premeasured, rendered)
        assertNotSame(rendered, replaced)
    }

    @Test
    fun `nested style runs and links compile without changing semantic text`() {
        val link = MarkdownLink("https://example.com", "Example")
        val content = InlineContent.of(
            listOf(
                run("bold", 0, InlineStyleSet(isStrong = true, isEmphasis = true)),
                run(" ", 4),
                run("link", 5, InlineStyleSet(link = link)),
                run(" ", 9),
                run("code", 10, InlineStyleSet(isCode = true)),
            ),
        )
        val clicked = mutableListOf<MarkdownLink>()
        val handler = object : MarkdownInteractionHandler {
            override fun onLinkClick(link: MarkdownLink) {
                clicked += link
            }
        }

        val annotated = buildMarkdownAnnotatedString(content, MarkdownTheme(), handler)

        assertEquals("bold link code", annotated.text)
        assertTrue(
            annotated.spanStyles.any { range ->
                range.start == 0 && range.end == 4 && range.item.fontWeight == FontWeight.Bold
            },
        )
        val annotation = annotated.getLinkAnnotations(0, annotated.length).single().item
        assertTrue(annotation is LinkAnnotation.Clickable)
        annotation.linkInteractionListener?.onClick(annotation)
        assertEquals(listOf(link), clicked)
    }

    private fun run(
        text: String,
        start: Int,
        styles: InlineStyleSet = InlineStyleSet(),
    ) = MarkdownInline(
        sourceRange = SourceRange(start, start + text.length),
        renderedRange = RenderedRange(start, start + text.length),
        text = text,
        styles = styles,
    )
}
