package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMathScannerTest {
    private val scanner = MarkdownMathScanner()

    @Test
    fun `recognizes the four supported delimiter families`() {
        val source = "Inline ${'$'}x + 1${'$'} and \\(y\\).\n\n${'$'}${'$'}\nz^2\n${'$'}${'$'}\n\n\\[w\\]"

        val result = scanner.scan(source)

        assertEquals(4, result.spans.size)
        assertEquals(MarkdownMathDelimiter.DollarInline, result.spans[0].delimiter)
        assertEquals(MarkdownMathDelimiter.Parentheses, result.spans[1].delimiter)
        assertEquals(MarkdownMathDisplayMode.Block, result.spans[2].displayMode)
        assertEquals(MarkdownMathDelimiter.Brackets, result.spans[3].delimiter)
        assertEquals(source.length, result.parsingSource.length)
        assertEquals('\n', result.parsingSource[source.indexOf('\n')])
    }

    @Test
    fun `currency escaped delimiters links and code remain literal`() {
        val source = "Price ${'$'}5 and ${'$'}10, \\${'$'}x${'$'}, `${'$'}code${'$'}`, [x](https://a.test/${'$'}id${'$'})"

        val result = scanner.scan(source)

        assertTrue(result.spans.isEmpty())
        assertEquals(source, result.parsingSource)
    }

    @Test
    fun `math inside fenced code remains literal`() {
        val source = "```kotlin\nval x = \"${'$'}y${'$'}\"\n```\n\n${'$'}real${'$'}"

        val result = scanner.scan(source)

        assertEquals(1, result.spans.size)
        assertEquals("real", source.substring(
            result.spans.single().expressionRange.start,
            result.spans.single().expressionRange.endExclusive,
        ))
    }

    @Test
    fun `unclosed delimiters remain byte for byte literal`() {
        val source = "Still generating ${'$'}x + 1"

        val result = scanner.scan(source)

        assertTrue(result.spans.isEmpty())
        assertEquals(source, result.parsingSource)
    }

    @Test
    fun `plain markdown without a possible delimiter keeps the canonical source instance`() {
        val source = "A long ordinary paragraph with `code`, [links](https://example.test), and no formula."

        val result = scanner.scan(source)

        assertTrue(result.spans.isEmpty())
        assertTrue(result.rejectedRanges.isEmpty())
        assertSame(source, result.parsingSource)
    }

    @Test
    fun `candidate free append scans only the suffix but detects a boundary delimiter`() {
        val plain = scanner.scanAppendAfterCandidateFreePrefix(
            source = "ordinary text continued",
            appendedStart = "ordinary text".length,
        )
        val boundary = scanner.scanAppendAfterCandidateFreePrefix(
            source = "prefix \\(x + 1\\)",
            appendedStart = "prefix \\".length,
        )

        assertTrue(plain.spans.isEmpty())
        assertTrue(!plain.hasPotentialDelimiter)
        assertEquals(1, boundary.spans.size)
        assertEquals(MarkdownMathDelimiter.Parentheses, boundary.spans.single().delimiter)
    }
}
