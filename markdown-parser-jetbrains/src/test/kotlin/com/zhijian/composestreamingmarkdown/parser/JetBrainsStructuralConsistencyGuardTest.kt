package com.zhijian.composestreamingmarkdown.parser

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JetBrainsStructuralConsistencyGuardTest {
    @Test
    fun `ordinary token appends never request a canonical structural check`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val source = "ordinary paragraph"
        var previousLength = 0
        var canonicalCalls = 0

        source.indices.forEach { index ->
            val current = source.substring(0, index + 1)
            val result = guard.stabilize(
                request = request(current, previousLength, index.toLong() + 1),
                incremental = paragraph(current),
                canonicalParse = {
                    canonicalCalls += 1
                    paragraph(current)
                },
            )
            assertFalse(result.rebuildStreamingState)
            previousLength = current.length
        }

        assertEquals(0, canonicalCalls)
        assertEquals(0, guard.metrics.structuralChecks)
    }

    @Test
    fun `list checks grow with structural checkpoints instead of token count`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val source = "- first\n\n- second"
        var previousLength = 0
        var canonicalCalls = 0

        source.indices.forEach { index ->
            val current = source.substring(0, index + 1)
            val document = listDocument(current.length)
            guard.stabilize(
                request = request(current, previousLength, index.toLong() + 1),
                incremental = document,
                canonicalParse = {
                    canonicalCalls += 1
                    document
                },
            )
            previousLength = current.length
        }

        assertTrue(canonicalCalls in 1 until source.length)
        assertEquals(canonicalCalls.toLong(), guard.metrics.structuralChecks)
        assertEquals(0, guard.metrics.correctiveRebuilds)
    }

    @Test
    fun `fence language and body tokens do not repeat the opening checkpoint`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val source = "```kotlin\nvalue"
        var previousLength = 0
        var canonicalCalls = 0

        source.indices.forEach { index ->
            val current = source.substring(0, index + 1)
            val document = if (current.length < 3) {
                paragraph(current)
            } else {
                MarkdownDocument.of(
                    listOf(
                        CodeBlock(
                            id = BlockId("code"),
                            sourceRange = SourceRange(0, current.length),
                            codeSourceRange = SourceRange(current.length, current.length),
                            code = "",
                        ),
                    ),
                    current.length,
                )
            }
            guard.stabilize(
                request = request(current, previousLength, index.toLong() + 1),
                incremental = document,
                canonicalParse = {
                    canonicalCalls += 1
                    document
                },
            )
            previousLength = current.length
        }

        assertEquals(2, canonicalCalls)
        assertEquals(2, guard.metrics.fenceChecks)
    }

    @Test
    fun `stable prefix is excluded from subsequent structural probes`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val prefix = "p".repeat(10_000) + "\n\n"
        val firstSource = prefix + "- first"
        val listStart = prefix.length
        val first = documentWithList(firstSource, listStart)
        var fullCanonicalCalls = 0

        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = firstSource,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = first,
            canonicalParse = {
                fullCanonicalCalls += 1
                first
            },
            canonicalWindowParse = { error("initial source must use a full canonical check") },
        )

        val secondSource = firstSource + "\n\n  continuation"
        val second = documentWithList(secondSource, listStart)
        var observedWindowStart = -1
        val localList = MarkdownDocument.of(
            listOf(listBlock("local-list", 0, secondSource.length - listStart)),
            secondSource.length - listStart,
        )
        val result = guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 2,
                source = secondSource,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(firstSource.length, secondSource.length),
                ),
            ),
            incremental = second,
            canonicalParse = {
                fullCanonicalCalls += 1
                second
            },
            canonicalWindowParse = { start ->
                observedWindowStart = start
                localList
            },
        )

        assertSame(second, result.document)
        assertFalse(result.rebuildStreamingState)
        assertEquals(listStart, observedWindowStart)
        assertEquals(1, fullCanonicalCalls)
        assertEquals(1, guard.metrics.windowChecks)
        assertEquals(1, guard.metrics.fullCanonicalChecks)
    }

    @Test
    fun `conflated append revision keeps the previous parsed prefix eligible for a window check`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val prefix = "stable\n\n"
        val listStart = prefix.length
        val firstSource = prefix + "- first"
        val first = documentWithList(firstSource, listStart)
        var fullCanonicalCalls = 0
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = firstSource,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = first,
            canonicalParse = {
                fullCanonicalCalls += 1
                first
            },
            canonicalWindowParse = { error("the initial structural check is canonical") },
        )

        val skippedSource = "$firstSource\n"
        val latestSource = "$skippedSource\n  continuation"
        val latest = documentWithList(latestSource, listStart)
        var observedWindowStart = -1
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 3,
                source = latestSource,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(skippedSource.length, latestSource.length),
                ),
            ),
            incremental = latest,
            canonicalParse = {
                fullCanonicalCalls += 1
                latest
            },
            canonicalWindowParse = { start ->
                observedWindowStart = start
                MarkdownDocument.of(
                    listOf(listBlock("b/0:0", 0, latestSource.length - listStart)),
                    latestSource.length - listStart,
                )
            },
        )

        assertEquals(listStart, observedWindowStart)
        assertEquals(1, fullCanonicalCalls)
        assertEquals(1, guard.metrics.windowChecks)
        assertEquals(1, guard.metrics.fullCanonicalChecks)
    }

    @Test
    fun `adjacent unordered and ordered lists are not treated as a split loose list`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val firstSource = "- unordered\n\n1. ordered\n\ntail"
        val first = mixedListDocument(firstSource)
        var canonicalCalls = 0
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = firstSource,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = first,
            canonicalParse = {
                canonicalCalls += 1
                first
            },
        )

        val secondSource = "$firstSource text"
        val second = mixedListDocument(secondSource)
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 2,
                source = secondSource,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(firstSource.length, secondSource.length),
                ),
            ),
            incremental = second,
            canonicalParse = {
                canonicalCalls += 1
                second
            },
        )

        assertEquals(1, canonicalCalls)
        assertEquals(1, guard.metrics.structuralChecks)
    }

    @Test
    fun `one large append cannot hide an escaped list descendant beyond a fixed root lookback`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val firstSource = "- item"
        val first = listDocument(firstSource.length)
        var canonicalCalls = 0
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = firstSource,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = first,
            canonicalParse = {
                canonicalCalls += 1
                first
            },
        )

        val appended = buildString {
            repeat(8) { index -> append("\n\n    escaped-$index") }
        }
        val secondSource = firstSource + appended
        val escapedRoots = List(8) { index ->
            val text = "    escaped-$index"
            val start = secondSource.indexOf(text)
            ParagraphBlock(
                id = BlockId("escaped/$index"),
                sourceRange = SourceRange(start, start + text.length),
                content = InlineContent.plain(text.trim(), sourceStart = start + 4),
            )
        }
        val split = MarkdownDocument.of(
            listOf(listBlock("list", 0, firstSource.length)) + escapedRoots,
            secondSource.length,
        )
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 2,
                source = secondSource,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(firstSource.length, secondSource.length),
                ),
            ),
            incremental = split,
            canonicalParse = {
                canonicalCalls += 1
                split
            },
        )

        assertEquals(2, canonicalCalls)
        assertEquals(1, guard.metrics.nestedContainerChecks)
    }

    @Test
    fun `mismatched structural window replaces only the tail without a second full parse`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val prefix = "stable paragraph\n\n"
        val listStart = prefix.length
        val firstSource = prefix + "- one"
        val first = MarkdownDocument.of(
            listOf(
                ParagraphBlock(
                    id = BlockId("b/0:0"),
                    sourceRange = SourceRange(0, prefix.length - 2),
                    content = InlineContent.plain("stable paragraph"),
                ),
                listBlock("b/$listStart:0", listStart, firstSource.length),
            ),
            firstSource.length,
        )
        var fullCanonicalCalls = 0
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = firstSource,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = first,
            canonicalParse = {
                fullCanonicalCalls += 1
                first
            },
            canonicalWindowParse = { error("initial check must cover the full source") },
        )

        val secondSource = "$firstSource\n\n- two"
        val secondListStart = secondSource.lastIndexOf("- two")
        val splitIncremental = MarkdownDocument.of(
            listOf(
                first.blocks.first(),
                listBlock("b/$listStart:0", listStart, firstSource.length),
                listBlock("b/$secondListStart:0", secondListStart, secondSource.length),
            ),
            secondSource.length,
        )
        val localCanonical = MarkdownDocument.of(
            listOf(listBlock("b/0:0", 0, secondSource.length - listStart)),
            secondSource.length - listStart,
        )
        val result = guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 2,
                source = secondSource,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(firstSource.length, secondSource.length),
                ),
            ),
            incremental = splitIncremental,
            canonicalParse = {
                fullCanonicalCalls += 1
                error("a safe local correction must not reparse the stable prefix")
            },
            canonicalWindowParse = { start ->
                assertEquals(listStart, start)
                localCanonical
            },
        )

        assertTrue(result.rebuildStreamingState)
        assertEquals(2, result.document.blocks.size)
        assertSame(first.blocks.first(), result.document.blocks.first())
        assertEquals(BlockId("b/$listStart:0"), result.document.blocks.last().id)
        assertEquals(SourceRange(listStart, secondSource.length), result.document.blocks.last().sourceRange)
        assertEquals(1, fullCanonicalCalls)
        assertEquals(1, guard.metrics.correctiveRebuilds)
        assertEquals(1, guard.metrics.windowChecks)
        assertEquals(1, guard.metrics.fullCanonicalChecks)
        assertEquals(
            maxOf(firstSource.length, secondSource.length - listStart),
            guard.metrics.maxCheckedSourceLength,
        )
    }

    @Test
    fun `mismatched loose list is replaced before publication and requests one rebuild`() {
        val guard = JetBrainsStructuralConsistencyGuard(nanoTime = { 10L })
        val source = "- one\n\n- two"
        val incremental = MarkdownDocument.of(
            listOf(
                listBlock("list/0", 0, 5),
                listBlock("list/7", 7, source.length),
            ),
            source.length,
        )
        val canonical = MarkdownDocument.of(
            listOf(listBlock("list/0", 0, source.length)),
            source.length,
        )

        val result = guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = source,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = incremental,
            canonicalParse = { canonical },
        )

        assertSame(canonical, result.document)
        assertTrue(result.rebuildStreamingState)
        assertEquals(1, guard.metrics.correctiveRebuilds)
        assertEquals(1, guard.metrics.looseListChecks)
        assertEquals(source.length, guard.metrics.maxCheckedSourceLength)
    }

    @Test
    fun `terminal-only structural correction is diagnosed`() {
        val guard = JetBrainsStructuralConsistencyGuard()
        val source = "Title\n---"
        val paragraph = paragraph(source)
        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 1,
                source = source,
                mutation = MarkdownSourceMutation.Initial,
            ),
            incremental = paragraph,
            canonicalParse = { paragraph },
        )
        val heading = MarkdownDocument.of(
            listOf(
                HeadingBlock(
                    id = BlockId("paragraph"),
                    sourceRange = SourceRange(0, source.length),
                    level = 2,
                    content = InlineContent.plain("Title"),
                ),
            ),
            source.length,
        )

        guard.stabilize(
            request = MarkdownParseRequest(
                sessionId = "session",
                revision = 2,
                source = source,
                mutation = MarkdownSourceMutation.Reparse,
                finalization = MarkdownParseFinalization.Complete,
            ),
            incremental = heading,
            canonicalParse = { error("terminal input is already canonical") },
        )

        assertEquals(1, guard.metrics.terminalChecks)
        assertEquals(1, guard.metrics.unexpectedTerminalCorrections)
    }

    private fun request(
        source: String,
        previousLength: Int,
        revision: Long,
    ): MarkdownParseRequest = MarkdownParseRequest(
        sessionId = "session",
        revision = revision,
        source = source,
        mutation = if (previousLength == 0) {
            MarkdownSourceMutation.Initial
        } else {
            MarkdownSourceMutation.Append(SourceRange(previousLength, source.length))
        },
    )

    private fun paragraph(source: String): MarkdownDocument = MarkdownDocument.of(
        listOf(
            ParagraphBlock(
                id = BlockId("paragraph"),
                sourceRange = SourceRange(0, source.length),
                content = InlineContent.plain(source),
            ),
        ),
        source.length,
    )

    private fun listDocument(sourceLength: Int): MarkdownDocument = MarkdownDocument.of(
        listOf(listBlock("list", 0, sourceLength)),
        sourceLength,
    )

    private fun documentWithList(source: String, listStart: Int): MarkdownDocument =
        MarkdownDocument.of(
            listOf(
                ParagraphBlock(
                    id = BlockId("prefix"),
                    sourceRange = SourceRange(0, listStart - 2),
                    content = InlineContent.plain(source.substring(0, listStart - 2)),
                ),
                listBlock("list", listStart, source.length),
            ),
            source.length,
        )

    private fun listBlock(id: String, start: Int, endExclusive: Int): ListBlock = ListBlock(
        id = BlockId(id),
        sourceRange = SourceRange(start, endExclusive),
        listKind = MarkdownListKind.Unordered,
        items = persistentListOf(),
    )

    private fun mixedListDocument(source: String): MarkdownDocument {
        val orderedStart = source.indexOf("1. ordered")
        val tailStart = source.indexOf("tail")
        return MarkdownDocument.of(
            listOf(
                ListBlock(
                    id = BlockId("b/0:0"),
                    sourceRange = SourceRange(0, orderedStart - 2),
                    listKind = MarkdownListKind.Unordered,
                    items = persistentListOf(),
                ),
                ListBlock(
                    id = BlockId("b/$orderedStart:0"),
                    sourceRange = SourceRange(orderedStart, tailStart - 2),
                    listKind = MarkdownListKind.Ordered,
                    items = persistentListOf(),
                ),
                ParagraphBlock(
                    id = BlockId("b/$tailStart:0"),
                    sourceRange = SourceRange(tailStart, source.length),
                    content = InlineContent.plain(
                        text = source.substring(tailStart),
                        sourceStart = tailStart,
                    ),
                ),
            ),
            source.length,
        )
    }
}
