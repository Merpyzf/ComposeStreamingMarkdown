package com.zhijian.composestreamingmarkdown.compose

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlockType
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.ThematicBreakBlock
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.collections.immutable.persistentListOf

class MarkdownSelectionGroupingTest {
    @Test
    fun `adjacent text shares one region while excluded blocks split boundaries`() {
        val blocks = listOf(
            paragraph("first", "p1"),
            heading("second", "h1"),
            UnsupportedBlock(
                BlockId("fallback"),
                SourceRange(0, 4),
                fallbackText = "html",
                syntaxName = "html",
            ),
            ThematicBreakBlock(BlockId("break"), SourceRange(0, 1)),
            paragraph("third", "p2"),
        )

        val groups = buildSelectionRenderGroups(
            blocks = blocks,
            rendererRegistry = BlockRendererRegistry.default(),
            revealBackend = DrawPhaseTextRevealBackend,
            selectionEnabled = true,
        )

        assertEquals(3, groups.size)
        assertEquals(MarkdownBlockSelectionMode.AdjacentText, groups[0].selectionMode)
        assertEquals(listOf("p1", "h1", "fallback"), groups[0].blocks.map { it.block.id.value })
        assertEquals(MarkdownBlockSelectionMode.Excluded, groups[1].selectionMode)
        assertEquals(MarkdownBlockSelectionMode.AdjacentText, groups[2].selectionMode)
    }

    @Test
    fun `platform backend and inline objects never silently enter native selection`() {
        val plain = paragraph("plain", "plain")
        val inlineMath = ParagraphBlock(
            id = BlockId("inline-math"),
            sourceRange = SourceRange(0, 3),
            content = InlineContent.of(
                listOf(
                    MarkdownInline(
                        sourceRange = SourceRange(0, 3),
                        renderedRange = RenderedRange(0, 1),
                        text = "\uFFFC",
                        semanticRange = RenderedRange(0, 1),
                        semanticText = "x",
                        kind = InlineKind.Math,
                        embeddedContent = InlineEmbeddedContent.Math(
                            latex = "x",
                            expressionSourceRange = SourceRange(1, 2),
                            delimiter = MarkdownMathDelimiter.DollarInline,
                        ),
                    ),
                ),
            ),
        )

        val platformGroups = buildSelectionRenderGroups(
            listOf(plain),
            BlockRendererRegistry.default(),
            AndroidDynamicLayoutTextRevealBackend,
            selectionEnabled = true,
        )
        val inlineGroups = buildSelectionRenderGroups(
            listOf(inlineMath),
            BlockRendererRegistry.default(),
            DrawPhaseTextRevealBackend,
            selectionEnabled = true,
        )

        assertEquals(MarkdownBlockSelectionMode.Excluded, platformGroups.single().selectionMode)
        assertEquals(MarkdownBlockSelectionMode.Excluded, inlineGroups.single().selectionMode)
        assertEquals(TextSelectionCapability.ComposeNative, DrawPhaseTextRevealBackend.textSelectionCapability)
        assertEquals(TextSelectionCapability.ComposeNative, ExactMaskDrawPhaseTextRevealBackend.textSelectionCapability)
        assertEquals(TextSelectionCapability.Unsupported, AndroidDynamicLayoutTextRevealBackend.textSelectionCapability)
    }

    @Test
    fun `list quote and code own independent regions while custom renderers default excluded`() {
        val list = ListBlock(
            id = BlockId("list"),
            sourceRange = SourceRange(0, 4),
            listKind = MarkdownListKind.Unordered,
            items = persistentListOf(
                ListItemBlock(
                    id = BlockId("item"),
                    sourceRange = SourceRange(0, 4),
                    sourceMarker = "-",
                    childBlocks = persistentListOf(paragraph("item", "item-text")),
                ),
            ),
        )
        val quote = BlockQuoteBlock(
            id = BlockId("quote"),
            sourceRange = SourceRange(0, 5),
            childBlocks = persistentListOf(paragraph("quote", "quote-text")),
        )
        val code = CodeBlock(
            id = BlockId("code"),
            sourceRange = SourceRange(0, 4),
            codeSourceRange = SourceRange(0, 4),
            code = "code",
        )

        val defaultGroups = buildSelectionRenderGroups(
            blocks = listOf(list, quote, code),
            rendererRegistry = BlockRendererRegistry.default(),
            revealBackend = DrawPhaseTextRevealBackend,
            selectionEnabled = true,
        )
        assertEquals(
            listOf(
                MarkdownBlockSelectionMode.IndependentText,
                MarkdownBlockSelectionMode.IndependentText,
                MarkdownBlockSelectionMode.IndependentText,
            ),
            defaultGroups.map(MarkdownSelectionRenderGroup::selectionMode),
        )

        val customRegistry = BlockRendererRegistry.Builder()
            .register(MarkdownBlockType.Paragraph) { }
            .build()
        val customGroup = buildSelectionRenderGroups(
            blocks = listOf(paragraph("custom", "custom")),
            rendererRegistry = customRegistry,
            revealBackend = DrawPhaseTextRevealBackend,
            selectionEnabled = true,
        )
        assertEquals(MarkdownBlockSelectionMode.Excluded, customGroup.single().selectionMode)
    }

    private fun paragraph(text: String, id: String) = ParagraphBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, text.length),
        content = InlineContent.plain(text),
    )

    private fun heading(text: String, id: String) = HeadingBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, text.length),
        level = 2,
        content = InlineContent.plain(text),
    )
}
