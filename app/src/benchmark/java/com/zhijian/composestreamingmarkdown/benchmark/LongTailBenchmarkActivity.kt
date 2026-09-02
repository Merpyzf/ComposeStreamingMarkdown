package com.zhijian.composestreamingmarkdown.benchmark

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhijian.composestreamingmarkdown.compose.MarkdownMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownPresentationEvent
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.compose.markdownGeometryViewport
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownGeometryState
import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSession
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import java.io.File
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Release-like host for table first-layout and steady horizontal-scroll measurements. */
class LongTailBenchmarkActivity : ComponentActivity() {
    private val tableRowTelemetry = newTableRowTelemetryBuffer()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val refreshRateMonitor = configureBenchmarkRefreshRate(
            BenchmarkRefreshMode.fromWireName(intent.getStringExtra(BenchmarkRefreshModeExtra)),
        )
        val config = LongTailBenchmarkConfig.from(intent.extras)
        // Process-local and benchmark-only. The library keeps AllRows when this property is absent
        // or unknown, so no production API or default binding is widened for the candidate.
        System.setProperty(TableRowMaterializationBenchmarkProperty, config.rowStrategy.wireName)
        if (config.tableTelemetryEnabled) {
            System.getProperties()[TableRowMaterializationTelemetryProperty] = tableRowTelemetry
        } else {
            System.getProperties().remove(TableRowMaterializationTelemetryProperty)
        }
        setContent {
            ComposeStreamingMarkdownTheme {
                LongTailBenchmarkScreen(
                    config = config,
                    refreshRateMonitor = refreshRateMonitor,
                    tableRowTelemetry = tableRowTelemetry,
                    writeResult = { json ->
                        File(requireNotNull(getExternalFilesDir(null)), ResultFileName)
                            .writeText(json)
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        if (System.getProperties()[TableRowMaterializationTelemetryProperty] === tableRowTelemetry) {
            System.getProperties().remove(TableRowMaterializationTelemetryProperty)
        }
        System.clearProperty(TableRowMaterializationBenchmarkProperty)
        super.onDestroy()
    }
}

@Composable
private fun LongTailBenchmarkScreen(
    config: LongTailBenchmarkConfig,
    refreshRateMonitor: BenchmarkRefreshRateMonitor,
    tableRowTelemetry: AtomicLongArray,
    writeResult: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session = remember(scope) {
        StreamingMarkdownSession(
            parserFactory = JetBrainsMarkdownParserFactory(),
            parentScope = scope,
        )
    }
    DisposableEffect(session) { onDispose(session::close) }
    val state by session.state.collectAsState()
    val source = remember(config) {
        benchmarkTable(
            rows = config.rows,
            columns = config.columns,
            contentProfile = config.contentProfile,
        )
    }
    val geometryState = rememberMarkdownGeometryState()
    val verticalScrollState = rememberScrollState()
    var status by remember { mutableStateOf(LongTailBenchmarkStatus.Preparing) }
    var startedAtNanos by remember { mutableLongStateOf(0L) }
    var sourceToPresentedMillis by remember { mutableStateOf<Double?>(null) }
    var resultWritten by remember { mutableStateOf(false) }
    var scrollCheckpoint by remember { mutableStateOf(TableScrollCheckpoint.Unavailable) }
    var topScrollOffsetPx by remember { mutableIntStateOf(-1) }
    var middleScrollOffsetPx by remember { mutableIntStateOf(-1) }
    var endScrollOffsetPx by remember { mutableIntStateOf(-1) }
    var measuredScrollMaximumPx by remember { mutableIntStateOf(-1) }
    var horizontalStartTelemetry by remember {
        mutableStateOf<TableRowTelemetrySnapshot?>(null)
    }
    val isScrollReady = status == LongTailBenchmarkStatus.ScrollReady
    val hasFinalScrollChrome = isScrollReady ||
        status == LongTailBenchmarkStatus.StabilizingScrollReady

    fun publishResult() {
        if (resultWritten) return
        val refreshRate = refreshRateMonitor.stopAndSnapshot()
        val rowTelemetry = tableRowTelemetry.snapshotTableRowTelemetry()
        val horizontalStart = horizontalStartTelemetry
        val horizontalNewColumnIndices = horizontalStart?.let { baseline ->
            rowTelemetry.cells.asSequence()
                .filter { (coordinate, cell) ->
                    coordinate.columnIndex.toLong() > baseline.lastAccessedColumn &&
                        cell.compositionCount > 0L &&
                        (baseline.cells[coordinate]?.compositionCount ?: 0L) == 0L
                }
                .map { (coordinate, _) -> coordinate.columnIndex }
                .toSet()
        }
        val horizontalNewColumns = horizontalNewColumnIndices?.size?.toLong() ?: -1L
        val horizontalCellCompositionDelta = if (horizontalStart == null) {
            -1L
        } else {
            (rowTelemetry.cellCompositionCount - horizontalStart.cellCompositionCount)
                .coerceAtLeast(0L)
        }
        val horizontalCellLayoutDelta = if (horizontalStart == null) {
            -1L
        } else {
            (rowTelemetry.cellLayoutCount - horizontalStart.cellLayoutCount)
                .coerceAtLeast(0L)
        }
        val horizontalNewCellFirstCompositionCount = horizontalStart?.let { baseline ->
            rowTelemetry.cells.entries.sumOf { (coordinate, cell) ->
                if (
                    coordinate.columnIndex.toLong() > baseline.lastAccessedColumn &&
                    cell.compositionCount > 0L &&
                    (baseline.cells[coordinate]?.compositionCount ?: 0L) == 0L
                ) 1L else 0L
            }
        } ?: -1L
        val horizontalNewCellFirstLayoutCount = horizontalStart?.let { baseline ->
            rowTelemetry.cells.entries.sumOf { (coordinate, cell) ->
                if (
                    coordinate.columnIndex.toLong() > baseline.lastAccessedColumn &&
                    cell.layoutCount > 0L &&
                    (baseline.cells[coordinate]?.layoutCount ?: 0L) == 0L
                ) 1L else 0L
            }
        } ?: -1L
        val horizontalNewCellRelayoutCount = horizontalStart?.let { baseline ->
            rowTelemetry.cells.entries.sumOf { (coordinate, cell) ->
                if (coordinate.columnIndex.toLong() <= baseline.lastAccessedColumn) {
                    0L
                } else {
                    val before = baseline.cells[coordinate]?.layoutCount ?: 0L
                    val delta = (cell.layoutCount - before).coerceAtLeast(0L)
                    delta - if (before == 0L && cell.layoutCount > 0L) 1L else 0L
                }
            }
        } ?: -1L
        val horizontalExistingCellRelayoutCount = horizontalStart?.let { baseline ->
            rowTelemetry.cells.entries.sumOf { (coordinate, cell) ->
                if (coordinate.columnIndex.toLong() > baseline.lastAccessedColumn) {
                    0L
                } else {
                    val before = baseline.cells[coordinate]?.layoutCount ?: 0L
                    val delta = (cell.layoutCount - before).coerceAtLeast(0L)
                    delta - if (before == 0L && cell.layoutCount > 0L) 1L else 0L
                }
            }
        } ?: -1L
        val horizontalRetainedCellCountAfterScroll = horizontalStart?.let { baseline ->
            baseline.cells.count { (coordinate, cell) ->
                cell.isActive && rowTelemetry.cells[coordinate]?.isActive == true
            }.toLong()
        } ?: -1L
        val horizontalMaterializedRowsPerNewColumn = when {
            horizontalNewColumns <= 0L || horizontalCellCompositionDelta < 0L -> -1L
            else ->
                (horizontalCellCompositionDelta + horizontalNewColumns - 1L) /
                    horizontalNewColumns
        }
        val json = buildString {
            append('{')
            append("\"scenario\":\"").append(config.name).append("\",")
            append("\"longTailTable\":true,")
            append("\"rows\":").append(config.rows).append(',')
            append("\"columns\":").append(config.columns).append(',')
            append("\"cells\":").append(config.cellCount).append(',')
            append("\"contentProfile\":\"")
                .append(config.contentProfile.wireName).append("\",")
            append("\"rowStrategy\":\"").append(config.rowStrategy.wireName).append("\",")
            append("\"tableTelemetryEnabled\":")
                .append(config.tableTelemetryEnabled).append(',')
            append("\"requestedRowStrategy\":\"")
                .append(rowTelemetry.requestedStrategy).append("\",")
            append("\"effectiveRowStrategy\":\"")
                .append(rowTelemetry.effectiveStrategy).append("\",")
            append("\"rowWindowFallbackFrames\":")
                .append(rowTelemetry.fallbackFrames).append(',')
            append("\"rowWindowFallbackCount\":")
                .append(rowTelemetry.fallbackCount).append(',')
            append("\"rowWindowPeakRows\":")
                .append(rowTelemetry.peakWindowRows).append(',')
            append("\"tableCellCompositionCount\":")
                .append(rowTelemetry.cellCompositionCount).append(',')
            append("\"tableCellLayoutCount\":")
                .append(rowTelemetry.cellLayoutCount).append(',')
            append("\"tableCellFirstCompositionCount\":")
                .append(rowTelemetry.cellFirstCompositionCount).append(',')
            append("\"tableCellRepeatCompositionCount\":")
                .append(rowTelemetry.cellRepeatCompositionCount).append(',')
            append("\"tableCellFirstLayoutCount\":")
                .append(rowTelemetry.cellFirstLayoutCount).append(',')
            append("\"tableCellRelayoutCount\":")
                .append(rowTelemetry.cellRelayoutCount).append(',')
            append("\"tableCellActiveCount\":")
                .append(rowTelemetry.activeCellCount).append(',')
            append("\"tableBatchMeasureCount\":")
                .append(rowTelemetry.batchMeasureCount).append(',')
            append("\"tableBatchedCellMeasureCount\":")
                .append(rowTelemetry.batchedCellMeasureCount).append(',')
            append("\"tableBatchVerificationCount\":")
                .append(rowTelemetry.batchVerificationCount).append(',')
            append("\"tableBatchExactMismatchCount\":")
                .append(rowTelemetry.batchExactMismatchCount).append(',')
            append("\"tableFallbackCellMeasureCount\":")
                .append(rowTelemetry.fallbackCellMeasureCount).append(',')
            append("\"accessedFirstRow\":")
                .append(rowTelemetry.firstAccessedRow).append(',')
            append("\"accessedLastRow\":")
                .append(rowTelemetry.lastAccessedRow).append(',')
            append("\"accessedFirstColumn\":")
                .append(rowTelemetry.firstAccessedColumn).append(',')
            append("\"accessedLastColumn\":")
                .append(rowTelemetry.lastAccessedColumn).append(',')
            append("\"topScrollOffsetPx\":").append(topScrollOffsetPx).append(',')
            append("\"middleScrollOffsetPx\":").append(middleScrollOffsetPx).append(',')
            append("\"endScrollOffsetPx\":").append(endScrollOffsetPx).append(',')
            append("\"verticalScrollMaximumPx\":")
                .append(measuredScrollMaximumPx).append(',')
            append("\"horizontalStartLastColumn\":")
                .append(horizontalStart?.lastAccessedColumn ?: -1L).append(',')
            append("\"horizontalNewColumns\":").append(horizontalNewColumns).append(',')
            append("\"horizontalCellCompositionDelta\":")
                .append(horizontalCellCompositionDelta).append(',')
            append("\"horizontalCellLayoutDelta\":")
                .append(horizontalCellLayoutDelta).append(',')
            append("\"horizontalNewCellFirstCompositionCount\":")
                .append(horizontalNewCellFirstCompositionCount).append(',')
            append("\"horizontalNewCellFirstLayoutCount\":")
                .append(horizontalNewCellFirstLayoutCount).append(',')
            append("\"horizontalNewCellRelayoutCount\":")
                .append(horizontalNewCellRelayoutCount).append(',')
            append("\"horizontalExistingCellRelayoutCount\":")
                .append(horizontalExistingCellRelayoutCount).append(',')
            append("\"horizontalRetainedCellCountAfterScroll\":")
                .append(horizontalRetainedCellCountAfterScroll).append(',')
            append("\"horizontalMaterializedRowsPerNewColumn\":")
                .append(horizontalMaterializedRowsPerNewColumn).append(',')
            append("\"scrollMode\":\"").append(config.mode.wireName).append("\",")
            append("\"sourceLength\":").append(source.length).append(',')
            append("\"sourceToPresentedMs\":")
                .append(sourceToPresentedMillis ?: -1.0).append(',')
            refreshRate.appendJsonFields(this)
            append("\"qualificationSchemaVersion\":2,")
            append("\"tableQualificationSchemaVersion\":")
                .append(if (config.tableTelemetryEnabled) 2 else 0)
            append('}')
        }
        writeResult(json)
        resultWritten = true
        status = LongTailBenchmarkStatus.Done
    }

    fun start() {
        if (status != LongTailBenchmarkStatus.Ready) return
        resultWritten = false
        sourceToPresentedMillis = null
        scrollCheckpoint = TableScrollCheckpoint.Unavailable
        topScrollOffsetPx = -1
        middleScrollOffsetPx = -1
        endScrollOffsetPx = -1
        measuredScrollMaximumPx = -1
        horizontalStartTelemetry = null
        startedAtNanos = SystemClock.elapsedRealtimeNanos()
        status = LongTailBenchmarkStatus.Running
        refreshRateMonitor.start()
        scope.launch {
            session.submit(MarkdownUpdate.ReplaceSnapshot(source))
        }
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        status = LongTailBenchmarkStatus.Ready
        if (config.mode != LongTailBenchmarkMode.FirstLayout) start()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Long-tail table · ${config.name}")
                Text(
                    "${config.rows} × ${config.columns} = ${config.cellCount} cells",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (config.mode == LongTailBenchmarkMode.FirstLayout) {
                    Button(
                        onClick = ::start,
                        enabled = status == LongTailBenchmarkStatus.Ready,
                    ) {
                        Text(
                            if (status == LongTailBenchmarkStatus.Ready) {
                                StartButtonText
                            } else {
                                "Running"
                            },
                        )
                    }
                }
                when (status) {
                    LongTailBenchmarkStatus.Done -> Text("RESULT ${config.name}")
                    LongTailBenchmarkStatus.ScrollReady,
                    LongTailBenchmarkStatus.StabilizingScrollReady,
                    -> {
                        Text(
                            ScrollReadyText,
                            modifier = if (isScrollReady) {
                                Modifier
                            } else {
                                Modifier
                                    .clearAndSetSemantics { }
                                    .graphicsLayer { alpha = 0f }
                            },
                        )
                        Text(scrollCheckpoint.wireText)
                    }
                    else -> Unit
                }
                if (hasFinalScrollChrome) {
                    if (
                        config.mode == LongTailBenchmarkMode.VerticalScroll ||
                        config.mode == LongTailBenchmarkMode.AlternatingScroll
                    ) {
                        when (scrollCheckpoint) {
                            TableScrollCheckpoint.Top -> Text(
                                text = ScrollToMiddleButtonText,
                                modifier = Modifier
                                    .clickable(
                                        enabled = isScrollReady,
                                        interactionSource = null,
                                        indication = null,
                                    ) {
                                        scrollCheckpoint = TableScrollCheckpoint.Moving
                                        scope.launch {
                                            val maximum = verticalScrollState.maxValue
                                            verticalScrollState.animateScrollBy(
                                                maximum / 2f - verticalScrollState.value,
                                            )
                                            withFrameNanos { }
                                            measuredScrollMaximumPx = verticalScrollState.maxValue
                                            middleScrollOffsetPx = verticalScrollState.value
                                            scrollCheckpoint = TableScrollCheckpoint.Middle
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                color = MaterialTheme.colorScheme.primary,
                            )

                            TableScrollCheckpoint.Middle -> Text(
                                text = ScrollToEndButtonText,
                                modifier = Modifier
                                    .clickable(
                                        enabled = isScrollReady,
                                        interactionSource = null,
                                        indication = null,
                                    ) {
                                        scrollCheckpoint = TableScrollCheckpoint.Moving
                                        scope.launch {
                                            val maximum = verticalScrollState.maxValue
                                            verticalScrollState.animateScrollBy(
                                                maximum.toFloat() - verticalScrollState.value,
                                            )
                                            withFrameNanos { }
                                            measuredScrollMaximumPx = verticalScrollState.maxValue
                                            endScrollOffsetPx = verticalScrollState.value
                                            scrollCheckpoint = TableScrollCheckpoint.End
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                color = MaterialTheme.colorScheme.primary,
                            )

                            else -> Unit
                        }
                    }
                    Text(
                        text = FinishScrollButtonText,
                        modifier = Modifier
                            .clickable(
                                enabled = isScrollReady,
                                interactionSource = null,
                                indication = null,
                                onClick = ::publishResult,
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .markdownGeometryViewport(geometryState)
                .verticalScroll(verticalScrollState)
                .padding(12.dp),
        ) {
            StreamingMarkdownDocument(
                state = state,
                modifier = Modifier.fillMaxWidth(),
                geometryState = geometryState,
                motionSpec = MarkdownMotionSpec(enabled = false),
                textStyle = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
                onPresentationEvent = { event ->
                    if (
                        event is MarkdownPresentationEvent.DocumentPresented &&
                        status == LongTailBenchmarkStatus.Running &&
                        !resultWritten &&
                        state.phase == StreamingSessionPhase.Streaming &&
                        event.documentRevision == state.documentRevision
                    ) {
                        val elapsedNanos = SystemClock.elapsedRealtimeNanos() - startedAtNanos
                        sourceToPresentedMillis = elapsedNanos / 1_000_000.0
                        status = when (config.mode) {
                            LongTailBenchmarkMode.FirstLayout -> {
                                publishResult()
                                LongTailBenchmarkStatus.Done
                            }
                            LongTailBenchmarkMode.HorizontalScroll,
                            LongTailBenchmarkMode.VerticalScroll,
                            LongTailBenchmarkMode.AlternatingScroll,
                            -> {
                                status = LongTailBenchmarkStatus.SettlingScroll
                                scope.launch {
                                    delay(TableWindowSettleMillis)
                                    measuredScrollMaximumPx = verticalScrollState.maxValue
                                    topScrollOffsetPx = verticalScrollState.value
                                    scrollCheckpoint = TableScrollCheckpoint.Top
                                    status = LongTailBenchmarkStatus.StabilizingScrollReady
                                    withFrameNanos { }
                                    delay(TableWindowSettleMillis)
                                    withFrameNanos { }
                                    withFrameNanos { }
                                    horizontalStartTelemetry = if (config.tableTelemetryEnabled) {
                                        tableRowTelemetry.snapshotTableRowTelemetry()
                                    } else {
                                        null
                                    }
                                    measuredScrollMaximumPx = verticalScrollState.maxValue
                                    topScrollOffsetPx = verticalScrollState.value
                                    status = LongTailBenchmarkStatus.ScrollReady
                                }
                                LongTailBenchmarkStatus.SettlingScroll
                            }
                        }
                    }
                },
            )
        }
    }
}

private data class LongTailBenchmarkConfig(
    val name: String,
    val mode: LongTailBenchmarkMode,
    val rows: Int,
    val columns: Int,
    val rowStrategy: LongTailTableRowStrategy,
    val contentProfile: LongTailTableContentProfile,
    val tableTelemetryEnabled: Boolean,
) {
    val cellCount: Int = rows * columns

    init {
        require(rows >= 2)
        require(columns >= 1)
        require(cellCount <= 500)
    }

    companion object {
        fun from(bundle: Bundle?): LongTailBenchmarkConfig = LongTailBenchmarkConfig(
            name = bundle?.getString(ExtraScenario) ?: "table-100-first-layout",
            mode = LongTailBenchmarkMode.fromWireName(bundle?.getString(ExtraMode)),
            rows = bundle?.getInt(ExtraRows, 10) ?: 10,
            columns = bundle?.getInt(ExtraColumns, 10) ?: 10,
            rowStrategy = LongTailTableRowStrategy.fromWireName(
                bundle?.getString(ExtraRowStrategy),
            ),
            contentProfile = LongTailTableContentProfile.fromWireName(
                bundle?.getString(ExtraContentProfile),
            ),
            tableTelemetryEnabled = bundle?.getBoolean(ExtraTableTelemetryEnabled, false) ?: false,
        )
    }
}

private enum class LongTailBenchmarkMode(val wireName: String) {
    FirstLayout("first-layout"),
    HorizontalScroll("horizontal-scroll"),
    VerticalScroll("vertical-scroll"),
    AlternatingScroll("alternating-scroll");

    companion object {
        fun fromWireName(value: String?): LongTailBenchmarkMode =
            entries.firstOrNull { it.wireName == value } ?: FirstLayout
    }
}

private enum class LongTailTableRowStrategy(val wireName: String) {
    AllRows("all-rows"),
    VisibleRows("visible-rows");

    companion object {
        fun fromWireName(value: String?): LongTailTableRowStrategy =
            entries.firstOrNull { it.wireName == value } ?: AllRows
    }
}

private enum class LongTailTableContentProfile(val wireName: String) {
    Standard("standard"),
    MixedWrap("mixed-wrap");

    companion object {
        fun fromWireName(value: String?): LongTailTableContentProfile =
            entries.firstOrNull { it.wireName == value } ?: Standard
    }
}

private enum class LongTailBenchmarkStatus {
    Preparing,
    Ready,
    Running,
    SettlingScroll,
    StabilizingScrollReady,
    Done,
    ScrollReady,
}

private enum class TableScrollCheckpoint(val wireText: String) {
    Unavailable("TABLE CHECKPOINT UNAVAILABLE"),
    Moving("TABLE CHECKPOINT MOVING"),
    Top("TABLE CHECKPOINT TOP"),
    Middle("TABLE CHECKPOINT MIDDLE"),
    End("TABLE CHECKPOINT END"),
}

private fun benchmarkTable(
    rows: Int,
    columns: Int,
    contentProfile: LongTailTableContentProfile,
): String = buildString {
    append('|')
    repeat(columns) { column ->
        append(" Header ").append(column + 1).append(" with width |")
    }
    append('\n').append('|')
    repeat(columns) { column ->
        append(if (column % 3 == 0) " :--- |" else if (column % 3 == 1) " :---: |" else " ---: |")
    }
    append('\n')
    repeat(rows - 1) { row ->
        append('|')
        repeat(columns) { column ->
            when (contentProfile) {
                LongTailTableContentProfile.Standard -> {
                    append(" row ").append(row + 1)
                        .append(" column ").append(column + 1)
                        .append(" 内容 |")
                }

                LongTailTableContentProfile.MixedWrap -> {
                    append(" row ").append(row + 1)
                        .append(" column ").append(column + 1).append(' ')
                    when ((row + column) % 4) {
                        0 -> append("short")
                        1 -> append("中文与 Latin words wrap across two visual lines")
                        2 -> append("a longer mixed-height cell with emphasis **bold text** and 12345")
                        else -> append("compact content")
                    }
                    append(" |")
                }
            }
        }
        append('\n')
    }
}

private const val ExtraScenario = "scenario"
private const val ExtraMode = "mode"
private const val ExtraRows = "rows"
private const val ExtraColumns = "columns"
private const val ExtraRowStrategy = "rowStrategy"
private const val ExtraContentProfile = "contentProfile"
private const val ExtraTableTelemetryEnabled = "tableTelemetryEnabled"
private const val TableRowMaterializationBenchmarkProperty =
    "com.zhijian.composestreamingmarkdown.benchmark.table-row-materialization"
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
private const val TableCellCompositionBitCount = 20
private const val TableCellLayoutBitCount = 20
private const val TableCellLayoutShift = TableCellCompositionBitCount
private const val TableCellActiveShift = TableCellLayoutShift + TableCellLayoutBitCount
private const val TableCellRowShift = TableCellActiveShift + 1
private const val TableCellColumnShift = TableCellRowShift + 9
private const val TableCellCountMask = (1L shl TableCellCompositionBitCount) - 1L
private const val TableCellCoordinateMask = 0x1ffL
private const val TableCellActiveMask = 1L shl TableCellActiveShift
private const val ResultFileName = "benchmark-result.json"
private const val StartButtonText = "Start long-tail benchmark"
private const val ScrollReadyText = "TABLE READY"
private const val FinishScrollButtonText = "Finish long-tail benchmark"
private const val ScrollToMiddleButtonText = "Scroll table to middle"
private const val ScrollToEndButtonText = "Scroll table to end"
private const val TableWindowSettleMillis = 150L

private data class TableRowTelemetrySnapshot(
    val requestedStrategy: String,
    val effectiveStrategy: String,
    val fallbackFrames: Long,
    val fallbackCount: Long,
    val peakWindowRows: Long,
    val cellCompositionCount: Long,
    val cellLayoutCount: Long,
    val firstAccessedRow: Long,
    val lastAccessedRow: Long,
    val firstAccessedColumn: Long,
    val lastAccessedColumn: Long,
    val cellFirstCompositionCount: Long,
    val cellRepeatCompositionCount: Long,
    val cellFirstLayoutCount: Long,
    val cellRelayoutCount: Long,
    val activeCellCount: Long,
    val batchMeasureCount: Long,
    val batchedCellMeasureCount: Long,
    val batchVerificationCount: Long,
    val batchExactMismatchCount: Long,
    val fallbackCellMeasureCount: Long,
    val cells: Map<TableCellCoordinate, TableCellTelemetrySnapshot>,
)

private data class TableCellCoordinate(
    val rowIndex: Int,
    val columnIndex: Int,
)

private data class TableCellTelemetrySnapshot(
    val compositionCount: Long,
    val layoutCount: Long,
    val isActive: Boolean,
)

private fun newTableRowTelemetryBuffer(): AtomicLongArray =
    AtomicLongArray(TableRowTelemetryFieldCount).apply {
        set(TableRowTelemetryRequestedStrategy, -1L)
        set(TableRowTelemetryEffectiveStrategy, -1L)
        set(TableRowTelemetryFirstAccessedRow, Long.MAX_VALUE)
        set(TableRowTelemetryLastAccessedRow, -1L)
        set(TableRowTelemetryFirstAccessedColumn, Long.MAX_VALUE)
        set(TableRowTelemetryLastAccessedColumn, -1L)
    }

private fun AtomicLongArray.snapshotTableRowTelemetry(): TableRowTelemetrySnapshot =
    TableRowTelemetrySnapshot(
        requestedStrategy = get(TableRowTelemetryRequestedStrategy).rowStrategyTelemetryName(),
        effectiveStrategy = get(TableRowTelemetryEffectiveStrategy).rowStrategyTelemetryName(),
        fallbackFrames = get(TableRowTelemetryFallbackFrames),
        fallbackCount = get(TableRowTelemetryFallbackCount),
        peakWindowRows = get(TableRowTelemetryPeakWindowRows),
        cellCompositionCount = get(TableRowTelemetryCellCompositions),
        cellLayoutCount = get(TableRowTelemetryCellLayouts),
        firstAccessedRow = get(TableRowTelemetryFirstAccessedRow).missingMinimumAsNegativeOne(),
        lastAccessedRow = get(TableRowTelemetryLastAccessedRow),
        firstAccessedColumn = get(TableRowTelemetryFirstAccessedColumn)
            .missingMinimumAsNegativeOne(),
        lastAccessedColumn = get(TableRowTelemetryLastAccessedColumn),
        cellFirstCompositionCount = get(TableRowTelemetryCellFirstCompositions),
        cellRepeatCompositionCount = get(TableRowTelemetryCellRepeatCompositions),
        cellFirstLayoutCount = get(TableRowTelemetryCellFirstLayouts),
        cellRelayoutCount = get(TableRowTelemetryCellRelayouts),
        activeCellCount = get(TableRowTelemetryActiveCells),
        batchMeasureCount = get(TableRowTelemetryBatchMeasures),
        batchedCellMeasureCount = get(TableRowTelemetryBatchedCells),
        batchVerificationCount = get(TableRowTelemetryBatchVerifications),
        batchExactMismatchCount = get(TableRowTelemetryBatchExactMismatches),
        fallbackCellMeasureCount = get(TableRowTelemetryFallbackCellMeasures),
        cells = snapshotTableCells(),
    )

private fun AtomicLongArray.snapshotTableCells(): Map<TableCellCoordinate, TableCellTelemetrySnapshot> =
    this.let { counters -> buildMap {
        for (index in TableRowTelemetryHeaderFieldCount until length()) {
            val encoded = counters.get(index)
            if (encoded == 0L) continue
            val coordinate = TableCellCoordinate(
                rowIndex = ((encoded ushr TableCellRowShift) and TableCellCoordinateMask).toInt(),
                columnIndex = ((encoded ushr TableCellColumnShift) and TableCellCoordinateMask).toInt(),
            )
            put(
                coordinate,
                TableCellTelemetrySnapshot(
                    compositionCount = encoded and TableCellCountMask,
                    layoutCount = (encoded ushr TableCellLayoutShift) and TableCellCountMask,
                    isActive = encoded and TableCellActiveMask != 0L,
                ),
            )
        }
    } }

private fun Long.rowStrategyTelemetryName(): String = when (this) {
    0L -> LongTailTableRowStrategy.AllRows.name
    1L -> LongTailTableRowStrategy.VisibleRows.name
    else -> "unobserved"
}

private fun Long.missingMinimumAsNegativeOne(): Long =
    takeUnless { it == Long.MAX_VALUE } ?: -1L
