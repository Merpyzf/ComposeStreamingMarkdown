package com.zhijian.composestreamingmarkdown.compose

import android.os.Trace
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest

internal data class TableLayoutResolution(
    val widthsPx: IntArray,
    val axisMetrics: TableAxisMetrics,
    val didChangeWidths: Boolean,
) {
    val rowHeightsPx: IntArray
        get() = axisMetrics.rowHeightsPx
}

/** Exact vertical table geometry shared by every horizontally virtualized column. */
internal class TableAxisMetrics private constructor(
    val rowHeightsPx: IntArray,
    val prefixOffsetsPx: IntArray,
    internal val widthIdentity: TableWidthIdentity,
) {
    val rowCount: Int
        get() = rowHeightsPx.size

    val totalHeightPx: Int
        get() = prefixOffsetsPx.lastOrNull() ?: 0

    fun rowStartPx(rowIndex: Int): Int {
        require(rowIndex in 0 until rowCount)
        return prefixOffsetsPx[rowIndex]
    }

    /** First row whose bottom is strictly after [offsetPx]. */
    fun firstIntersectingRow(offsetPx: Float): Int {
        if (rowCount == 0) return 0
        if (offsetPx < 0f) return 0
        if (offsetPx >= totalHeightPx) return rowCount
        var low = 1
        var high = prefixOffsetsPx.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (prefixOffsetsPx[middle] > offsetPx) high = middle else low = middle + 1
        }
        return (low - 1).coerceIn(0, rowCount)
    }

    /** Exclusive row index for rows whose top is strictly before [offsetPx]. */
    fun endExclusiveFor(offsetPx: Float): Int {
        if (rowCount == 0 || offsetPx <= 0f) return 0
        if (offsetPx >= totalHeightPx) return rowCount
        var low = 0
        var high = prefixOffsetsPx.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (prefixOffsetsPx[middle] >= offsetPx) high = middle else low = middle + 1
        }
        return low.coerceIn(0, rowCount)
    }

    /**
     * Reuses the unchanged prefix. A strict row append computes offsets only for appended rows;
     * changing the locked widths rebuilds the complete axis.
     */
    fun updated(rowHeightsPx: IntArray, widthIdentity: TableWidthIdentity): TableAxisMetrics {
        rowHeightsPx.requireValidTableHeights()
        if (this.widthIdentity != widthIdentity || rowHeightsPx.size < rowCount) {
            return create(rowHeightsPx, widthIdentity)
        }
        var firstChanged = 0
        val sharedSize = minOf(rowCount, rowHeightsPx.size)
        while (
            firstChanged < sharedSize &&
            this.rowHeightsPx[firstChanged] == rowHeightsPx[firstChanged]
        ) {
            firstChanged += 1
        }
        if (firstChanged == rowCount && rowHeightsPx.size == rowCount) return this

        val nextOffsets = IntArray(rowHeightsPx.size + 1)
        val reusableOffsetCount = minOf(firstChanged + 1, prefixOffsetsPx.size)
        prefixOffsetsPx.copyInto(nextOffsets, endIndex = reusableOffsetCount)
        var rowIndex = firstChanged
        while (rowIndex < rowHeightsPx.size) {
            nextOffsets[rowIndex + 1] = saturatedTableOffset(
                nextOffsets[rowIndex],
                rowHeightsPx[rowIndex],
            )
            rowIndex += 1
        }
        return TableAxisMetrics(rowHeightsPx.copyOf(), nextOffsets, widthIdentity)
    }

    companion object {
        fun create(
            rowHeightsPx: IntArray,
            widthIdentity: TableWidthIdentity,
        ): TableAxisMetrics {
            rowHeightsPx.requireValidTableHeights()
            val offsets = IntArray(rowHeightsPx.size + 1)
            rowHeightsPx.forEachIndexed { index, heightPx ->
                offsets[index + 1] = saturatedTableOffset(offsets[index], heightPx)
            }
            return TableAxisMetrics(rowHeightsPx.copyOf(), offsets, widthIdentity)
        }

        val Empty = create(IntArray(0), TableWidthIdentity.Empty)
    }
}

/** Immutable, collision-safe identity for a resolved set of table column widths. */
internal class TableWidthIdentity private constructor(
    private val widthsPx: IntArray,
) {
    private val contentHash = widthsPx.contentHashCode()

    override fun equals(other: Any?): Boolean =
        this === other || other is TableWidthIdentity &&
            contentHash == other.contentHash && widthsPx.contentEquals(other.widthsPx)

    override fun hashCode(): Int = contentHash

    companion object {
        fun create(widthsPx: IntArray): TableWidthIdentity =
            TableWidthIdentity(widthsPx.copyOf())

        val Empty = create(IntArray(0))
    }
}

internal enum class TableRowMaterializationStrategy {
    AllRows,
    VisibleRows,
}

internal enum class TableCellMeasurementStrategy {
    IndividualReference,
    BatchedExact,
    BatchedExactVerifyAll,
}

internal fun interface TableRowMaterializationSessionStrategyResolver {
    fun resolve(
        sessionId: String,
        requested: TableRowMaterializationStrategy,
    ): TableRowMaterializationStrategy
}

/** Keeps one rollout decision for the lifetime of a session without retaining finished sessions. */
internal class FreezingTableRowMaterializationSessionStrategyResolver :
    TableRowMaterializationSessionStrategyResolver {
    private val decisions = WeakHashMap<String, TableRowMaterializationStrategy>()

    override fun resolve(
        sessionId: String,
        requested: TableRowMaterializationStrategy,
    ): TableRowMaterializationStrategy = synchronized(decisions) {
        decisions.getOrPut(sessionId) { requested }
    }
}

/** Paired screenshot tests intentionally compare both strategies inside one composition. */
internal val ImmediateTableRowMaterializationSessionStrategyResolver =
    TableRowMaterializationSessionStrategyResolver { _, requested -> requested }

private val ProcessTableRowMaterializationSessionStrategyResolver =
    FreezingTableRowMaterializationSessionStrategyResolver()

internal val LocalTableRowMaterializationSessionStrategyResolver =
    staticCompositionLocalOf<TableRowMaterializationSessionStrategyResolver> {
        ProcessTableRowMaterializationSessionStrategyResolver
    }

/**
 * Internal paired-test/benchmark override; release binding stays AllRows until its gates pass.
 *
 * The release-like benchmark APK sets this process property before creating its composition. It is
 * deliberately not exposed through the library API, and an absent or unknown value always keeps
 * the production rollback path.
 */
internal val LocalTableRowMaterializationStrategy = staticCompositionLocalOf {
    when (System.getProperty(TableRowMaterializationBenchmarkProperty)) {
        TableRowMaterializationVisibleRowsWireName ->
            TableRowMaterializationStrategy.VisibleRows

        else -> TableRowMaterializationStrategy.AllRows
    }
}

internal data class TableRowMaterializationTelemetrySnapshot(
    val requestedStrategy: TableRowMaterializationStrategy?,
    val effectiveStrategy: TableRowMaterializationStrategy?,
    val fallbackFrameCount: Long,
    val fallbackCount: Long,
    val peakWindowRows: Int,
    val cellCompositionCount: Long,
    val cellLayoutCount: Long,
    val firstAccessedRow: Int,
    val lastAccessedRow: Int,
    val firstAccessedColumn: Int,
    val lastAccessedColumn: Int,
    val cellFirstCompositionCount: Long = 0,
    val cellRepeatCompositionCount: Long = 0,
    val cellFirstLayoutCount: Long = 0,
    val cellRelayoutCount: Long = 0,
    val activeCellCount: Long = 0,
    val batchMeasureCount: Long = 0,
    val batchedCellMeasureCount: Long = 0,
    val batchVerificationCount: Long = 0,
    val batchExactMismatchCount: Long = 0,
    val fallbackCellMeasureCount: Long = 0,
    val cells: List<TableCellMaterializationTelemetrySnapshot> = emptyList(),
)

internal data class TableCellMaterializationTelemetrySnapshot(
    val rowIndex: Int,
    val columnIndex: Int,
    val compositionCount: Long,
    val layoutCount: Long,
    val isActive: Boolean,
)

/** Allocation-free process bridge used only when the benchmark APK installs its counter buffer. */
internal class TableRowMaterializationTelemetry private constructor(
    private val counters: AtomicLongArray,
) {
    init {
        require(counters.length() >= TableRowTelemetryFieldCount)
    }

    internal constructor() : this(newTableRowTelemetryCounters())

    fun recordDecision(
        requested: TableRowMaterializationStrategy,
        effective: TableRowMaterializationStrategy,
    ) {
        counters.set(TableRowTelemetryRequestedStrategy, requested.telemetryCode)
        counters.set(TableRowTelemetryEffectiveStrategy, effective.telemetryCode)
    }

    fun recordWindow(window: TableRowWindow, didEnterFallback: Boolean) {
        if (window.isFallback) {
            counters.incrementAndGet(TableRowTelemetryFallbackFrames)
            if (didEnterFallback) counters.incrementAndGet(TableRowTelemetryFallbackCount)
        }
        counters.updateMaximum(TableRowTelemetryPeakWindowRows, window.size.toLong())
    }

    fun recordCellComposition(rowIndex: Int, columnIndex: Int) {
        val previous = updateCellState(rowIndex, columnIndex) { state ->
            state.withComposition().withActive(true)
        }
        counters.incrementAndGet(TableRowTelemetryCellCompositions)
        if (previous.compositionCount == 0L) {
            counters.incrementAndGet(TableRowTelemetryCellFirstCompositions)
        } else {
            counters.incrementAndGet(TableRowTelemetryCellRepeatCompositions)
        }
        if (!previous.isActive) counters.incrementAndGet(TableRowTelemetryActiveCells)
        recordAccess(rowIndex, columnIndex)
    }

    fun recordCellLayout(rowIndex: Int, columnIndex: Int) {
        val previous = updateCellState(rowIndex, columnIndex, PackedTableCellTelemetry::withLayout)
        counters.incrementAndGet(TableRowTelemetryCellLayouts)
        if (previous.layoutCount == 0L) {
            counters.incrementAndGet(TableRowTelemetryCellFirstLayouts)
        } else {
            counters.incrementAndGet(TableRowTelemetryCellRelayouts)
        }
    }

    fun recordCellDisposal(rowIndex: Int, columnIndex: Int) {
        val previous = updateCellState(rowIndex, columnIndex) { state ->
            state.withActive(false)
        }
        if (previous.isActive) counters.decrementAndGet(TableRowTelemetryActiveCells)
    }

    fun recordBatchMeasure() {
        counters.incrementAndGet(TableRowTelemetryBatchMeasures)
    }

    fun recordBatchedCellMeasure(cellCount: Int) {
        counters.addAndGet(TableRowTelemetryBatchedCells, cellCount.toLong())
    }

    fun recordBatchVerification(didMatch: Boolean) {
        counters.incrementAndGet(TableRowTelemetryBatchVerifications)
        if (!didMatch) counters.incrementAndGet(TableRowTelemetryBatchExactMismatches)
    }

    fun recordFallbackCellMeasure() {
        counters.incrementAndGet(TableRowTelemetryFallbackCellMeasures)
    }

    fun snapshot(): TableRowMaterializationTelemetrySnapshot =
        TableRowMaterializationTelemetrySnapshot(
            requestedStrategy = counters.get(TableRowTelemetryRequestedStrategy)
                .toTableRowMaterializationStrategy(),
            effectiveStrategy = counters.get(TableRowTelemetryEffectiveStrategy)
                .toTableRowMaterializationStrategy(),
            fallbackFrameCount = counters.get(TableRowTelemetryFallbackFrames),
            fallbackCount = counters.get(TableRowTelemetryFallbackCount),
            peakWindowRows = counters.get(TableRowTelemetryPeakWindowRows).toInt(),
            cellCompositionCount = counters.get(TableRowTelemetryCellCompositions),
            cellLayoutCount = counters.get(TableRowTelemetryCellLayouts),
            firstAccessedRow = counters.minimumOrMissing(TableRowTelemetryFirstAccessedRow),
            lastAccessedRow = counters.get(TableRowTelemetryLastAccessedRow).toInt(),
            firstAccessedColumn = counters.minimumOrMissing(TableRowTelemetryFirstAccessedColumn),
            lastAccessedColumn = counters.get(TableRowTelemetryLastAccessedColumn).toInt(),
            cellFirstCompositionCount = counters.get(TableRowTelemetryCellFirstCompositions),
            cellRepeatCompositionCount = counters.get(TableRowTelemetryCellRepeatCompositions),
            cellFirstLayoutCount = counters.get(TableRowTelemetryCellFirstLayouts),
            cellRelayoutCount = counters.get(TableRowTelemetryCellRelayouts),
            activeCellCount = counters.get(TableRowTelemetryActiveCells),
            batchMeasureCount = counters.get(TableRowTelemetryBatchMeasures),
            batchedCellMeasureCount = counters.get(TableRowTelemetryBatchedCells),
            batchVerificationCount = counters.get(TableRowTelemetryBatchVerifications),
            batchExactMismatchCount = counters.get(TableRowTelemetryBatchExactMismatches),
            fallbackCellMeasureCount = counters.get(TableRowTelemetryFallbackCellMeasures),
            cells = counters.tableCellTelemetrySnapshots(),
        )

    private fun updateCellState(
        rowIndex: Int,
        columnIndex: Int,
        update: (PackedTableCellTelemetry) -> PackedTableCellTelemetry,
    ): PackedTableCellTelemetry {
        require(rowIndex in 0 until TableTelemetryCoordinateLimit)
        require(columnIndex in 0 until TableTelemetryCoordinateLimit)
        val arrayIndex = counters.findOrCreateTableCellSlot(rowIndex, columnIndex)
        while (true) {
            val encoded = counters.get(arrayIndex)
            val current = PackedTableCellTelemetry.decode(encoded)
            val next = update(current)
            if (counters.compareAndSet(arrayIndex, encoded, next.encoded)) return current
        }
    }

    private fun recordAccess(rowIndex: Int, columnIndex: Int) {
        counters.updateMinimum(TableRowTelemetryFirstAccessedRow, rowIndex.toLong())
        counters.updateMaximum(TableRowTelemetryLastAccessedRow, rowIndex.toLong())
        counters.updateMinimum(TableRowTelemetryFirstAccessedColumn, columnIndex.toLong())
        counters.updateMaximum(TableRowTelemetryLastAccessedColumn, columnIndex.toLong())
    }

    companion object {
        fun processBufferOrNull(): TableRowMaterializationTelemetry? {
            val counters = System.getProperties()[TableRowMaterializationTelemetryProperty]
                as? AtomicLongArray
                ?: return null
            return counters.takeIf { it.length() >= TableRowTelemetryFieldCount }
                ?.let(::TableRowMaterializationTelemetry)
        }
    }
}

internal val LocalTableRowMaterializationTelemetry = staticCompositionLocalOf {
    TableRowMaterializationTelemetry.processBufferOrNull()
}

internal data class TableRowWindow(
    val firstRow: Int,
    val endExclusive: Int,
    val isFallback: Boolean = false,
) {
    val size: Int
        get() = (endExclusive - firstRow).coerceAtLeast(0)
}

/**
 * Converts viewport movement into a guarded materialization range. Raw placement changes do not
 * invalidate composition until a row boundary is crossed.
 */
@Stable
internal class TableVisibleRowWindowState(
    private val strategy: TableRowMaterializationStrategy =
        TableRowMaterializationStrategy.VisibleRows,
    private val telemetry: TableRowMaterializationTelemetry? = null,
) {
    private val windowVersion = mutableIntStateOf(0)
    private val _movementEvents = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private var metrics = TableAxisMetrics.Empty
    private var viewportBounds: Rect? = null
    private var tableBounds: Rect? = null
    private var lastLocalViewportTop: Float? = null
    private var lastVisibleRows: IntRange? = null
    private var currentWindow = TableRowWindow(0, 0, isFallback = true)
    private var hasReportedWindow = false
    private var wasFallback = false

    val movementEvents: SharedFlow<Unit> = _movementEvents.asSharedFlow()

    /** Called during composition; synchronizing plain geometry here never writes snapshot state. */
    fun materializedWindow(axisMetrics: TableAxisMetrics): TableRowWindow {
        windowVersion.intValue
        if (metrics !== axisMetrics) {
            metrics = axisMetrics
            currentWindow = resolveWindow(movementDirection = 0)
            lastVisibleRows = resolveVisibleRows()
        }
        val didEnterFallback = currentWindow.isFallback && (!hasReportedWindow || !wasFallback)
        telemetry?.recordWindow(currentWindow, didEnterFallback)
        hasReportedWindow = true
        wasFallback = currentWindow.isFallback
        return currentWindow
    }

    fun updateViewportBounds(bounds: Rect?) {
        viewportBounds = bounds?.takeIf(Rect::isUsableTableBounds)
        updateFromLatestBounds()
    }

    fun updateTableBounds(bounds: Rect?) {
        tableBounds = bounds?.takeIf(Rect::isUsableTableBounds)
        updateFromLatestBounds()
    }

    fun settle() {
        setWindow(resolveWindow(movementDirection = 0))
    }

    private fun updateFromLatestBounds() {
        val viewport = viewportBounds
        val table = tableBounds
        val localViewportTop = if (viewport != null && table != null) {
            viewport.top - table.top
        } else {
            null
        }
        val previousTop = lastLocalViewportTop
        val direction = when {
            localViewportTop == null || previousTop == null -> 0
            localViewportTop - previousTop > TableRowMovementEpsilonPx -> 1
            previousTop - localViewportTop > TableRowMovementEpsilonPx -> -1
            else -> 0
        }
        lastLocalViewportTop = localViewportTop
        val visibleRows = resolveVisibleRows()
        if (visibleRows != lastVisibleRows) {
            lastVisibleRows = visibleRows
            setWindow(resolveWindow(direction))
        }
        if (direction != 0) _movementEvents.tryEmit(Unit)
    }

    private fun resolveVisibleRows(): IntRange? {
        val rowCount = metrics.rowCount
        if (rowCount == 0) return IntRange.EMPTY
        val viewport = viewportBounds ?: return null
        val table = tableBounds ?: return null
        if (metrics.totalHeightPx <= 0) return null

        val visibleTop = viewport.top - table.top
        val visibleBottom = viewport.bottom - table.top
        val firstVisible: Int
        val visibleEndExclusive: Int
        when {
            visibleBottom <= 0f -> {
                firstVisible = 0
                visibleEndExclusive = 1
            }

            visibleTop >= metrics.totalHeightPx -> {
                firstVisible = rowCount - 1
                visibleEndExclusive = rowCount
            }

            else -> {
                firstVisible = metrics.firstIntersectingRow(visibleTop.coerceAtLeast(0f))
                    .coerceAtMost(rowCount - 1)
                visibleEndExclusive = metrics.endExclusiveFor(
                    visibleBottom.coerceAtMost(metrics.totalHeightPx.toFloat()),
                ).coerceAtLeast(firstVisible + 1)
            }
        }
        return firstVisible until visibleEndExclusive
    }

    private fun resolveWindow(movementDirection: Int): TableRowWindow {
        val rowCount = metrics.rowCount
        if (strategy == TableRowMaterializationStrategy.AllRows) {
            return TableRowWindow(0, rowCount)
        }
        if (rowCount == 0) return TableRowWindow(0, 0)
        val viewport = viewportBounds
        val table = tableBounds
        if (viewport == null || table == null || metrics.totalHeightPx <= 0) {
            return TableRowWindow(0, rowCount, isFallback = true)
        }

        val visibleTop = viewport.top - table.top
        val visibleBottom = viewport.bottom - table.top
        val firstVisible: Int
        val visibleEndExclusive: Int
        when {
            visibleBottom <= 0f -> {
                firstVisible = 0
                visibleEndExclusive = 1
            }

            visibleTop >= metrics.totalHeightPx -> {
                firstVisible = rowCount - 1
                visibleEndExclusive = rowCount
            }

            else -> {
                firstVisible = metrics.firstIntersectingRow(visibleTop.coerceAtLeast(0f))
                    .coerceAtMost(rowCount - 1)
                visibleEndExclusive = metrics.endExclusiveFor(
                    visibleBottom.coerceAtMost(metrics.totalHeightPx.toFloat()),
                ).coerceAtLeast(firstVisible + 1)
            }
        }

        var first = (firstVisible - TableRowGuardCount).coerceAtLeast(0)
        var end = (visibleEndExclusive + TableRowGuardCount).coerceAtMost(rowCount)
        val viewportExtent = viewport.height.coerceAtLeast(1f)
        if (movementDirection > 0) {
            end = maxOf(
                end,
                metrics.endExclusiveFor(
                    (visibleBottom + viewportExtent).coerceAtMost(
                        metrics.totalHeightPx.toFloat(),
                    ),
                ),
            )
        } else if (movementDirection < 0) {
            first = minOf(
                first,
                metrics.firstIntersectingRow((visibleTop - viewportExtent).coerceAtLeast(0f)),
            )
        }
        return TableRowWindow(first, end)
    }

    private fun setWindow(window: TableRowWindow) {
        if (window == currentWindow) return
        currentWindow = window
        windowVersion.intValue += 1
    }
}

@Composable
internal fun rememberTableVisibleRowWindowState(
    geometryState: MarkdownGeometryState,
    tableId: BlockId,
    strategy: TableRowMaterializationStrategy = TableRowMaterializationStrategy.VisibleRows,
    telemetry: TableRowMaterializationTelemetry? = null,
): TableVisibleRowWindowState {
    val state = remember(geometryState, tableId, strategy, telemetry) {
        TableVisibleRowWindowState(strategy, telemetry)
    }
    LaunchedEffect(geometryState, state) {
        geometryState.viewportBoundsInRoot.collect(state::updateViewportBounds)
    }
    LaunchedEffect(state) {
        state.movementEvents.collectLatest {
            delay(TableRowWindowSettleDelayMillis)
            state.settle()
        }
    }
    return state
}

internal fun Modifier.tableVisibleRowBounds(state: TableVisibleRowWindowState): Modifier =
    onLayoutRectChanged(0L, 0L) { bounds ->
        val root = bounds.boundsInRoot
        state.updateTableBounds(
            Rect(
                root.left.toFloat(),
                root.top.toFloat(),
                root.right.toFloat(),
                root.bottom.toFloat(),
            ),
        )
    }

private data class CachedNaturalCellMeasure(
    val contentVersion: Long,
    val annotated: MarkdownAnnotatedContent,
    val widthPx: Int,
    val heightPx: Int,
)

private data class CachedRowHeight(
    val cells: List<TableCellBlock>,
    val widthIdentity: TableWidthIdentity,
    val measurementStrategy: TableCellMeasurementStrategy,
    val heightPx: Int,
)

private data class PendingTableCellMeasure(
    val rowIndex: Int,
    val columnIndex: Int,
    val cell: TableCellBlock,
    val signature: ExactTableCellMeasurementSignature,
    val annotated: MarkdownAnnotatedContent,
)

private data class ExactTableCellMeasurementSignature(
    val availableWidthPx: Int,
    val textStyle: TextStyle,
    val density: Float,
    val fontScale: Float,
    val fontFallbackBlocks: Set<Character.UnicodeBlock?>,
    val baseDirection: TableCellBaseDirection,
)

private enum class TableCellBaseDirection {
    LeftToRight,
    RightToLeft,
    Neutral,
}

private data class BatchedTableCellHeights(
    val heightsPx: IntArray,
    val lineCounts: IntArray,
    val calibrationExact: ExactTableCellHeight,
)

private data class ExactTableCellHeight(
    val heightPx: Int,
    val lineCount: Int,
)

internal data class TableWidthResolution(
    val widthsPx: IntArray,
    val didChange: Boolean,
)

/** Locks widths after the first complete data row; Complete never moves visible columns. */
internal class StreamingTableWidthLedger {
    private var visible: IntArray? = null
    private var isLocked = false
    private var columnCount = -1

    fun lockedWidthsOrNull(columnCount: Int): IntArray? =
        visible?.takeIf { isLocked && this.columnCount == columnCount }

    fun resolve(
        columnCount: Int,
        phase: StreamingSessionPhase,
        streamingCandidate: IntArray,
        exactCandidate: IntArray,
        lockStreamingCandidate: Boolean = true,
    ): TableWidthResolution {
        require(columnCount > 0)
        require(streamingCandidate.size == columnCount)
        require(exactCandidate.size == columnCount)
        if (this.columnCount != columnCount) {
            this.columnCount = columnCount
            visible = null
            isLocked = false
        }
        val previous = visible
        if (isLocked) {
            checkNotNull(previous)
            return TableWidthResolution(previous, didChange = false)
        }
        val candidate = if (phase == StreamingSessionPhase.Completed) {
            exactCandidate.copyOf()
        } else {
            streamingCandidate.copyOf()
        }
        val changed = previous != null && !previous.contentEquals(candidate)
        visible = candidate
        isLocked = phase == StreamingSessionPhase.Completed || lockStreamingCandidate
        // Once the first complete row locks the ledger, the branch above preserves it through
        // terminal parsing. Header-only provisional widths may still settle before that point.
        return TableWidthResolution(candidate, didChange = changed)
    }
}

/** Per-table cache; stable rows and cells do not remeasure when only the tail changes. */
internal class StreamingTableLayoutState {
    private val naturalMeasures = HashMap<BlockId, CachedNaturalCellMeasure>()
    private val rowHeights = HashMap<BlockId, CachedRowHeight>()
    private val widthLedger = StreamingTableWidthLedger()
    private var axisMetrics = TableAxisMetrics.Empty

    var naturalMeasureCount: Int = 0
        private set
    var constrainedMeasureCount: Int = 0
        private set
    var batchMeasureCount: Int = 0
        private set
    var batchedCellMeasureCount: Int = 0
        private set
    var batchVerificationCount: Int = 0
        private set
    var batchExactMismatchCount: Int = 0
        private set
    var fallbackCellMeasureCount: Int = 0
        private set
    var firstBatchMismatch: String? = null
        private set

    fun resolve(
        table: TableBlock,
        phase: StreamingSessionPhase,
        viewportWidthPx: Int,
        density: Density,
        theme: MarkdownTheme,
        textStyle: TextStyle,
        textMeasurer: TextMeasurer,
        annotatedContent: (TableCellBlock) -> MarkdownAnnotatedContent,
        telemetry: TableRowMaterializationTelemetry? = null,
        measurementStrategy: TableCellMeasurementStrategy =
            TableCellMeasurementStrategy.IndividualReference,
    ): TableLayoutResolution = traceTableSection(TableGeometryResolveTrace) {
        val lockedWidths = widthLedger.lockedWidthsOrNull(table.columnCount)
        val widthResolution = if (lockedWidths != null) {
            // Once the first complete row locks the geometry, later rows cannot affect columns.
            // Avoid the previous O(all cells) natural-width scan on every streaming revision.
            naturalMeasures.clear()
            TableWidthResolution(lockedWidths, didChange = false)
        } else {
            val rowsForWidth = if (
                phase == StreamingSessionPhase.Completed || table.rows.size <= 1
            ) {
                table.rows
            } else {
                table.rows.take(2)
            }
            val activeCellIds = rowsForWidth.flatMapTo(HashSet(rowsForWidth.size * table.columnCount)) { row ->
                row.cells.map(TableCellBlock::id)
            }
            naturalMeasures.keys.retainAll(activeCellIds)
            val measures = rowsForWidth.asSequence()
                .flatMap { it.cells.asSequence() }
                .associate { cell ->
                    cell.id to naturalMeasure(cell, textStyle, textMeasurer, annotatedContent)
                }
            val candidate = calculateTableColumnWidthsPx(
                table = table,
                viewportWidthPx = viewportWidthPx,
                density = density,
                theme = theme,
                rows = rowsForWidth,
                textWidth = { cell -> measures.getValue(cell.id).widthPx },
            )
            widthLedger.resolve(
                columnCount = table.columnCount,
                phase = phase,
                streamingCandidate = candidate,
                exactCandidate = candidate,
                // A header-only table is canonical but has not yet supplied the first complete
                // data row required by the visual width contract.
                lockStreamingCandidate = table.rows.size >= 2,
            )
        }
        val widthIdentity = TableWidthIdentity.create(widthResolution.widthsPx)
        val horizontalPaddingPx = with(density) {
            (theme.tableCellHorizontalPadding * 2).roundToPx()
        }
        val verticalPaddingPx = with(density) {
            (theme.tableCellVerticalPadding * 2).roundToPx()
        }
        val activeRowIds = table.rows.mapTo(HashSet(table.rows.size)) { it.id }
        rowHeights.keys.retainAll(activeRowIds)
        val resolvedRowHeights = IntArray(table.rows.size)
        val pendingCellMeasures = ArrayList<PendingTableCellMeasure>()
        val pendingCellHeights = arrayOfNulls<IntArray>(table.rows.size)
        table.rows.forEachIndexed { rowIndex, row ->
            val cached = rowHeights[row.id]
            if (
                cached != null &&
                cached.cells.sameCellIdentityAndVersions(row.cells) &&
                cached.widthIdentity == widthIdentity &&
                cached.measurementStrategy == measurementStrategy
            ) {
                resolvedRowHeights[rowIndex] = cached.heightPx
            } else {
                val cellHeights = IntArray(row.cells.size) { -1 }
                pendingCellHeights[rowIndex] = cellHeights
                row.cells.forEachIndexed { columnIndex, cell ->
                    val availableWidth = (
                        widthResolution.widthsPx[columnIndex] - horizontalPaddingPx
                        ).coerceAtLeast(1)
                    val natural = naturalMeasures[cell.id]
                        ?.takeIf { it.contentVersion == cell.contentVersion }
                    if (natural != null && natural.widthPx <= availableWidth) {
                        cellHeights[columnIndex] = natural.heightPx
                    } else {
                        val annotated = natural?.annotated ?: annotatedContent(cell)
                        pendingCellMeasures += PendingTableCellMeasure(
                            rowIndex = rowIndex,
                            columnIndex = columnIndex,
                            cell = cell,
                            signature = ExactTableCellMeasurementSignature(
                                availableWidthPx = availableWidth,
                                textStyle = textStyle,
                                density = density.density,
                                fontScale = density.fontScale,
                                fontFallbackBlocks = annotated.text.text.tableFontFallbackBlocks(),
                                baseDirection = annotated.text.text.tableCellBaseDirection(),
                            ),
                            annotated = annotated,
                        )
                    }
                }
            }
        }
        val measuredCellHeights = measurePendingCells(
            pending = pendingCellMeasures,
            textMeasurer = textMeasurer,
            telemetry = telemetry,
            strategy = measurementStrategy,
        )
        table.rows.forEachIndexed { rowIndex, row ->
            val cellHeights = pendingCellHeights[rowIndex] ?: return@forEachIndexed
            pendingCellMeasures.asSequence()
                .filter { pending -> pending.rowIndex == rowIndex }
                .forEach { pending ->
                    cellHeights[pending.columnIndex] = measuredCellHeights.getValue(pending.cell.id)
                }
            check(cellHeights.all { it >= 0 }) { "Every table cell must have an exact height" }
            val tallest = cellHeights.maxOrNull().orEmptyTableCellHeight() + verticalPaddingPx
            resolvedRowHeights[rowIndex] = tallest
            rowHeights[row.id] = CachedRowHeight(
                cells = row.cells,
                widthIdentity = widthIdentity,
                measurementStrategy = measurementStrategy,
                heightPx = tallest,
            )
        }
        axisMetrics = axisMetrics.updated(resolvedRowHeights, widthIdentity)
        TableLayoutResolution(
            widthsPx = widthResolution.widthsPx,
            axisMetrics = axisMetrics,
            didChangeWidths = widthResolution.didChange,
        )
    }

    private fun measurePendingCells(
        pending: List<PendingTableCellMeasure>,
        textMeasurer: TextMeasurer,
        telemetry: TableRowMaterializationTelemetry?,
        strategy: TableCellMeasurementStrategy,
    ): Map<BlockId, Int> {
        if (pending.isEmpty()) return emptyMap()
        val heights = HashMap<BlockId, Int>(pending.size)
        if (strategy == TableCellMeasurementStrategy.IndividualReference) {
            pending.forEach { cell ->
                heights[cell.cell.id] = measureCellIndividually(
                    pending = cell,
                    textMeasurer = textMeasurer,
                    telemetry = telemetry,
                    isFallback = false,
                )
            }
            return heights
        }
        pending.groupBy(PendingTableCellMeasure::signature).forEach { (signature, group) ->
            val compatible = group.filter { cell -> cell.isBatchCompatible() }
            val fallback = group.filterNot { cell -> cell.isBatchCompatible() }
            fallback.forEach { cell ->
                heights[cell.cell.id] = measureCellIndividually(cell, textMeasurer, telemetry)
            }
            if (compatible.size < 2) {
                compatible.forEach { cell ->
                    heights[cell.cell.id] = measureCellIndividually(cell, textMeasurer, telemetry)
                }
            } else {
                batchMeasureCount += 1
                telemetry?.recordBatchMeasure()
                val batchHeights = measureBatchExactly(compatible, signature, textMeasurer)
                if (batchHeights == null) {
                    compatible.forEach { cell ->
                        heights[cell.cell.id] = measureCellIndividually(cell, textMeasurer, telemetry)
                    }
                } else {
                    if (strategy == TableCellMeasurementStrategy.BatchedExactVerifyAll) {
                        acceptFullyVerifiedBatchHeights(
                            cells = compatible,
                            batched = batchHeights,
                            textMeasurer = textMeasurer,
                            telemetry = telemetry,
                            destination = heights,
                        )
                    } else {
                        batchedCellMeasureCount += compatible.size
                        telemetry?.recordBatchedCellMeasure(compatible.size)
                        compatible.forEachIndexed { index, cell ->
                            heights[cell.cell.id] = batchHeights.heightsPx[index]
                        }
                    }
                }
            }
        }
        return heights
    }

    private fun acceptFullyVerifiedBatchHeights(
        cells: List<PendingTableCellMeasure>,
        batched: BatchedTableCellHeights,
        textMeasurer: TextMeasurer,
        telemetry: TableRowMaterializationTelemetry?,
        destination: MutableMap<BlockId, Int>,
    ) {
        val exact = cells.mapIndexed { index, cell ->
            if (index == 0) batched.calibrationExact
            else measureCellExactlyForBatch(cell, textMeasurer, TableBatchVerificationTrace)
        }
        val matches = cells.indices.map { index ->
            exact[index].heightPx == batched.heightsPx[index] &&
                exact[index].lineCount == batched.lineCounts[index]
        }
        matches.forEachIndexed { index, didMatch ->
            batchVerificationCount += 1
            if (!didMatch) {
                batchExactMismatchCount += 1
                if (firstBatchMismatch == null) {
                    firstBatchMismatch = "cell=${cells[index].cell.id.value}," +
                        "batchHeight=${batched.heightsPx[index]}," +
                        "exactHeight=${exact[index].heightPx}," +
                        "batchLines=${batched.lineCounts[index]}," +
                        "exactLines=${exact[index].lineCount}"
                }
            }
            telemetry?.recordBatchVerification(didMatch)
        }
        if (matches.all { it }) {
            batchedCellMeasureCount += cells.size
            telemetry?.recordBatchedCellMeasure(cells.size)
            cells.indices.forEach { index ->
                destination[cells[index].cell.id] = batched.heightsPx[index]
            }
        } else {
            // Verification mode compares every cell. One mismatch invalidates the whole exact
            // measurement-signature group, whose already-computed legacy heights become canonical.
            fallbackCellMeasureCount += cells.size
            repeat(cells.size) { telemetry?.recordFallbackCellMeasure() }
            cells.indices.forEach { index ->
                destination[cells[index].cell.id] = exact[index].heightPx
            }
        }
    }

    private fun measureCellExactlyForBatch(
        pending: PendingTableCellMeasure,
        textMeasurer: TextMeasurer,
        traceSection: String,
    ): ExactTableCellHeight {
        constrainedMeasureCount += 1
        return traceTableSection(traceSection) {
            textMeasurer.measure(
                text = pending.annotated.text,
                style = pending.signature.textStyle,
                constraints = Constraints(maxWidth = pending.signature.availableWidthPx),
                skipCache = true,
            ).let { result ->
                ExactTableCellHeight(
                    heightPx = result.size.height,
                    lineCount = result.lineCount,
                )
            }
        }
    }

    private fun measureCellIndividually(
        pending: PendingTableCellMeasure,
        textMeasurer: TextMeasurer,
        telemetry: TableRowMaterializationTelemetry?,
        isFallback: Boolean = true,
    ): Int {
        constrainedMeasureCount += 1
        if (isFallback) {
            fallbackCellMeasureCount += 1
            telemetry?.recordFallbackCellMeasure()
        }
        return traceTableSection(TableCellMeasureTrace) {
            textMeasurer.measure(
                text = pending.annotated.text,
                style = pending.signature.textStyle,
                constraints = Constraints(maxWidth = pending.signature.availableWidthPx),
            ).size.height
        }
    }

    private fun measureBatchExactly(
        cells: List<PendingTableCellMeasure>,
        signature: ExactTableCellMeasurementSignature,
        textMeasurer: TextMeasurer,
    ): BatchedTableCellHeights? {
        // Sentinels keep every real cell away from the combined paragraph's outer trim edges.
        // One exact measurement of the first real cell then calibrates that signature's constant
        // top/bottom line-height trim without retaining either TextLayoutResult.
        val segments = buildList(cells.size + 2) {
            add(cells.first())
            addAll(cells)
            add(cells.first())
        }
        val starts = IntArray(segments.size)
        val ends = IntArray(segments.size)
        val builder = AnnotatedString.Builder()
        segments.forEachIndexed { index, cell ->
            starts[index] = builder.length
            builder.append(cell.annotated.text)
            ends[index] = builder.length
            if (index != segments.lastIndex) builder.append('\n')
        }
        val combined = builder.toAnnotatedString()
        val result = try {
            constrainedMeasureCount += 1
            traceTableSection(TableBatchMeasureTrace) {
                textMeasurer.measure(
                    text = combined,
                    style = signature.textStyle,
                    constraints = Constraints(maxWidth = signature.availableWidthPx),
                    skipCache = true,
                )
            }
        } catch (_: RuntimeException) {
            return null
        }
        val tops = IntArray(segments.size)
        val bottoms = IntArray(segments.size)
        val lineCounts = IntArray(segments.size)
        segments.indices.forEach { index ->
            val start = starts[index]
            val end = ends[index]
            if (start >= end || start !in combined.text.indices) return null
            val firstLine = result.getLineForOffset(start)
            if (result.getLineStart(firstLine) != start) return null
            val top = result.getLineTop(firstLine)
            val roundedTop = top.roundToInt()
            if (!top.isFinite() || abs(top - roundedTop) > TableBatchBoundaryEpsilonPx) return null
            val lastLine = result.getLineForOffset(end - 1)
            val measuredEnd = result.getLineEnd(lastLine, visibleEnd = false)
            val maximumExpectedEnd = end + if (index == segments.lastIndex) 0 else 1
            if (measuredEnd !in end..maximumExpectedEnd) return null
            tops[index] = roundedTop
            val bottom = result.getLineBottom(lastLine)
            val roundedBottom = bottom.roundToInt()
            if (!bottom.isFinite() || abs(bottom - roundedBottom) > TableBatchBoundaryEpsilonPx) {
                return null
            }
            bottoms[index] = roundedBottom
            lineCounts[index] = lastLine - firstLine + 1
        }
        val rawHeights = IntArray(segments.size)
        segments.indices.forEach { index ->
            val height = bottoms[index] - tops[index]
            if (height <= 0) return null
            rawHeights[index] = height
        }
        val calibrationExact = measureCellExactlyForBatch(
            pending = cells.first(),
            textMeasurer = textMeasurer,
            traceSection = TableBatchCalibrationTrace,
        )
        if (calibrationExact.lineCount != lineCounts[1]) return null
        val trimCorrectionPx = rawHeights[1] - calibrationExact.heightPx
        if (trimCorrectionPx < 0) return null
        val heights = IntArray(cells.size)
        val actualLineCounts = IntArray(cells.size)
        cells.indices.forEach { index ->
            val segmentIndex = index + 1
            val corrected = rawHeights[segmentIndex] - trimCorrectionPx
            if (corrected <= 0) return null
            heights[index] = corrected
            actualLineCounts[index] = lineCounts[segmentIndex]
        }
        return BatchedTableCellHeights(
            heightsPx = heights,
            lineCounts = actualLineCounts,
            calibrationExact = calibrationExact,
        )
    }

    private fun PendingTableCellMeasure.isBatchCompatible(): Boolean =
        annotated.text.isNotEmpty() &&
            annotated.text.text.none { character ->
                character.isTableBatchParagraphBoundary()
            } &&
            annotated.inlineObjects.isEmpty() &&
            annotated.text.paragraphStyles.isEmpty() &&
            annotated.text.spanStyles.isEmpty() &&
            cell.content.nodes.none { node ->
                node.kind == InlineKind.HardBreak || node.styles.link != null
            }

    private fun Char.isTableBatchParagraphBoundary(): Boolean = when (this) {
        '\n', '\r', '\u0085', '\u2028', '\u2029' -> true
        else -> false
    }

    private fun String.tableFontFallbackBlocks(): Set<Character.UnicodeBlock?> = buildSet {
        var offset = 0
        while (offset < length) {
            val codePoint = Character.codePointAt(this@tableFontFallbackBlocks, offset)
            add(Character.UnicodeBlock.of(codePoint))
            offset += Character.charCount(codePoint)
        }
    }

    private fun String.tableCellBaseDirection(): TableCellBaseDirection {
        var offset = 0
        while (offset < length) {
            val codePoint = Character.codePointAt(this, offset)
            when (Character.getDirectionality(codePoint)) {
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return TableCellBaseDirection.LeftToRight
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
                -> return TableCellBaseDirection.RightToLeft
            }
            offset += Character.charCount(codePoint)
        }
        return TableCellBaseDirection.Neutral
    }

    private fun Int?.orEmptyTableCellHeight(): Int = this ?: 0

    private fun naturalMeasure(
        cell: TableCellBlock,
        textStyle: TextStyle,
        textMeasurer: TextMeasurer,
        annotatedContent: (TableCellBlock) -> MarkdownAnnotatedContent,
    ): CachedNaturalCellMeasure {
        val cached = naturalMeasures[cell.id]
        if (cached?.contentVersion == cell.contentVersion) return cached
        val annotated = annotatedContent(cell)
        val result = traceTableSection(TableNaturalMeasureTrace) {
            textMeasurer.measure(text = annotated.text, style = textStyle)
        }
        naturalMeasureCount += 1
        return CachedNaturalCellMeasure(
            contentVersion = cell.contentVersion,
            annotated = annotated,
            widthPx = result.size.width,
            heightPx = result.size.height,
        ).also { naturalMeasures[cell.id] = it }
    }
}

internal fun List<TableCellBlock>.sameCellIdentityAndVersions(
    other: List<TableCellBlock>,
): Boolean = size == other.size && indices.all { index ->
    this[index].id == other[index].id &&
        this[index].contentVersion == other[index].contentVersion
}

private fun IntArray.requireValidTableHeights() {
    require(all { heightPx -> heightPx >= 0 }) { "Table row heights must be non-negative" }
}

private fun saturatedTableOffset(offsetPx: Int, heightPx: Int): Int =
    if (offsetPx > Int.MAX_VALUE - heightPx) Int.MAX_VALUE else offsetPx + heightPx

private fun Rect.isUsableTableBounds(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        width > 0f && height > 0f

internal const val TableGeometryResolveTrace = "CSM/TableGeometryResolve"
internal const val TableNaturalMeasureTrace = "CSM/TableNaturalMeasure"
internal const val TableBatchMeasureTrace = "CSM/TableBatchMeasure"
internal const val TableBatchCalibrationTrace = "CSM/TableBatchCalibration"
internal const val TableBatchVerificationTrace = "CSM/TableBatchVerification"
internal const val TableCellMeasureTrace = "CSM/TableCellMeasure"

private inline fun <T> traceTableSection(name: String, block: () -> T): T {
    Trace.beginSection(name)
    return try {
        block()
    } finally {
        Trace.endSection()
    }
}

private const val TableRowGuardCount = 1
private const val TableRowMovementEpsilonPx = 0.5f
private const val TableRowWindowSettleDelayMillis = 96L
private const val TableBatchBoundaryEpsilonPx = 0.001f
private const val TableRowMaterializationBenchmarkProperty =
    "com.zhijian.composestreamingmarkdown.benchmark.table-row-materialization"
private const val TableRowMaterializationVisibleRowsWireName = "visible-rows"
private const val TableRowMaterializationTelemetryProperty =
    "com.zhijian.composestreamingmarkdown.benchmark.table-row-telemetry-v2"
private const val TableRowTelemetryRequestedStrategy = 0
private const val TableRowTelemetryEffectiveStrategy = 1
private const val TableRowTelemetryFallbackFrames = 2
private const val TableRowTelemetryFallbackCount = 3
private const val TableRowTelemetryPeakWindowRows = 4
private const val TableRowTelemetryCellCompositions = 5
private const val TableRowTelemetryCellLayouts = 6
private const val TableRowTelemetryFirstAccessedRow = 7
private const val TableRowTelemetryLastAccessedRow = 8
private const val TableRowTelemetryFirstAccessedColumn = 9
private const val TableRowTelemetryLastAccessedColumn = 10
private const val TableRowTelemetryCellFirstCompositions = 11
private const val TableRowTelemetryCellRepeatCompositions = 12
private const val TableRowTelemetryCellFirstLayouts = 13
private const val TableRowTelemetryCellRelayouts = 14
private const val TableRowTelemetryActiveCells = 15
private const val TableRowTelemetryBatchMeasures = 16
private const val TableRowTelemetryBatchedCells = 17
private const val TableRowTelemetryBatchVerifications = 18
private const val TableRowTelemetryBatchExactMismatches = 19
private const val TableRowTelemetryFallbackCellMeasures = 20
private const val TableRowTelemetryHeaderFieldCount = 21
private const val TableRowTelemetryCellSlotCount = 1024
private const val TableRowTelemetryFieldCount =
    TableRowTelemetryHeaderFieldCount + TableRowTelemetryCellSlotCount
private const val TableTelemetryCoordinateLimit = 512

private const val TableCellCompositionBitCount = 20
private const val TableCellLayoutBitCount = 20
private const val TableCellLayoutShift = TableCellCompositionBitCount
private const val TableCellActiveShift = TableCellLayoutShift + TableCellLayoutBitCount
private const val TableCellRowShift = TableCellActiveShift + 1
private const val TableCellColumnShift = TableCellRowShift + 9
private const val TableCellCountMask = (1L shl TableCellCompositionBitCount) - 1L
private const val TableCellCoordinateMask = 0x1ffL
private const val TableCellActiveMask = 1L shl TableCellActiveShift
private const val TableCellOccupiedMask = Long.MIN_VALUE

private data class PackedTableCellTelemetry(
    val rowIndex: Int,
    val columnIndex: Int,
    val compositionCount: Long,
    val layoutCount: Long,
    val isActive: Boolean,
) {
    val encoded: Long
        get() = TableCellOccupiedMask or
            (rowIndex.toLong() shl TableCellRowShift) or
            (columnIndex.toLong() shl TableCellColumnShift) or
            compositionCount.coerceAtMost(TableCellCountMask) or
            (layoutCount.coerceAtMost(TableCellCountMask) shl TableCellLayoutShift) or
            (if (isActive) TableCellActiveMask else 0L)

    fun withComposition(): PackedTableCellTelemetry = copy(
        compositionCount = (compositionCount + 1L).coerceAtMost(TableCellCountMask),
    )

    fun withLayout(): PackedTableCellTelemetry = copy(
        layoutCount = (layoutCount + 1L).coerceAtMost(TableCellCountMask),
    )

    fun withActive(active: Boolean): PackedTableCellTelemetry = copy(isActive = active)

    companion object {
        fun empty(rowIndex: Int, columnIndex: Int) = PackedTableCellTelemetry(
            rowIndex = rowIndex,
            columnIndex = columnIndex,
            compositionCount = 0,
            layoutCount = 0,
            isActive = false,
        )

        fun decode(encoded: Long): PackedTableCellTelemetry = PackedTableCellTelemetry(
            rowIndex = ((encoded ushr TableCellRowShift) and TableCellCoordinateMask).toInt(),
            columnIndex = ((encoded ushr TableCellColumnShift) and TableCellCoordinateMask).toInt(),
            compositionCount = encoded and TableCellCountMask,
            layoutCount = (encoded ushr TableCellLayoutShift) and TableCellCountMask,
            isActive = encoded and TableCellActiveMask != 0L,
        )
    }
}

private val TableRowMaterializationStrategy.telemetryCode: Long
    get() = when (this) {
        TableRowMaterializationStrategy.AllRows -> 0L
        TableRowMaterializationStrategy.VisibleRows -> 1L
    }

private fun Long.toTableRowMaterializationStrategy(): TableRowMaterializationStrategy? = when (this) {
    0L -> TableRowMaterializationStrategy.AllRows
    1L -> TableRowMaterializationStrategy.VisibleRows
    else -> null
}

private fun newTableRowTelemetryCounters(): AtomicLongArray =
    AtomicLongArray(TableRowTelemetryFieldCount).apply {
        set(TableRowTelemetryRequestedStrategy, -1L)
        set(TableRowTelemetryEffectiveStrategy, -1L)
        set(TableRowTelemetryFirstAccessedRow, Long.MAX_VALUE)
        set(TableRowTelemetryLastAccessedRow, -1L)
        set(TableRowTelemetryFirstAccessedColumn, Long.MAX_VALUE)
        set(TableRowTelemetryLastAccessedColumn, -1L)
    }

private fun AtomicLongArray.findOrCreateTableCellSlot(
    rowIndex: Int,
    columnIndex: Int,
): Int {
    val initialSlot = (rowIndex * 31 + columnIndex) and (TableRowTelemetryCellSlotCount - 1)
    repeat(TableRowTelemetryCellSlotCount) { probe ->
        val slot = (initialSlot + probe) and (TableRowTelemetryCellSlotCount - 1)
        val arrayIndex = TableRowTelemetryHeaderFieldCount + slot
        val encoded = get(arrayIndex)
        if (encoded == 0L) {
            val initial = PackedTableCellTelemetry.empty(rowIndex, columnIndex).encoded
            if (compareAndSet(arrayIndex, 0L, initial)) return arrayIndex
        } else {
            val current = PackedTableCellTelemetry.decode(encoded)
            if (current.rowIndex == rowIndex && current.columnIndex == columnIndex) {
                return arrayIndex
            }
        }
    }
    error("Table telemetry exceeded its $TableRowTelemetryCellSlotCount-cell capacity")
}

private fun AtomicLongArray.tableCellTelemetrySnapshots(): List<TableCellMaterializationTelemetrySnapshot> =
    this.let { counters -> buildList {
        for (index in TableRowTelemetryHeaderFieldCount until length()) {
            val encoded = counters.get(index)
            if (encoded == 0L) continue
            val cell = PackedTableCellTelemetry.decode(encoded)
            add(
                TableCellMaterializationTelemetrySnapshot(
                    rowIndex = cell.rowIndex,
                    columnIndex = cell.columnIndex,
                    compositionCount = cell.compositionCount,
                    layoutCount = cell.layoutCount,
                    isActive = cell.isActive,
                ),
            )
        }
        sortWith(
            compareBy<TableCellMaterializationTelemetrySnapshot> { it.columnIndex }
                .thenBy { it.rowIndex },
        )
    } }

private fun AtomicLongArray.updateMinimum(index: Int, candidate: Long) {
    var current = get(index)
    while (candidate < current && !compareAndSet(index, current, candidate)) {
        current = get(index)
    }
}

private fun AtomicLongArray.updateMaximum(index: Int, candidate: Long) {
    var current = get(index)
    while (candidate > current && !compareAndSet(index, current, candidate)) {
        current = get(index)
    }
}

private fun AtomicLongArray.minimumOrMissing(index: Int): Int =
    get(index).takeUnless { it == Long.MAX_VALUE }?.toInt() ?: -1

/** Restores horizontal position after a stable Block leaves and re-enters composition. */
@Composable
internal fun rememberGeometryHorizontalScrollState(
    geometryState: MarkdownGeometryState,
    sessionId: String,
    blockId: BlockId,
): ScrollState {
    val initial = remember(geometryState, sessionId, blockId) {
        geometryState.horizontalScrollPosition(sessionId, blockId)
    }
    val state = rememberScrollState(initial)
    LaunchedEffect(geometryState, sessionId, blockId, state) {
        snapshotFlow { state.value }.collect { value ->
            geometryState.updateHorizontalScrollPosition(sessionId, blockId, value)
        }
    }
    DisposableEffect(geometryState, sessionId, blockId, state) {
        onDispose {
            geometryState.updateHorizontalScrollPosition(sessionId, blockId, state.value)
        }
    }
    return state
}

/** Restores a horizontally virtualized table's column and offset by stable TableId. */
@Composable
internal fun rememberGeometryLazyListState(
    geometryState: MarkdownGeometryState,
    sessionId: String,
    blockId: BlockId,
    itemCount: Int,
): LazyListState {
    val initial = remember(geometryState, sessionId, blockId, itemCount) {
        geometryState.lazyScrollPosition(sessionId, blockId).let { stored ->
            StoredLazyScrollPosition(
                index = stored.index.coerceIn(0, (itemCount - 1).coerceAtLeast(0)),
                offset = stored.offset,
            )
        }
    }
    val state = rememberLazyListState(
        initialFirstVisibleItemIndex = initial.index,
        initialFirstVisibleItemScrollOffset = initial.offset,
    )
    LaunchedEffect(geometryState, sessionId, blockId, state) {
        snapshotFlow {
            StoredLazyScrollPosition(
                index = state.firstVisibleItemIndex,
                offset = state.firstVisibleItemScrollOffset,
            )
        }.collect { position ->
            geometryState.updateLazyScrollPosition(
                sessionId,
                blockId,
                position.index,
                position.offset,
            )
        }
    }
    DisposableEffect(geometryState, sessionId, blockId, state) {
        onDispose {
            geometryState.updateLazyScrollPosition(
                sessionId,
                blockId,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
            )
        }
    }
    return state
}

private class StreamingHeightEnvelopeState {
    var maximumHeightPx: Int = 0
}

/** Keeps long-tail blocks from contracting repeatedly while a stream is still active. */
@Composable
internal fun Modifier.streamingHeightEnvelope(
    sessionId: String,
    blockId: BlockId,
    phase: StreamingSessionPhase,
): Modifier {
    val state = remember(sessionId, blockId) { StreamingHeightEnvelopeState() }
    val keepMonotonic = phase == StreamingSessionPhase.Streaming ||
        phase == StreamingSessionPhase.Completing
    return this.then(
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val height = if (keepMonotonic) {
                maxOf(state.maximumHeightPx, placeable.height).also {
                    state.maximumHeightPx = it
                }
            } else {
                placeable.height.also { state.maximumHeightPx = it }
            }
            layout(placeable.width, height) {
                placeable.placeRelative(0, 0)
            }
        },
    )
}
