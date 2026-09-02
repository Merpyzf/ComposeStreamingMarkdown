package com.zhijian.composestreamingmarkdown.parser.extensions

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownParseFinalization
import com.zhijian.composestreamingmarkdown.core.MarkdownParseRequest
import com.zhijian.composestreamingmarkdown.core.MarkdownSourceMutation
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingTablePresentationStabilizerTest {
    private val stabilizer = StreamingTablePresentationStabilizer()

    @Test
    fun `literal candidate remains readable before a canonical table exists`() {
        val source = "| A | B |"
        val raw = paragraphDocument(source)

        val stabilized = stabilizer.stabilize(request(source), raw)

        assertSame(raw, stabilized)
        assertEquals(source, stabilized.blocks.single().renderedText)
    }

    @Test
    fun `committed table replaces parser regression and hides an unterminated row`() {
        val committedSource = "| A | B |\n|---|---|"
        val committed = stabilizer.stabilize(
            request(committedSource),
            tableDocument(committedSource, listOf("| A | B |")),
        )
        val partialSource = "$committedSource\n| one"
        val regression = paragraphDocument(partialSource)

        val stabilized = stabilizer.stabilize(
            request(
                partialSource,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(committedSource.length, partialSource.length),
                ),
            ),
            regression,
        )

        val table = stabilized.blocks.single() as TableBlock
        assertSame(committed.blocks.single(), table)
        assertEquals(1, table.rows.size)
        assertTrue("one" !in table.semanticText)
        assertEquals(1, stabilizer.metrics.preventedTypeRegressions)
        assertEquals(1, stabilizer.metrics.hiddenTailRevisions)
    }

    @Test
    fun `parser supplied partial row is trimmed and newline commits it atomically`() {
        val committedSource = "| A | B |\n|---|---|"
        val committed = stabilizer.stabilize(
            request(committedSource),
            tableDocument(committedSource, listOf("| A | B |")),
        ).blocks.single() as TableBlock
        val partialSource = "$committedSource\n| one | tw"
        val partial = stabilizer.stabilize(
            request(
                partialSource,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(committedSource.length, partialSource.length),
                ),
            ),
            tableDocument(partialSource, listOf("| A | B |", "| one | tw")),
        ).blocks.single() as TableBlock

        assertSame(committed, partial)
        assertEquals(1, partial.rows.size)

        val completedSource = "$partialSource |\n"
        val completed = stabilizer.stabilize(
            request(
                completedSource,
                revision = 3,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(partialSource.length, completedSource.length),
                ),
            ),
            tableDocument(completedSource, listOf("| A | B |", "| one | tw |")),
        ).blocks.single() as TableBlock

        assertEquals(2, completed.rows.size)
        assertSame(committed.rows.first(), completed.rows.first())
        assertEquals(listOf("one", "tw"), completed.rows.last().cells.map { it.renderedText })
        assertEquals(1, stabilizer.metrics.committedBodyRows)
    }

    @Test
    fun `complete and cancel publish the canonical unterminated final row`() {
        listOf(
            MarkdownParseFinalization.Complete,
            MarkdownParseFinalization.Cancel,
        ).forEach { finalization ->
            stabilizer.reset()
            val committedSource = "| A | B |\n|---|---|"
            stabilizer.stabilize(
                request(committedSource),
                tableDocument(committedSource, listOf("| A | B |")),
            )
            val finalSource = "$committedSource\n| one | two |"
            val canonical = tableDocument(
                finalSource,
                listOf("| A | B |", "| one | two |"),
            )

            val finalized = stabilizer.stabilize(
                request(
                    finalSource,
                    revision = 2,
                    mutation = MarkdownSourceMutation.Append(
                        SourceRange(committedSource.length, finalSource.length),
                    ),
                    finalization = finalization,
                ),
                canonical,
            )

            assertSame(canonical, finalized)
            assertEquals(2, (finalized.blocks.single() as TableBlock).rows.size)
            assertEquals(1, stabilizer.metrics.terminalFlushes)
        }
    }

    @Test
    fun `blank line closes table stabilization and exposes following paragraph`() {
        val tableSource = "| A | B |\n|---|---|\n| one | two |\n"
        stabilizer.stabilize(
            request(tableSource),
            tableDocument(tableSource, listOf("| A | B |", "| one | two |")),
        )
        val source = "$tableSource\nFollowing"
        val table = tableDocument(tableSource, listOf("| A | B |", "| one | two |"))
            .blocks.single()
        val paragraphStart = source.indexOf("Following")
        val canonical = MarkdownDocument.of(
            listOf(
                table,
                ParagraphBlock(
                    id = BlockId("b/$paragraphStart:0"),
                    sourceRange = SourceRange(paragraphStart, source.length),
                    content = InlineContent.plain("Following", paragraphStart),
                ),
            ),
            source.length,
        )

        val stabilized = stabilizer.stabilize(
            request(
                source,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(tableSource.length, source.length),
                ),
            ),
            canonical,
        )

        assertEquals(2, stabilized.blocks.size)
        assertEquals("Following", stabilized.blocks.last().renderedText)
    }

    @Test
    fun `canonical parser closure releases a table without requiring a blank line`() {
        val tableSource = "| A | B |\n|---|---|\n| one | two |\n"
        val initial = tableDocument(tableSource, listOf("| A | B |", "| one | two |"))
        stabilizer.stabilize(request(tableSource), initial)
        val paragraphText = "Following paragraph\n"
        val source = tableSource + paragraphText
        val table = initial.blocks.single() as TableBlock
        val paragraphStart = tableSource.length
        val canonical = MarkdownDocument.of(
            listOf(
                table,
                ParagraphBlock(
                    id = BlockId("b/$paragraphStart:0"),
                    sourceRange = SourceRange(paragraphStart, source.length),
                    content = InlineContent.plain(paragraphText.trimEnd(), paragraphStart),
                ),
            ),
            source.length,
        )

        val stabilized = stabilizer.stabilize(
            request(
                source,
                revision = 2,
                mutation = MarkdownSourceMutation.Append(
                    SourceRange(tableSource.length, source.length),
                ),
            ),
            canonical,
        )

        assertSame(canonical, stabilized)
        assertEquals(listOf("A\tB\none\ttwo", "Following paragraph"),
            stabilized.blocks.map { it.renderedText })
    }

    @Test
    fun `non prefix replacement clears the committed table cycle`() {
        val tableSource = "| A | B |\n|---|---|"
        stabilizer.stabilize(
            request(tableSource),
            tableDocument(tableSource, listOf("| A | B |")),
        )
        val replacement = "ordinary | pipe text"
        val raw = paragraphDocument(replacement)

        val stabilized = stabilizer.stabilize(
            request(
                replacement,
                revision = 2,
                mutation = MarkdownSourceMutation.Replace,
            ),
            raw,
        )

        assertSame(raw, stabilized)
        assertTrue(stabilized.blocks.single() is ParagraphBlock)
    }

    private fun paragraphDocument(source: String): MarkdownDocument = MarkdownDocument.of(
        listOf(
            ParagraphBlock(
                id = BlockId("b/0:0"),
                sourceRange = SourceRange(0, source.length),
                content = InlineContent.plain(source),
            ),
        ),
        source.length,
    )

    private fun tableDocument(source: String, rowSources: List<String>): MarkdownDocument {
        val rows = rowSources.mapIndexed { rowIndex, rowSource ->
            val rowStart = source.indexOf(rowSource)
            val rawCells = rowSource.trim().removePrefix("|").removeSuffix("|").split('|')
            val cells = rawCells.mapIndexed { columnIndex, rawCell ->
                val text = rawCell.trim()
                val cellStart = rowStart + rowSource.indexOf(rawCell)
                TableCellBlock(
                    id = BlockId("b/0:0/$rowStart:$rowIndex/column:$columnIndex"),
                    sourceRange = SourceRange(cellStart, cellStart + rawCell.length),
                    content = InlineContent.plain(text, cellStart + rawCell.indexOf(text)),
                )
            }
            TableRowBlock(
                id = BlockId("b/0:0/$rowStart:$rowIndex"),
                sourceRange = SourceRange(rowStart, rowStart + rowSource.length),
                isHeader = rowIndex == 0,
                cells = cells.toPersistentList(),
            )
        }
        return MarkdownDocument.of(
            listOf(
                TableBlock(
                    id = BlockId("b/0:0"),
                    sourceRange = SourceRange(0, source.length),
                    alignments = persistentListOf(
                        MarkdownTableAlignment.Unspecified,
                        MarkdownTableAlignment.Unspecified,
                    ),
                    rows = rows.toPersistentList(),
                    sourceMarkdown = source,
                ),
            ),
            source.length,
        )
    }

    private fun request(
        source: String,
        revision: Long = 1,
        mutation: MarkdownSourceMutation = MarkdownSourceMutation.Initial,
        finalization: MarkdownParseFinalization = MarkdownParseFinalization.None,
    ) = MarkdownParseRequest(
        sessionId = "table-test",
        revision = revision,
        source = source,
        mutation = mutation,
        finalization = finalization,
    )
}
