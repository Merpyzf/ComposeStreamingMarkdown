package com.zhijian.composestreamingmarkdown.core

import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownSafetyTest {
    @Test
    fun `source preflight accepts the boundary and rejects the next UTF-16 unit`() {
        val policy = StreamingMarkdownSafetyPolicy(
            maxSourceUtf16Units = 8,
            maxLineUtf16Units = 8,
        )

        assertNull(inspectMarkdownSourceSafety("12345678", policy))
        val violation = requireNotNull(inspectMarkdownSourceSafety("123456789", policy))
        assertEquals(MarkdownLimitKind.SourceUtf16Units, violation.kind)
        assertEquals(9, violation.actual)
    }

    @Test
    fun `source preflight reports an overlong line without including its content`() {
        val policy = StreamingMarkdownSafetyPolicy(maxLineUtf16Units = 4)
        val violation = requireNotNull(inspectMarkdownSourceSafety("safe\n12345\nend", policy))

        assertEquals(MarkdownLimitKind.LineUtf16Units, violation.kind)
        assertEquals(SourceRange(5, 10), violation.sourceRange)
        assertEquals(5, violation.actual)
    }

    @Test
    fun `document traversal and plain text serialization stay bounded for hostile depth`() {
        val document = deeplyNestedQuoteDocument(depth = 256, text = "leaf")

        assertEquals(257, document.allBlocks().count())
        assertEquals(257, document.safetyStats().maximumDepth)
        val serialized = MarkdownPlainTextSerializer.serialize(document)
        assertTrue(serialized.endsWith("leaf"))
        assertEquals(32, serialized.count { it == '>' })
    }

    @Test
    fun `post parse budget falls back to the complete readable source`() {
        val source = "first\n\nsecond"
        val document = MarkdownDocument.of(
            blocks = listOf(
                paragraphDocument("first", "one").blocks.single(),
                ParagraphBlock(
                    id = BlockId("two"),
                    sourceRange = SourceRange(7, source.length),
                    content = InlineContent.of(
                        listOf(
                            MarkdownInline(
                                sourceRange = SourceRange(7, source.length),
                                renderedRange = RenderedRange(0, 6),
                                text = "second",
                            ),
                        ),
                    ),
                ),
            ),
            sourceLength = source.length,
        )

        val safe = enforceMarkdownDocumentSafety(
            source,
            document,
            StreamingMarkdownSafetyPolicy(maxBlocks = 1),
        )
        val fallback = safe.blocks.single() as UnsupportedBlock

        assertEquals(source, fallback.fallbackText)
        assertEquals("safety_blockcount", fallback.syntaxName)
    }

    @Test
    fun `post parse violation preserves document order across link and code kinds`() {
        val link = ParagraphBlock(
            id = BlockId("first-link"),
            sourceRange = SourceRange(0, 4),
            content = InlineContent.of(
                listOf(
                    MarkdownInline(
                        sourceRange = SourceRange(0, 4),
                        renderedRange = RenderedRange(0, 4),
                        text = "link",
                        styles = InlineStyleSet(link = MarkdownLink("12345678")),
                    ),
                ),
            ),
        )
        val code = CodeBlock(
            id = BlockId("second-code"),
            sourceRange = SourceRange(5, 15),
            codeSourceRange = SourceRange(5, 15),
            code = "1234567890",
        )
        val violation = requireNotNull(
            MarkdownDocument.of(listOf(link, code), sourceLength = 15).firstSafetyViolation(
                StreamingMarkdownSafetyPolicy(
                    maxCodeBlockUtf16Units = 3,
                    maxLinkDestinationUtf16Units = 3,
                ),
            ),
        )

        assertEquals(MarkdownLimitKind.LinkDestinationUtf16Units, violation.kind)
        assertEquals(8, violation.actual)
        assertEquals(SourceRange(0, 4), violation.sourceRange)
    }

    @Test
    fun `post parse violation reports the first code rather than the largest code`() {
        val first = CodeBlock(
            id = BlockId("first-code"),
            sourceRange = SourceRange(0, 4),
            codeSourceRange = SourceRange(0, 4),
            code = "1234",
        )
        val second = CodeBlock(
            id = BlockId("largest-code"),
            sourceRange = SourceRange(5, 14),
            codeSourceRange = SourceRange(5, 14),
            code = "123456789",
        )
        val violation = requireNotNull(
            MarkdownDocument.of(listOf(first, second), sourceLength = 14).firstSafetyViolation(
                StreamingMarkdownSafetyPolicy(maxCodeBlockUtf16Units = 3),
            ),
        )

        assertEquals(MarkdownLimitKind.CodeBlockUtf16Units, violation.kind)
        assertEquals(4, violation.actual)
        assertEquals(SourceRange(0, 4), violation.sourceRange)
    }

    @Test
    fun `structural fingerprint does not reveal same-shaped text content`() {
        val first = paragraphDocument("secret-a")
        val second = paragraphDocument("secret-b")
        val different = MarkdownDocument.of(
            listOf(
                BlockQuoteBlock(
                    id = BlockId("quote"),
                    sourceRange = SourceRange(0, 8),
                    childBlocks = persistentListOf(second.blocks.single()),
                ),
            ),
            8,
        )

        assertEquals(first.safetyStats().structuralFingerprint, second.safetyStats().structuralFingerprint)
        assertNotEquals(first.safetyStats().structuralFingerprint, different.safetyStats().structuralFingerprint)
        assertTrue(first.safetyStats().structuralFingerprint.matches(Regex("[0-9a-f]{64}")))
    }

    private fun deeplyNestedQuoteDocument(depth: Int, text: String): MarkdownDocument {
        var block: MarkdownBlock = paragraphDocument(text, "leaf").blocks.single()
        repeat(depth) { index ->
            block = BlockQuoteBlock(
                id = BlockId("quote-$index"),
                sourceRange = SourceRange(0, text.length),
                childBlocks = persistentListOf(block),
            )
        }
        return MarkdownDocument.of(listOf(block), text.length)
    }
}
