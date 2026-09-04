package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LongTailRenderingTest {
    @Test
    fun `image failure text keeps both alt text and original URL`() {
        assertEquals(
            "diagram\nhttps://images.example.com/diagram.png",
            imageFallbackText("diagram", "https://images.example.com/diagram.png"),
        )
        assertEquals(
            "https://images.example.com/diagram.png",
            imageFallbackText("", "https://images.example.com/diagram.png"),
        )
    }

    @Test
    fun `inline formula annotation preserves one layout unit and full semantics`() {
        val math = MarkdownInline(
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
        )
        val content = InlineContent.of(listOf(math))

        val result = buildMarkdownAnnotatedContent(
            content,
            MarkdownTheme(),
            MarkdownInteractionHandler.None,
        )

        assertEquals("\uFFFC", result.text.text)
        assertEquals(1, result.inlineObjects.size)
        assertEquals("x^2", (result.inlineObjects.single().content as InlineEmbeddedContent.Math).latex)
        assertEquals("x^2", content.semanticText)
    }

    @Test
    fun `table columns share remaining viewport width without clipping minimums`() {
        val table = twoColumnTable("a", "b")

        val widths = calculateTableColumnWidthsPx(
            table = table,
            viewportWidthPx = 300,
            density = Density(1f),
            theme = MarkdownTheme(),
            textWidth = { 10 },
        )

        assertEquals(listOf(150, 150), widths.toList())
    }

    @Test
    fun `table columns never exceed the configured maximum on wide viewports`() {
        val widths = calculateTableColumnWidthsPx(
            table = twoColumnTable("a", "b"),
            viewportWidthPx = 800,
            density = Density(1f),
            theme = MarkdownTheme(),
            textWidth = { 10 },
        )

        assertEquals(listOf(240, 240), widths.toList())
    }

    @Test
    fun `table rows use the tallest constrained cell plus one shared padding`() {
        val measuredWidths = mutableListOf<Int>()
        val heights = calculateTableRowHeightsPx(
            table = twoColumnTable("a", "b"),
            widthsPx = intArrayOf(100, 200),
            density = Density(1f),
            theme = MarkdownTheme(),
            textHeight = { cell, availableWidth ->
                measuredWidths += availableWidth
                if (cell.id.value == "cell-0") 20 else 30
            },
        )

        assertEquals(listOf(76, 176), measuredWidths)
        assertEquals(listOf(46), heights.toList())
    }

    @Test
    fun `table axis metrics preserve exact row boundaries across strict append`() {
        val initial = TableAxisMetrics.create(
            rowHeightsPx = intArrayOf(10, 20, 30),
            widthIdentity = TableWidthIdentity.create(intArrayOf(100, 200)),
        )

        assertEquals(listOf(0, 10, 30, 60), initial.prefixOffsetsPx.toList())
        assertEquals(0, initial.firstIntersectingRow(9f))
        assertEquals(1, initial.firstIntersectingRow(10f))
        assertEquals(1, initial.endExclusiveFor(10f))
        assertEquals(2, initial.endExclusiveFor(10.1f))

        val widths = TableWidthIdentity.create(intArrayOf(100, 200))
        val unchanged = initial.updated(intArrayOf(10, 20, 30), widths)
        val appended = initial.updated(intArrayOf(10, 20, 30, 40), widths)

        assertSame(initial, unchanged)
        assertEquals(listOf(0, 10, 30, 60, 100), appended.prefixOffsetsPx.toList())
        assertEquals(60, appended.rowStartPx(3))
    }

    @Test
    fun `colliding width hashes still rebuild row offsets`() {
        val firstWidths = intArrayOf(100, 200)
        val secondWidths = intArrayOf(101, 169)
        assertEquals(firstWidths.contentHashCode(), secondWidths.contentHashCode())
        val firstIdentity = TableWidthIdentity.create(firstWidths)
        val secondIdentity = TableWidthIdentity.create(secondWidths)
        assertFalse(firstIdentity == secondIdentity)
        val initial = TableAxisMetrics.create(intArrayOf(10, 20), firstIdentity)

        val changed = initial.updated(intArrayOf(15, 25), secondIdentity)

        assertEquals(listOf(0, 15, 40), changed.prefixOffsetsPx.toList())
        assertTrue(changed !== initial)
    }

    @Test
    fun `visible table rows fall back to all rows until viewport geometry is known`() {
        val metrics = TableAxisMetrics.create(
            IntArray(10) { 10 },
            TableWidthIdentity.create(intArrayOf(100)),
        )
        val telemetry = TableRowMaterializationTelemetry()
        val state = TableVisibleRowWindowState(telemetry = telemetry)

        assertEquals(
            TableRowWindow(firstRow = 0, endExclusive = 10, isFallback = true),
            state.materializedWindow(metrics),
        )
        assertEquals(1L, telemetry.snapshot().fallbackFrameCount)
        assertEquals(1L, telemetry.snapshot().fallbackCount)
        assertEquals(10, telemetry.snapshot().peakWindowRows)

        state.updateViewportBounds(Rect(0f, 100f, 100f, 130f))
        state.updateTableBounds(Rect(0f, 100f, 100f, 200f))

        assertEquals(TableRowWindow(0, 4), state.materializedWindow(metrics))
        assertEquals(1L, telemetry.snapshot().fallbackFrameCount)
        assertEquals(1L, telemetry.snapshot().fallbackCount)
    }

    @Test
    fun `strict row append keeps a known visible window bounded`() {
        val widths = TableWidthIdentity.create(intArrayOf(100))
        val initial = TableAxisMetrics.create(IntArray(5) { 10 }, widths)
        val appended = initial.updated(IntArray(7) { 10 }, widths)
        val telemetry = TableRowMaterializationTelemetry()
        val state = TableVisibleRowWindowState(telemetry = telemetry)
        state.updateViewportBounds(Rect(0f, 100f, 100f, 120f))
        state.updateTableBounds(Rect(0f, 80f, 100f, 130f))

        assertEquals(TableRowWindow(1, 5), state.materializedWindow(initial))
        state.updateTableBounds(Rect(0f, 80f, 100f, 150f))
        assertEquals(TableRowWindow(1, 5), state.materializedWindow(appended))
        assertEquals(0L, telemetry.snapshot().fallbackCount)
        assertEquals(4, telemetry.snapshot().peakWindowRows)
    }

    @Test
    fun `visible table rows prefetch one viewport in the movement direction then settle`() {
        val metrics = TableAxisMetrics.create(
            IntArray(10) { 10 },
            TableWidthIdentity.create(intArrayOf(100)),
        )
        val state = TableVisibleRowWindowState()
        state.materializedWindow(metrics)
        state.updateViewportBounds(Rect(0f, 100f, 100f, 130f))
        state.updateTableBounds(Rect(0f, 100f, 100f, 200f))

        state.updateTableBounds(Rect(0f, 90f, 100f, 190f))
        assertEquals(TableRowWindow(0, 7), state.materializedWindow(metrics))

        state.settle()
        assertEquals(TableRowWindow(0, 5), state.materializedWindow(metrics))

        state.updateTableBounds(Rect(0f, 50f, 100f, 150f))
        state.settle()
        assertEquals(TableRowWindow(4, 9), state.materializedWindow(metrics))
        state.updateTableBounds(Rect(0f, 60f, 100f, 160f))
        assertEquals(TableRowWindow(1, 8), state.materializedWindow(metrics))
    }

    @Test
    fun `table window does not recompose for direction changes within the same visible rows`() {
        val metrics = TableAxisMetrics.create(
            IntArray(10) { 10 },
            TableWidthIdentity.create(intArrayOf(100)),
        )
        val state = TableVisibleRowWindowState()
        state.materializedWindow(metrics)
        state.updateViewportBounds(Rect(0f, 100f, 100f, 129f))
        state.updateTableBounds(Rect(0f, 100f, 100f, 200f))
        state.settle()
        assertEquals(TableRowWindow(0, 4), state.materializedWindow(metrics))

        state.updateTableBounds(Rect(0f, 99f, 100f, 199f))
        assertEquals(TableRowWindow(0, 4), state.materializedWindow(metrics))
        state.updateTableBounds(Rect(0f, 100f, 100f, 200f))
        assertEquals(TableRowWindow(0, 4), state.materializedWindow(metrics))

        state.updateTableBounds(Rect(0f, 90f, 100f, 190f))
        assertEquals(TableRowWindow(0, 7), state.materializedWindow(metrics))
    }

    @Test
    fun `all rows strategy remains an exact rollback path`() {
        val metrics = TableAxisMetrics.create(
            IntArray(10) { 10 },
            TableWidthIdentity.create(intArrayOf(100)),
        )
        val state = TableVisibleRowWindowState(TableRowMaterializationStrategy.AllRows)
        state.updateViewportBounds(Rect(0f, 100f, 100f, 130f))
        state.updateTableBounds(Rect(0f, 50f, 100f, 150f))

        assertEquals(TableRowWindow(0, 10), state.materializedWindow(metrics))
    }

    @Test
    fun `table row strategy is frozen per session`() {
        val resolver = FreezingTableRowMaterializationSessionStrategyResolver()

        assertEquals(
            TableRowMaterializationStrategy.AllRows,
            resolver.resolve("session-a", TableRowMaterializationStrategy.AllRows),
        )
        assertEquals(
            TableRowMaterializationStrategy.AllRows,
            resolver.resolve("session-a", TableRowMaterializationStrategy.VisibleRows),
        )
        assertEquals(
            TableRowMaterializationStrategy.VisibleRows,
            resolver.resolve("session-b", TableRowMaterializationStrategy.VisibleRows),
        )
    }

    @Test
    fun `row height cache identity includes cells even when versions are equal`() {
        val first = oneCellTable("cell-a", "short").rows.single().cells
        val replacement = oneCellTable("cell-b", "a much longer wrapping value").rows.single().cells

        assertFalse(first.sameCellIdentityAndVersions(replacement))
        assertTrue(first.sameCellIdentityAndVersions(first))
    }

    @Test
    fun `table telemetry records effective decisions cell work and accessed bounds`() {
        val telemetry = TableRowMaterializationTelemetry()
        telemetry.recordDecision(
            requested = TableRowMaterializationStrategy.VisibleRows,
            effective = TableRowMaterializationStrategy.AllRows,
        )
        telemetry.recordCellComposition(rowIndex = 4, columnIndex = 2)
        telemetry.recordCellComposition(rowIndex = 1, columnIndex = 5)
        telemetry.recordCellComposition(rowIndex = 4, columnIndex = 2)
        telemetry.recordCellLayout(rowIndex = 4, columnIndex = 2)
        telemetry.recordCellLayout(rowIndex = 4, columnIndex = 2)
        telemetry.recordCellLayout(rowIndex = 1, columnIndex = 5)
        telemetry.recordCellLayout(rowIndex = 3, columnIndex = 1)
        telemetry.recordCellDisposal(rowIndex = 4, columnIndex = 2)
        telemetry.recordBatchMeasure()
        telemetry.recordBatchedCellMeasure(3)
        telemetry.recordBatchVerification(didMatch = true)
        telemetry.recordBatchVerification(didMatch = false)
        telemetry.recordFallbackCellMeasure()

        val snapshot = telemetry.snapshot()
        assertEquals(TableRowMaterializationStrategy.VisibleRows, snapshot.requestedStrategy)
        assertEquals(TableRowMaterializationStrategy.AllRows, snapshot.effectiveStrategy)
        assertEquals(3L, snapshot.cellCompositionCount)
        assertEquals(2L, snapshot.cellFirstCompositionCount)
        assertEquals(1L, snapshot.cellRepeatCompositionCount)
        assertEquals(4L, snapshot.cellLayoutCount)
        assertEquals(3L, snapshot.cellFirstLayoutCount)
        assertEquals(1L, snapshot.cellRelayoutCount)
        assertEquals(1L, snapshot.activeCellCount)
        assertEquals(1L, snapshot.batchMeasureCount)
        assertEquals(3L, snapshot.batchedCellMeasureCount)
        assertEquals(2L, snapshot.batchVerificationCount)
        assertEquals(1L, snapshot.batchExactMismatchCount)
        assertEquals(1L, snapshot.fallbackCellMeasureCount)
        assertEquals(1, snapshot.firstAccessedRow)
        assertEquals(4, snapshot.lastAccessedRow)
        assertEquals(2, snapshot.firstAccessedColumn)
        assertEquals(5, snapshot.lastAccessedColumn)
        assertEquals(
            TableCellMaterializationTelemetrySnapshot(
                rowIndex = 4,
                columnIndex = 2,
                compositionCount = 2,
                layoutCount = 2,
                isActive = false,
            ),
            snapshot.cells.single { it.rowIndex == 4 && it.columnIndex == 2 },
        )
    }

    @Test
    fun `horizontal only table cell movement preserves reading anchor and geometry snapshot`() {
        val table = oneCellTable("horizontal-cell", "value")
        val cell = table.rows.single().cells.single()
        val traceSections = mutableListOf<String>()
        val state = MarkdownGeometryState(MarkdownGeometryTraceMarker(traceSections::add))
        state.updateFollowState(StreamingFollowState.PausedByUser(false))
        state.synchronizeDocument(
            sessionId = "horizontal-cell",
            documentRevision = 1,
            phase = StreamingSessionPhase.Completed,
            blocks = listOf(table),
            causes = emptyMap(),
        )
        state.reportViewport(Rect(0f, 100f, 320f, 180f))
        state.reportBlock(
            table,
            0,
            table.id,
            0,
            Rect(0f, 80f, 320f, 200f),
            IntSize(320, 120),
            GeometryMutationCause.TableMetrics,
            1f,
        )
        state.reportBlock(
            cell,
            0,
            table.id,
            2,
            Rect(0f, 100f, 160f, 140f),
            IntSize(160, 40),
            GeometryMutationCause.EnvironmentChange,
            1f,
            suppressHorizontalOnlyTableCellMovement = true,
        )
        state.reportViewport(Rect(0f, 100f, 320f, 180f))
        val anchorBefore = state.readingAnchor()
        val snapshotBefore = state.blockGeometrySnapshot(cell.id)

        state.reportBlock(
            cell,
            0,
            table.id,
            2,
            Rect(-120f, 100f, 40f, 140f),
            IntSize(160, 40),
            GeometryMutationCause.EnvironmentChange,
            1f,
            suppressHorizontalOnlyTableCellMovement = true,
        )

        assertEquals(anchorBefore, state.readingAnchor())
        assertSame(snapshotBefore, state.blockGeometrySnapshot(cell.id))
        assertEquals(listOf(TableHorizontalGeometrySuppressedTrace), traceSections)

        state.reportBlock(
            cell,
            0,
            table.id,
            2,
            Rect(-240f, 100f, -80f, 140f),
            IntSize(160, 40),
            GeometryMutationCause.EnvironmentChange,
            1f,
        )

        assertEquals(-240f, state.blockGeometrySnapshot(cell.id)?.boundsInRoot?.left)
        assertEquals(listOf(TableHorizontalGeometrySuppressedTrace), traceSections)
    }

    @Test
    fun `streaming table widths remain locked through complete`() {
        val ledger = StreamingTableWidthLedger()

        val initial = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Streaming,
            streamingCandidate = intArrayOf(100, 120),
            exactCandidate = intArrayOf(100, 120),
        )
        val growing = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Streaming,
            streamingCandidate = intArrayOf(180, 220),
            exactCandidate = intArrayOf(180, 220),
        )
        val completed = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Completed,
            streamingCandidate = intArrayOf(180, 220),
            exactCandidate = intArrayOf(180, 220),
        )
        val repeatedComplete = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Completed,
            streamingCandidate = intArrayOf(180, 220),
            exactCandidate = intArrayOf(180, 220),
        )

        assertEquals(listOf(100, 120), initial.widthsPx.toList())
        assertFalse(initial.didChange)
        assertEquals(listOf(100, 120), growing.widthsPx.toList())
        assertEquals(listOf(100, 120), completed.widthsPx.toList())
        assertFalse(completed.didChange)
        assertFalse(repeatedComplete.didChange)
    }

    @Test
    fun `static completed table starts with exact widths`() {
        val resolved = StreamingTableWidthLedger().resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Completed,
            streamingCandidate = intArrayOf(100, 120),
            exactCandidate = intArrayOf(180, 220),
        )

        assertEquals(listOf(180, 220), resolved.widthsPx.toList())
        assertFalse(resolved.didChange)
    }

    @Test
    fun `table width lock waits for the first complete data row`() {
        val ledger = StreamingTableWidthLedger()

        val headerOnly = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Streaming,
            streamingCandidate = intArrayOf(90, 100),
            exactCandidate = intArrayOf(90, 100),
            lockStreamingCandidate = false,
        )
        val firstDataRow = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Streaming,
            streamingCandidate = intArrayOf(140, 160),
            exactCandidate = intArrayOf(140, 160),
            lockStreamingCandidate = true,
        )
        val laterRow = ledger.resolve(
            columnCount = 2,
            phase = StreamingSessionPhase.Streaming,
            streamingCandidate = intArrayOf(220, 240),
            exactCandidate = intArrayOf(220, 240),
            lockStreamingCandidate = true,
        )

        assertEquals(listOf(90, 100), headerOnly.widthsPx.toList())
        assertFalse(headerOnly.didChange)
        assertEquals(listOf(140, 160), firstDataRow.widthsPx.toList())
        assertTrue(firstDataRow.didChange)
        assertEquals(listOf(140, 160), laterRow.widthsPx.toList())
        assertFalse(laterRow.didChange)
    }

    @Test
    fun `math fade through never exposes fallback and artifact together`() {
        listOf(0f, 0.2f, 0.35f, 0.5f, 1f).forEach { progress ->
            val alphas = mathFadeThroughAlphas(progress)
            assertFalse(alphas.fallback > 0f && alphas.artifact > 0f)
        }
        assertEquals(1f, mathFadeThroughAlphas(0f).fallback)
        assertEquals(1f, mathFadeThroughAlphas(1f).artifact)
    }

    @Test
    fun `image geometry policies validate and preserve their requested frame`() {
        assertEquals(
            4f / 3f,
            (MarkdownImageGeometryPolicy.StableFrame(4f / 3f)).aspectRatio,
        )
        assertEquals(
            MarkdownImageGeometryPolicy.IntrinsicRatioOnce,
            MarkdownResourceRenderers.None.imageGeometryPolicy,
        )
    }

    @Test
    fun `image policy permits only exact allowlisted https hosts`() {
        val policy = MarkdownImagePolicy.HttpsAllowlist(setOf("images.example.com"))

        assertTrue(policy.allows("https://images.example.com/image.png"))
        assertFalse(policy.allows("http://images.example.com/image.png"))
        assertFalse(policy.allows("https://other.example.com/image.png"))
        assertFalse(policy.allows("file:///tmp/image.png"))
        assertFalse(policy.allows("data:image/png;base64,AAAA"))
    }

    @Test
    fun `http and https image policy permits remote hosts and rejects unsafe schemes`() {
        val policy = MarkdownImagePolicy.HttpAndHttps

        assertTrue(policy.allows("https://images.example.com/image.png"))
        assertTrue(policy.allows("http://127.0.0.1:8080/image.png"))
        assertTrue(policy.allows("HTTPS://IMAGES.EXAMPLE.COM/image.png"))
        assertFalse(policy.allows("https:///missing-host.png"))
        assertFalse(policy.allows("file:///tmp/image.png"))
        assertFalse(policy.allows("content://media/external/images/1"))
        assertFalse(policy.allows("data:image/png;base64,AAAA"))
        assertFalse(policy.allows("javascript:alert(1)"))
        assertFalse(policy.allows("//images.example.com/image.png"))
        assertFalse(policy.allows("not a uri"))
    }

    @Test
    fun `removed reading anchor falls back to previous stable block then document top`() {
        val leading = paragraph("leading", 0)
        val anchor = paragraph("anchor", 20)
        val trailing = paragraph("trailing", 40)
        val state = MarkdownGeometryState()
        state.updateFollowState(StreamingFollowState.PausedByUser(false))
        state.synchronizeDocument(
            sessionId = "fallback",
            documentRevision = 1,
            phase = StreamingSessionPhase.Streaming,
            blocks = listOf(leading, anchor, trailing),
            causes = emptyMap(),
        )
        state.reportViewport(Rect(0f, 100f, 320f, 180f))
        state.reportBlock(leading, 0, leading.id, 0, Rect(0f, 0f, 320f, 100f), IntSize(320, 100), GeometryMutationCause.EnvironmentChange, 1f)
        state.reportBlock(anchor, 1, anchor.id, 0, Rect(0f, 100f, 320f, 200f), IntSize(320, 100), GeometryMutationCause.EnvironmentChange, 1f)
        state.reportBlock(trailing, 2, trailing.id, 0, Rect(0f, 200f, 320f, 300f), IntSize(320, 100), GeometryMutationCause.EnvironmentChange, 1f)
        state.reportViewport(Rect(0f, 100f, 320f, 180f))
        assertEquals(anchor.id, state.readingAnchor()?.blockId)

        state.synchronizeDocument(
            sessionId = "fallback",
            documentRevision = 2,
            phase = StreamingSessionPhase.Streaming,
            blocks = listOf(leading, trailing),
            causes = mapOf(anchor.id to GeometryMutationCause.StructureRewrite),
        )
        assertEquals(leading.id, state.readingAnchor()?.blockId)
        assertEquals(0f, state.readingAnchor()?.localY ?: -1f)

        val documentTopState = MarkdownGeometryState()
        documentTopState.updateFollowState(StreamingFollowState.PausedByUser(false))
        documentTopState.synchronizeDocument(
            sessionId = "document-top-fallback",
            documentRevision = 1,
            phase = StreamingSessionPhase.Streaming,
            blocks = listOf(anchor, trailing),
            causes = emptyMap(),
        )
        documentTopState.reportViewport(Rect(0f, 0f, 320f, 80f))
        documentTopState.reportBlock(anchor, 0, anchor.id, 0, Rect(0f, 0f, 320f, 100f), IntSize(320, 100), GeometryMutationCause.EnvironmentChange, 1f)
        documentTopState.reportBlock(trailing, 1, trailing.id, 0, Rect(0f, 100f, 320f, 200f), IntSize(320, 100), GeometryMutationCause.EnvironmentChange, 1f)
        documentTopState.synchronizeDocument(
            sessionId = "document-top-fallback",
            documentRevision = 2,
            phase = StreamingSessionPhase.Streaming,
            blocks = listOf(trailing),
            causes = mapOf(anchor.id to GeometryMutationCause.StructureRewrite),
        )
        assertEquals(trailing.id, documentTopState.readingAnchor()?.blockId)
        assertEquals(0f, documentTopState.readingAnchor()?.localY ?: -1f)
    }

    @Test
    fun `removed nested anchor falls back to its stable top level block`() {
        val oldTable = oneCellTable("old-cell", "value")
        val newTable = oneCellTable("new-cell", "replacement")
        val oldCell = oldTable.rows.single().cells.single()
        val state = MarkdownGeometryState()
        state.updateFollowState(StreamingFollowState.PausedByUser(false))
        state.synchronizeDocument(
            sessionId = "nested-fallback",
            documentRevision = 1,
            phase = StreamingSessionPhase.Streaming,
            blocks = listOf(oldTable),
            causes = emptyMap(),
        )
        state.reportViewport(Rect(0f, 40f, 320f, 120f))
        state.reportBlock(oldTable, 0, oldTable.id, 0, Rect(0f, 0f, 320f, 180f), IntSize(320, 180), GeometryMutationCause.TableMetrics, 1f)
        state.reportBlock(oldCell, 0, oldTable.id, 2, Rect(0f, 40f, 320f, 90f), IntSize(320, 50), GeometryMutationCause.EnvironmentChange, 1f)
        state.reportViewport(Rect(0f, 40f, 320f, 120f))
        assertEquals(oldCell.id, state.readingAnchor()?.blockId)

        state.synchronizeDocument(
            sessionId = "nested-fallback",
            documentRevision = 2,
            phase = StreamingSessionPhase.Streaming,
            blocks = listOf(newTable),
            causes = mapOf(oldCell.id to GeometryMutationCause.StructureRewrite),
        )

        assertEquals(oldTable.id, state.readingAnchor()?.blockId)
        assertEquals(0f, state.readingAnchor()?.localY ?: -1f)
    }

    @Test
    fun `virtualized table cell anchor degrades to table local y before detaching`() {
        val table = oneCellTable("virtual-cell", "value")
        val cell = table.rows.single().cells.single()
        val state = MarkdownGeometryState()
        state.updateFollowState(StreamingFollowState.PausedByUser(false))
        state.synchronizeDocument(
            sessionId = "virtual-cell-anchor",
            documentRevision = 1,
            phase = StreamingSessionPhase.Completed,
            blocks = listOf(table),
            causes = emptyMap(),
        )
        state.reportViewport(Rect(0f, 140f, 320f, 200f))
        state.reportBlock(
            table,
            0,
            table.id,
            0,
            Rect(0f, 100f, 320f, 260f),
            IntSize(320, 160),
            GeometryMutationCause.TableMetrics,
            1f,
        )
        state.reportBlock(
            cell,
            0,
            table.id,
            2,
            Rect(0f, 130f, 320f, 190f),
            IntSize(320, 60),
            GeometryMutationCause.EnvironmentChange,
            1f,
        )
        state.reportViewport(Rect(0f, 140f, 320f, 200f))
        assertEquals(cell.id, state.readingAnchor()?.blockId)

        state.detachTableCell(table.id, cell.id)

        assertEquals(table.id, state.readingAnchor()?.blockId)
        assertEquals(40f, state.readingAnchor()?.localY ?: -1f, 0.01f)
    }

    @Test
    fun `block scroll positions survive reentry and are released with the block`() {
        val block = paragraph("scroll-state", 0)
        val state = MarkdownGeometryState()
        state.synchronizeDocument("scroll", 1, StreamingSessionPhase.Streaming, listOf(block), emptyMap())
        state.updateHorizontalScrollPosition(block.id, 73)
        state.updateLazyScrollPosition(block.id, index = 2, offset = 19)

        state.synchronizeDocument("scroll", 2, StreamingSessionPhase.Streaming, listOf(block), emptyMap())
        assertEquals(73, state.horizontalScrollPosition(block.id))
        assertEquals(StoredLazyScrollPosition(2, 19), state.lazyScrollPosition(block.id))

        state.synchronizeDocument("scroll", 3, StreamingSessionPhase.Streaming, emptyList(), emptyMap())
        assertEquals(0, state.horizontalScrollPosition(block.id))
        assertEquals(StoredLazyScrollPosition(0, 0), state.lazyScrollPosition(block.id))
    }

    private fun twoColumnTable(first: String, second: String): TableBlock {
        val cells = persistentListOf(
            TableCellBlock(
                BlockId("cell-0"),
                SourceRange(0, first.length),
                InlineContent.plain(first),
            ),
            TableCellBlock(
                BlockId("cell-1"),
                SourceRange(first.length + 1, first.length + second.length + 1),
                InlineContent.plain(second, first.length + 1),
            ),
        )
        val row = TableRowBlock(
            BlockId("row"),
            SourceRange(0, first.length + second.length + 1),
            isHeader = true,
            cells = cells,
        )
        return TableBlock(
            BlockId("table"),
            row.sourceRange,
            persistentListOf(MarkdownTableAlignment.Left, MarkdownTableAlignment.Right),
            persistentListOf(row),
            "$first|$second",
        )
    }

    private fun paragraph(value: String, sourceStart: Int): ParagraphBlock = ParagraphBlock(
        id = BlockId(value),
        sourceRange = SourceRange(sourceStart, sourceStart + value.length),
        content = InlineContent.plain(value, sourceStart),
    )

    private fun oneCellTable(cellId: String, value: String): TableBlock {
        val cell = TableCellBlock(
            id = BlockId(cellId),
            sourceRange = SourceRange(0, value.length),
            content = InlineContent.plain(value),
        )
        val row = TableRowBlock(
            id = BlockId("stable-row"),
            sourceRange = cell.sourceRange,
            isHeader = true,
            cells = persistentListOf(cell),
        )
        return TableBlock(
            id = BlockId("stable-table"),
            sourceRange = row.sourceRange,
            alignments = persistentListOf(MarkdownTableAlignment.Left),
            rows = persistentListOf(row),
            sourceMarkdown = value,
        )
    }
}
