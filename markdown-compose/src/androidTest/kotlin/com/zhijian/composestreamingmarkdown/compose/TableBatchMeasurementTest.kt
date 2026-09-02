package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import java.util.concurrent.atomic.AtomicReference
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TableBatchMeasurementTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun verifiedBatchMatchesEveryLegacyCellAndPreservesStrictAppendCache() {
        val allRows = tableRows(rowCount = 12, columnCount = 4)
        val initial = table(allRows.take(8).toPersistentList())
        val appended = table(allRows)
        val evidence = AtomicReference<BatchEvidence?>()

        composeRule.setContent {
            val density = LocalDensity.current
            val textMeasurer = rememberTextMeasurer()
            val theme = MarkdownTheme()
            val textStyle = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
            val referenceState = StreamingTableLayoutState()
            val candidateState = StreamingTableLayoutState()
            val performanceState = StreamingTableLayoutState()
            val switchedStrategyState = StreamingTableLayoutState()
            val telemetry = TableRowMaterializationTelemetry()
            val annotate: (TableCellBlock) -> MarkdownAnnotatedContent = { cell ->
                buildMarkdownAnnotatedContent(
                    content = cell.content,
                    theme = theme,
                    interactionHandler = MarkdownInteractionHandler.None,
                )
            }
            referenceState.resolve(
                table = initial,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                measurementStrategy = TableCellMeasurementStrategy.IndividualReference,
            )
            val reference = referenceState.resolve(
                table = appended,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                measurementStrategy = TableCellMeasurementStrategy.IndividualReference,
            )
            val candidateInitial = candidateState.resolve(
                table = initial,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                telemetry = telemetry,
                measurementStrategy = TableCellMeasurementStrategy.BatchedExactVerifyAll,
            )
            val candidateMeasuresAfterInitial = candidateState.constrainedMeasureCount
            val candidate = candidateState.resolve(
                table = appended,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                telemetry = telemetry,
                measurementStrategy = TableCellMeasurementStrategy.BatchedExactVerifyAll,
            )
            val candidateMeasuresAfterAppend = candidateState.constrainedMeasureCount
            val completed = candidateState.resolve(
                table = appended,
                phase = StreamingSessionPhase.Completed,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                telemetry = telemetry,
                measurementStrategy = TableCellMeasurementStrategy.BatchedExactVerifyAll,
            )
            performanceState.resolve(
                table = initial,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                measurementStrategy = TableCellMeasurementStrategy.BatchedExact,
            )
            val performance = performanceState.resolve(
                table = appended,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                measurementStrategy = TableCellMeasurementStrategy.BatchedExact,
            )
            switchedStrategyState.resolve(
                table = appended,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                measurementStrategy = TableCellMeasurementStrategy.IndividualReference,
            )
            val switchedStrategy = switchedStrategyState.resolve(
                table = appended,
                phase = StreamingSessionPhase.Streaming,
                viewportWidthPx = 720,
                density = density,
                theme = theme,
                textStyle = textStyle,
                textMeasurer = textMeasurer,
                annotatedContent = annotate,
                measurementStrategy = TableCellMeasurementStrategy.BatchedExact,
            )
            SideEffect {
                evidence.set(
                    BatchEvidence(
                        referenceHeights = reference.rowHeightsPx.copyOf(),
                        referenceOffsets = reference.axisMetrics.prefixOffsetsPx.copyOf(),
                        referenceBatchCount = referenceState.batchMeasureCount,
                        initialHeights = candidateInitial.rowHeightsPx.copyOf(),
                        initialOffsets = candidateInitial.axisMetrics.prefixOffsetsPx.copyOf(),
                        candidateHeights = candidate.rowHeightsPx.copyOf(),
                        candidateOffsets = candidate.axisMetrics.prefixOffsetsPx.copyOf(),
                        completedHeights = completed.rowHeightsPx.copyOf(),
                        performanceHeights = performance.rowHeightsPx.copyOf(),
                        performanceOffsets = performance.axisMetrics.prefixOffsetsPx.copyOf(),
                        performanceVerificationCount = performanceState.batchVerificationCount,
                        switchedStrategyHeights = switchedStrategy.rowHeightsPx.copyOf(),
                        switchedStrategyBatchCount = switchedStrategyState.batchMeasureCount,
                        candidateBatchCount = candidateState.batchMeasureCount,
                        candidateBatchedCellCount = candidateState.batchedCellMeasureCount,
                        candidateMismatchCount = candidateState.batchExactMismatchCount,
                        candidateFallbackCount = candidateState.fallbackCellMeasureCount,
                        firstBatchMismatch = candidateState.firstBatchMismatch,
                        measuresAfterInitial = candidateMeasuresAfterInitial,
                        measuresAfterAppend = candidateMeasuresAfterAppend,
                        measuresAfterComplete = candidateState.constrainedMeasureCount,
                        telemetry = telemetry.snapshot(),
                    ),
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 10_000) { evidence.get() != null }
        val result = requireNotNull(evidence.get())
        assertArrayEquals(result.referenceHeights, result.candidateHeights)
        assertArrayEquals(result.referenceOffsets, result.candidateOffsets)
        assertArrayEquals(result.candidateHeights, result.completedHeights)
        assertArrayEquals(result.referenceHeights, result.performanceHeights)
        assertArrayEquals(result.referenceOffsets, result.performanceOffsets)
        assertArrayEquals(result.referenceHeights, result.switchedStrategyHeights)
        assertArrayEquals(result.initialHeights, result.candidateHeights.copyOf(8))
        assertArrayEquals(result.initialOffsets, result.candidateOffsets.copyOf(9))
        assertEquals(0, result.referenceBatchCount)
        assertEquals(0, result.performanceVerificationCount)
        assertTrue(result.switchedStrategyBatchCount > 0)
        assertTrue(result.candidateBatchCount > 0)
        assertTrue("evidence=$result", result.candidateBatchedCellCount > 0)
        assertEquals("evidence=$result", 0, result.candidateMismatchCount)
        assertTrue(result.candidateFallbackCount >= 4)
        assertTrue(result.measuresAfterAppend > result.measuresAfterInitial)
        assertEquals(result.measuresAfterAppend, result.measuresAfterComplete)
        assertEquals(0L, result.telemetry.batchExactMismatchCount)
        assertTrue(result.telemetry.batchMeasureCount > 0L)
        assertTrue(result.telemetry.batchedCellMeasureCount > 0L)
        assertTrue(result.telemetry.batchVerificationCount > 0L)
        assertTrue(result.telemetry.fallbackCellMeasureCount >= 4L)
    }

    private data class BatchEvidence(
        val referenceHeights: IntArray,
        val referenceOffsets: IntArray,
        val referenceBatchCount: Int,
        val initialHeights: IntArray,
        val initialOffsets: IntArray,
        val candidateHeights: IntArray,
        val candidateOffsets: IntArray,
        val completedHeights: IntArray,
        val performanceHeights: IntArray,
        val performanceOffsets: IntArray,
        val performanceVerificationCount: Int,
        val switchedStrategyHeights: IntArray,
        val switchedStrategyBatchCount: Int,
        val candidateBatchCount: Int,
        val candidateBatchedCellCount: Int,
        val candidateMismatchCount: Int,
        val candidateFallbackCount: Int,
        val firstBatchMismatch: String?,
        val measuresAfterInitial: Int,
        val measuresAfterAppend: Int,
        val measuresAfterComplete: Int,
        val telemetry: TableRowMaterializationTelemetrySnapshot,
    )

    private fun tableRows(rowCount: Int, columnCount: Int): PersistentList<TableRowBlock> {
        val values = listOf(
            InlineContent.plain("compact"),
            InlineContent.plain("中文与 Latin words wrap across two visual lines"),
            InlineContent.plain("مرحبا بالعالم RTL text"),
            InlineContent.plain("emoji 😀👩🏽‍💻 and e\u0301 combining marks"),
            styled("strong text and wrapping content", InlineStyleSet(isStrong = true)),
            styled("inline code sample_12345", InlineStyleSet(isCode = true), InlineKind.Code),
            InlineContent.plain(""),
            InlineContent.plain("line one\nline two"),
            InlineContent.plain("carriage\rreturn"),
            InlineContent.plain("line\u2028separator"),
            InlineContent.plain("paragraph\u2029separator"),
            styled(
                "linked text",
                InlineStyleSet(link = MarkdownLink("https://example.com")),
            ),
            inlineMath(),
        )
        return List(rowCount) { rowIndex ->
            TableRowBlock(
                id = BlockId("batch-row-$rowIndex"),
                sourceRange = SourceRange(rowIndex * 100, rowIndex * 100 + 80),
                isHeader = rowIndex == 0,
                cells = List(columnCount) { columnIndex ->
                    val content = values[(rowIndex * columnCount + columnIndex) % values.size]
                    TableCellBlock(
                        id = BlockId("batch-cell-$rowIndex-$columnIndex"),
                        sourceRange = SourceRange(
                            rowIndex * 100 + columnIndex * 10,
                            rowIndex * 100 + columnIndex * 10 + 8,
                        ),
                        content = content,
                    )
                }.toPersistentList(),
            )
        }.toPersistentList()
    }

    private fun table(rows: PersistentList<TableRowBlock>): TableBlock = TableBlock(
        id = BlockId("batch-table"),
        sourceRange = SourceRange(0, rows.size * 100),
        alignments = List(rows.first().cells.size) { MarkdownTableAlignment.Left }
            .toPersistentList(),
        rows = rows,
        sourceMarkdown = "table",
    )

    private fun styled(
        text: String,
        styles: InlineStyleSet,
        kind: InlineKind = InlineKind.Text,
    ): InlineContent = InlineContent.of(
        listOf(
            MarkdownInline(
                sourceRange = SourceRange(0, text.length),
                renderedRange = RenderedRange(0, text.length),
                text = text,
                kind = kind,
                styles = styles,
            ),
        ),
    )

    private fun inlineMath(): InlineContent = InlineContent.of(
        listOf(
            MarkdownInline(
                sourceRange = SourceRange(0, 5),
                renderedRange = RenderedRange(0, 1),
                text = "\uFFFC",
                kind = InlineKind.Math,
                semanticRange = RenderedRange(0, 3),
                semanticText = "x^2",
                embeddedContent = InlineEmbeddedContent.Math(
                    latex = "x^2",
                    expressionSourceRange = SourceRange(1, 4),
                    delimiter = MarkdownMathDelimiter.DollarInline,
                ),
            ),
        ),
    )
}
