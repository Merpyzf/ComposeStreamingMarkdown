package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineMathNormalizerTest {
    @Test
    fun `inline math has atomic layout text and original latex semantics`() {
        val source = "before ${'$'}x^2${'$'} after"
        val original = InlineContent.of(
            listOf(
                MarkdownInline(
                    sourceRange = SourceRange(0, source.length),
                    renderedRange = RenderedRange(0, source.length),
                    text = source,
                ),
            ),
        )

        val result = normalizeInlineMath(original, source, MarkdownMathScanner().scan(source))

        assertEquals("before ${INLINE_MATH_PLACEHOLDER} after", result.renderedText)
        assertEquals("before x^2 after", result.semanticText)
        val math = result.nodes.single { it.kind == InlineKind.Math }
        assertEquals("x^2", math.semanticText)
        assertTrue(math.embeddedContent is InlineEmbeddedContent.Math)
    }
}
