package com.zhijian.composestreamingmarkdown.benchmark

import android.os.Bundle
import android.os.Build
import android.os.SystemClock
import android.os.Trace
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhijian.composestreamingmarkdown.compose.AndroidTextViewAlphaSpanBackend
import com.zhijian.composestreamingmarkdown.compose.AndroidDynamicLayoutTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.DrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.ExactMaskDrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.RecordedDrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.FollowMotionTelemetry
import com.zhijian.composestreamingmarkdown.compose.MarkdownMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownPresentationEvent
import com.zhijian.composestreamingmarkdown.compose.MarkdownTextSelectionConfig
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowController
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowEffect
import com.zhijian.composestreamingmarkdown.compose.StreamingGeometryEffect
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.compose.TextRenderObserver
import com.zhijian.composestreamingmarkdown.compose.TextRenderDiagnosticEvent
import com.zhijian.composestreamingmarkdown.compose.TextRenderDiagnosticSample
import com.zhijian.composestreamingmarkdown.compose.markdownGeometryViewport
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownGeometryState
import com.zhijian.composestreamingmarkdown.compose.rememberRevealLedger
import com.zhijian.composestreamingmarkdown.compose.rememberScrollEndAnchorState
import com.zhijian.composestreamingmarkdown.compose.rememberScrollViewportAdapter
import com.zhijian.composestreamingmarkdown.compose.streamingScrollEndAnchor
import com.zhijian.composestreamingmarkdown.compose.streamingScrollViewport
import com.zhijian.composestreamingmarkdown.core.BlockChange
import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSession
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSessionConfig
import com.zhijian.composestreamingmarkdown.core.StreamingPresentationCadencePolicy
import com.zhijian.composestreamingmarkdown.core.StreamingSessionDiagnosticSample
import com.zhijian.composestreamingmarkdown.core.StreamingSessionDiagnostics
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.StreamingSessionWorkStage
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserConfig
import com.zhijian.composestreamingmarkdown.parser.JetBrainsStructuralDiagnosticSnapshot
import com.zhijian.composestreamingmarkdown.parser.commonmark.CommonMarkMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class BenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val refreshRateMonitor = configureBenchmarkRefreshRate(
            BenchmarkRefreshMode.fromWireName(intent.getStringExtra(BenchmarkRefreshModeExtra)),
        )
        val config = BenchmarkConfig.from(intent.extras)
        configureRecordedAttribution(
            mode = config.recordedAttributionMode,
            isObserverEnabled = config.observerEnabled,
        )
        setContent {
            ComposeStreamingMarkdownTheme {
                BenchmarkScenarioScreen(
                    config = config,
                    refreshRateMonitor = refreshRateMonitor,
                    writeResult = { json ->
                        File(requireNotNull(getExternalFilesDir(null)), RESULT_FILE_NAME).writeText(json)
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        clearRecordedAttributionTelemetry()
        super.onDestroy()
    }
}

@Composable
private fun BenchmarkScenarioScreen(
    config: BenchmarkConfig,
    refreshRateMonitor: BenchmarkRefreshRateMonitor,
    writeResult: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val structuralDiagnostics = remember {
        AtomicReference<JetBrainsStructuralDiagnosticSnapshot?>(null)
    }
    val parserFactory = remember(config.parserBackend, structuralDiagnostics) {
        when (config.parserBackend) {
            BenchmarkParserBackend.JetBrains -> JetBrainsMarkdownParserFactory(
                JetBrainsMarkdownParserConfig(
                    structuralDiagnostics = { snapshot ->
                        structuralDiagnostics.set(snapshot)
                    },
                ),
            )
            BenchmarkParserBackend.CommonMark -> CommonMarkMarkdownParserFactory()
        }
    }
    val sessionDiagnostics = remember { BenchmarkSessionDiagnostics() }
    val session = remember(parserFactory, scope, sessionDiagnostics, config) {
        StreamingMarkdownSession(
            parserFactory = parserFactory,
            parentScope = scope,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = if (config.adaptiveCadence) {
                    StreamingPresentationCadencePolicy.Adaptive()
                } else {
                    StreamingPresentationCadencePolicy.Fixed(
                        config.minimumParseIntervalMillis,
                    )
                },
            ),
            diagnostics = sessionDiagnostics.takeIf { config.observerEnabled },
        )
    }
    DisposableEffect(session) { onDispose(session::close) }

    val state by session.state.collectAsState()
    val source = remember(config) {
        benchmarkSource(
            targetCharacters = config.targetCharacters,
            multiBlock = config.multiBlock,
            profile = config.sourceProfile,
        )
    }
    val chunks = remember(source, config.chunkSize) { source.chunked(config.chunkSize) }
    val ledger = rememberRevealLedger()
    val observer = remember(config.recordedAttributionMode) {
        BenchmarkRenderObserver(config.recordedAttributionMode)
    }
    val followController = remember(config.autoFollow) {
        StreamingFollowController(enabled = config.autoFollow)
    }
    val listState = rememberLazyListState()
    val endAnchorState = rememberScrollEndAnchorState()
    val viewport = rememberScrollViewportAdapter(listState, endAnchorState)
    val geometryState = rememberMarkdownGeometryState()
    val geometryEventCount = remember { AtomicInteger() }
    val geometryCompensationCount = remember { AtomicInteger() }
    val followTelemetry = remember { FollowMotionTelemetry() }
    val revealBackend = remember(config.backend) {
        when (config.backend) {
            BenchmarkBackend.ReferenceDrawPhase -> DrawPhaseTextRevealBackend
            BenchmarkBackend.RecordedDrawPhase -> RecordedDrawPhaseTextRevealBackend
            BenchmarkBackend.ExactMaskDrawPhase -> ExactMaskDrawPhaseTextRevealBackend
            BenchmarkBackend.TextViewAlphaSpan -> AndroidTextViewAlphaSpanBackend
            BenchmarkBackend.DynamicLayout -> AndroidDynamicLayoutTextRevealBackend
        }
    }
    StreamingFollowEffect(
        controller = followController,
        viewport = viewport,
        telemetry = followTelemetry,
    )
    StreamingGeometryEffect(
        geometryState = geometryState,
        controller = followController,
        viewport = viewport,
    )
    LaunchedEffect(geometryState) {
        geometryState.events.collect { event ->
            geometryEventCount.incrementAndGet()
            if (abs(event.requestedCompensationPx) > 1f) {
                geometryCompensationCount.incrementAndGet()
            }
        }
    }

    var status by remember { mutableStateOf(BenchmarkStatus.Ready) }
    var resultText by remember { mutableStateOf("") }
    val revisionStarts = remember { mutableMapOf<Long, Long>() }
    val sourceToRenderMillis = remember { mutableListOf<Double>() }
    var presentationSequence by remember { mutableLongStateOf(0) }
    var geometrySequence by remember { mutableLongStateOf(0) }
    var peakManagedHeapBytes by remember { mutableLongStateOf(usedManagedHeapBytes()) }
    var finalizationScheduled by remember { mutableStateOf(false) }
    var finalSettleLatencyMillis by remember { mutableLongStateOf(-1L) }
    var finalRevealSettleLatencyMillis by remember { mutableLongStateOf(-1L) }
    var finalRevealPlannedTailMillis by remember { mutableLongStateOf(-1L) }
    var finalFollowSettleLatencyMillis by remember { mutableLongStateOf(-1L) }
    var completePresentationLatencyMillis by remember { mutableStateOf(-1.0) }
    var completePresentedWhileRevealActive by remember { mutableStateOf(false) }
    var completeDidNotWaitForReveal by remember { mutableStateOf(false) }
    val maxFrameIntervalNanos = remember { AtomicLong(0L) }

    LaunchedEffect(status) {
        if (status != BenchmarkStatus.Running) return@LaunchedEffect
        var previousFrameNanos = 0L
        while (true) {
            val frameNanos = withFrameNanos { it }
            if (previousFrameNanos != 0L) {
                maxFrameIntervalNanos.getAndUpdate { previous ->
                    maxOf(previous, frameNanos - previousFrameNanos)
                }
            }
            previousFrameNanos = frameNanos
        }
    }

    fun publishResult() {
        if (status == BenchmarkStatus.Done) return
        status = BenchmarkStatus.Done
        val metrics = session.metrics.value
        val followMetrics = followTelemetry.snapshot()
        val structuralMetrics = structuralDiagnostics.get()
        val finalDistanceToEndPx = viewport.distanceToEndPx()
        val refreshRate = refreshRateMonitor.stopAndSnapshot()
        val recordedTelemetry = observer.recordedTelemetry.snapshot()
        val json = buildString {
            append('{')
            append("\"scenario\":\"").append(config.name).append("\",")
            append("\"targetCharacters\":").append(config.targetCharacters).append(',')
            append("\"chunkSize\":").append(config.chunkSize).append(',')
            append("\"intervalMillis\":").append(config.intervalMillis).append(',')
            append("\"multiBlock\":").append(config.multiBlock).append(',')
            append("\"sourceProfile\":\"").append(config.sourceProfile.wireName).append("\",")
            append("\"autoFollow\":").append(config.autoFollow).append(',')
            append("\"backend\":\"").append(config.backend.wireName).append("\",")
            append("\"parserBackend\":\"").append(config.parserBackend.wireName).append("\",")
            append("\"adaptiveCadence\":").append(config.adaptiveCadence).append(',')
            append("\"observerEnabled\":").append(config.observerEnabled).append(',')
            append("\"textSelectionEnabled\":").append(config.textSelectionEnabled).append(',')
            append("\"minimumParseIntervalMillis\":")
                .append(config.minimumParseIntervalMillis).append(',')
            append("\"sourceToRenderP50Ms\":").append(sourceToRenderMillis.percentile(0.50)).append(',')
            append("\"sourceToRenderP95Ms\":").append(sourceToRenderMillis.percentile(0.95)).append(',')
            append("\"sourceUpdateP95Ms\":")
                .append(sessionDiagnostics.percentileMillis(StreamingSessionWorkStage.SourceUpdate, 0.95))
                .append(',')
            append("\"parseP95Ms\":")
                .append(sessionDiagnostics.percentileMillis(StreamingSessionWorkStage.Parse, 0.95))
                .append(',')
            append("\"parseTransformP95Ms\":")
                .append(sessionDiagnostics.percentileMillis(StreamingSessionWorkStage.Parse, 0.95))
                .append(',')
            append("\"streamingParseP95Ms\":")
                .append(
                    sessionDiagnostics.percentileMillisExcludingRevision(
                        StreamingSessionWorkStage.Parse,
                        0.95,
                        state.documentRevision,
                    ),
                )
                .append(',')
            append("\"completeParseMs\":")
                .append(
                    sessionDiagnostics.durationMillis(
                        StreamingSessionWorkStage.Parse,
                        state.documentRevision,
                    ),
                )
                .append(',')
            append("\"diffP95Ms\":")
                .append(sessionDiagnostics.percentileMillis(StreamingSessionWorkStage.Diff, 0.95))
                .append(',')
            append("\"structuralChecks\":")
                .append(structuralMetrics?.structuralChecks ?: 0).append(',')
            append("\"structuralCorrectiveRebuilds\":")
                .append(structuralMetrics?.correctiveRebuilds ?: 0).append(',')
            append("\"structuralWindowChecks\":")
                .append(structuralMetrics?.windowChecks ?: 0).append(',')
            append("\"structuralFullCanonicalChecks\":")
                .append(structuralMetrics?.fullCanonicalChecks ?: 0).append(',')
            append("\"structuralUnexpectedTerminalCorrections\":")
                .append(structuralMetrics?.unexpectedTerminalCorrections ?: 0).append(',')
            append("\"structuralMaxCanonicalCheckMs\":")
                .append((structuralMetrics?.maxCanonicalCheckNanos ?: 0) / 1_000_000.0)
                .append(',')
            append("\"structuralMaxCheckedSourceLength\":")
                .append(structuralMetrics?.maxCheckedSourceLength ?: 0).append(',')
            append("\"structuralMaxWindowCheckMs\":")
                .append((structuralMetrics?.maxWindowCheckNanos ?: 0) / 1_000_000.0)
                .append(',')
            append("\"structuralMaxWindowCheckedSourceLength\":")
                .append(structuralMetrics?.maxWindowCheckedSourceLength ?: 0).append(',')
            append("\"activeStreamingWindowLength\":")
                .append(structuralMetrics?.activeStreamingWindowLength ?: 0).append(',')
            append("\"parserDiagnosticSamples\":")
                .append(structuralMetrics?.parserSamples ?: 0).append(',')
            append("\"averageMathScanMs\":")
                .append(structuralMetrics.averageMillis { it.totalMathScanNanos }).append(',')
            append("\"maxMathScanMs\":")
                .append((structuralMetrics?.maxMathScanNanos ?: 0) / 1_000_000.0).append(',')
            append("\"averageIncrementalConversionMs\":")
                .append(structuralMetrics.averageMillis { it.totalIncrementalConversionNanos })
                .append(',')
            append("\"maxIncrementalConversionMs\":")
                .append(
                    (structuralMetrics?.maxIncrementalConversionNanos ?: 0) / 1_000_000.0,
                )
                .append(',')
            append("\"averageStructuralGuardMs\":")
                .append(structuralMetrics.averageMillis { it.totalStructuralGuardNanos })
                .append(',')
            append("\"maxStructuralGuardMs\":")
                .append((structuralMetrics?.maxStructuralGuardNanos ?: 0) / 1_000_000.0)
                .append(',')
            append("\"averageTableStabilizerMs\":")
                .append(structuralMetrics.averageMillis { it.totalTableStabilizerNanos })
                .append(',')
            append("\"maxTableStabilizerMs\":")
                .append((structuralMetrics?.maxTableStabilizerNanos ?: 0) / 1_000_000.0)
                .append(',')
            append("\"publishedRevisions\":").append(sourceToRenderMillis.size).append(',')
            append("\"submittedParseRequests\":").append(metrics.submittedParseRequests).append(',')
            append("\"sourceSnapshots\":").append(metrics.sourceSnapshots).append(',')
            append("\"startedParses\":").append(metrics.startedParses).append(',')
            append("\"completedParses\":").append(metrics.completedParses).append(',')
            append("\"cancelledParses\":").append(metrics.cancelledParses).append(',')
            append("\"discardedParseResults\":").append(metrics.discardedParseResults).append(',')
            append("\"coalescedBeforeStart\":").append(metrics.coalescedBeforeStart).append(',')
            append("\"failedParses\":").append(metrics.failedParses).append(',')
            append("\"maximumWaitingRequests\":").append(metrics.maximumWaitingRequests).append(',')
            append("\"receivedSourceLength\":")
                .append(session.inputState.value.sourceLength).append(',')
            append("\"finalSourceLength\":").append(state.source.length).append(',')
            append("\"compositionCount\":").append(observer.compositionCount.get()).append(',')
            append("\"layoutCount\":").append(observer.layoutCount.get()).append(',')
            append("\"drawCount\":").append(observer.drawCount.get()).append(',')
            append("\"maxDrawTextPasses\":").append(observer.maxDrawTextPasses.get()).append(',')
            append("\"maxDisplayListRecordPasses\":")
                .append(observer.maxDisplayListRecordPasses.get()).append(',')
            append("\"maxDisplayListReplayPasses\":")
                .append(observer.maxDisplayListReplayPasses.get()).append(',')
            append("\"maxActiveRangeCount\":")
                .append(observer.maxActiveRangeCount.get()).append(',')
            append("\"maxMaskPathPasses\":")
                .append(observer.maxMaskPathPasses.get()).append(',')
            append("\"maxOffscreenAreaPx\":")
                .append(observer.maxOffscreenAreaPx.get()).append(',')
            appendRecordedTextTelemetryJson(recordedTelemetry)
            append("\"maxFullLayoutRebuilds\":")
                .append(observer.maxFullLayoutRebuilds.get()).append(',')
            append("\"maxIncrementalReflows\":")
                .append(observer.maxIncrementalReflows.get()).append(',')
            append("\"maxHeightChangeCount\":")
                .append(observer.maxHeightChangeCount.get()).append(',')
            append("\"maxRevealSpanStructureChanges\":")
                .append(observer.maxRevealSpanStructureChanges.get()).append(',')
            append("\"maxLayoutDurationNanos\":")
                .append(observer.maxLayoutDurationNanos.get()).append(',')
            append("\"maxReflowDurationNanos\":")
                .append(observer.maxReflowDurationNanos.get()).append(',')
            append("\"peakManagedHeapBytes\":").append(peakManagedHeapBytes).append(',')
            append("\"maxFrameIntervalMillis\":")
                .append(maxFrameIntervalNanos.get() / 1_000_000.0).append(',')
            append("\"finalSettleLatencyMillis\":").append(finalSettleLatencyMillis).append(',')
            append("\"finalRevealSettleLatencyMillis\":")
                .append(finalRevealSettleLatencyMillis).append(',')
            append("\"finalRevealPlannedTailMillis\":")
                .append(finalRevealPlannedTailMillis).append(',')
            append("\"finalFollowSettleLatencyMillis\":")
                .append(finalFollowSettleLatencyMillis).append(',')
            append("\"completePresentationLatencyMillis\":")
                .append(completePresentationLatencyMillis).append(',')
            append("\"completePresentedWhileRevealActive\":")
                .append(completePresentedWhileRevealActive).append(',')
            append("\"completeDidNotWaitForReveal\":")
                .append(completeDidNotWaitForReveal).append(',')
            append("\"finalPhase\":\"").append(state.phase.name).append("\",")
            append("\"revealSettledAtResult\":")
                .append(!ledger.hasActiveAnimations(monotonicMillis())).append(',')
            append("\"finalDistanceToEndPx\":")
                .append(if (finalDistanceToEndPx.isFinite()) finalDistanceToEndPx else "null")
                .append(',')
            append("\"followMotionRuns\":").append(followMetrics.motionRuns).append(',')
            append("\"followRetargetCount\":").append(followMetrics.retargetCount).append(',')
            append("\"followMaxActiveSegments\":")
                .append(followMetrics.maxActiveSegments).append(',')
            append("\"maxSingleFrameScrollPx\":")
                .append(followMetrics.maxSingleFrameScrollPx).append(',')
            append("\"maxVelocityViewportsPerSecond\":")
                .append(followMetrics.maxVelocityViewportsPerSecond).append(',')
            append("\"maxAccelerationViewportsPerSecondSquared\":")
                .append(followMetrics.maxAccelerationViewportsPerSecondSquared).append(',')
            append("\"followSettleLatencyP95Millis\":")
                .append(followMetrics.settleLatencyP95Millis).append(',')
            append("\"inexactDistanceFrames\":")
                .append(followMetrics.inexactDistanceFrames).append(',')
            append("\"geometryEventCount\":").append(geometryEventCount.get()).append(',')
            append("\"geometryCompensationCount\":")
                .append(geometryCompensationCount.get()).append(',')
            refreshRate.appendJsonFields(this)
            append("\"qualificationSchemaVersion\":2")
            append('}')
        }
        writeResult(json)
        resultText = "RESULT ${config.name}"
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Streaming benchmark · ${config.name}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${config.targetCharacters} chars · chunk ${config.chunkSize} · ${config.intervalMillis}ms · parse ${config.minimumParseIntervalMillis}ms · ${config.backend.wireName}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = START_BUTTON_TEXT,
                    modifier = Modifier
                        // The benchmark measures the streaming pipeline. Material ripple/shader
                        // initialization belongs to cold-start measurement, not this trace.
                        .clickable(
                            enabled = status == BenchmarkStatus.Ready,
                            interactionSource = null,
                            indication = null,
                        ) {
                            if (status != BenchmarkStatus.Ready) return@clickable
                            status = BenchmarkStatus.Running
                            maxFrameIntervalNanos.set(0L)
                            geometryEventCount.set(0)
                            geometryCompensationCount.set(0)
                            followTelemetry.reset()
                            sessionDiagnostics.reset()
                            observer.resetRecordedTelemetry()
                            completePresentationLatencyMillis = -1.0
                            completePresentedWhileRevealActive = false
                            completeDidNotWaitForReveal = false
                            refreshRateMonitor.start()
                            scope.launch {
                                chunks.forEach { chunk ->
                                    val expectedRevision = session.inputState.value.revision + 1
                                    revisionStarts[expectedRevision] =
                                        SystemClock.elapsedRealtimeNanos()
                                    session.submit(MarkdownUpdate.Append(chunk))
                                    delay(config.intervalMillis.toLong())
                                }
                                val completeRevision = session.inputState.value.revision + 1
                                revisionStarts[completeRevision] =
                                    SystemClock.elapsedRealtimeNanos()
                                session.submit(MarkdownUpdate.Complete)
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    color = if (status == BenchmarkStatus.Ready) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (resultText.isNotEmpty()) Text(resultText)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .streamingScrollViewport(endAnchorState)
                .markdownGeometryViewport(geometryState),
            contentPadding = PaddingValues(12.dp),
        ) {
            item(key = "benchmark-document") {
                StreamingMarkdownDocument(
                    state = state,
                    revealLedger = ledger,
                    revealBackend = revealBackend,
                    motionSpec = MarkdownMotionSpec(),
                    textSelectionConfig = MarkdownTextSelectionConfig(
                        enabled = config.textSelectionEnabled,
                    ),
                    geometryState = geometryState,
                    observer = observer.takeIf { config.observerEnabled },
                    modifier = Modifier
                        .fillMaxWidth()
                        .streamingScrollEndAnchor(endAnchorState),
                    textStyle = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
                    onPresentationEvent = { event ->
                        if (
                            event.sessionId != state.sessionId ||
                            event.documentRevision != state.documentRevision
                        ) return@StreamingMarkdownDocument
                        when (event) {
                            is MarkdownPresentationEvent.LayoutSizeChanged -> {
                                geometrySequence += 1
                                followController.onContentGeometryChanged(geometrySequence)
                            }

                            is MarkdownPresentationEvent.DocumentPresented -> {
                                val presentedAtNanos = SystemClock.elapsedRealtimeNanos()
                                val presentationLatencyMillis =
                                    revisionStarts.remove(event.documentRevision)?.let { startNanos ->
                                        ((presentedAtNanos - startNanos) / 1_000_000.0).also {
                                            sourceToRenderMillis += it
                                        }
                                    }
                                revisionStarts.keys.removeAll { it < event.documentRevision }
                                peakManagedHeapBytes = maxOf(peakManagedHeapBytes, usedManagedHeapBytes())
                                val visibleChange = state.diff?.changes?.any {
                                    it !is BlockChange.Unchanged
                                } == true
                                if (visibleChange) {
                                    presentationSequence += 1
                                    followController.onContentChanged(presentationSequence)
                                }
                                if (
                                    state.phase == StreamingSessionPhase.Completed &&
                                    !finalizationScheduled
                                ) {
                                    finalizationScheduled = true
                                    finalRevealPlannedTailMillis =
                                        ledger.remainingVisualTailMillis(monotonicMillis())
                                    completePresentationLatencyMillis =
                                        presentationLatencyMillis ?: -1.0
                                    completePresentedWhileRevealActive =
                                        ledger.hasActiveAnimations(monotonicMillis())
                                    completeDidNotWaitForReveal =
                                        completePresentedWhileRevealActive &&
                                            finalRevealPlannedTailMillis > 0L
                                    followController.onGenerationComplete()
                                    scope.launch {
                                        val settleStartedAt = SystemClock.elapsedRealtime()
                                        val deadline = settleStartedAt + FINAL_SETTLE_TIMEOUT_MILLIS
                                        while (SystemClock.elapsedRealtime() < deadline) {
                                            val elapsed = SystemClock.elapsedRealtime() - settleStartedAt
                                            val revealActive = ledger.hasActiveAnimations(monotonicMillis())
                                            val followPending = config.autoFollow &&
                                                viewport.distanceToEndPx() > FINAL_DISTANCE_EPSILON_PX
                                            if (!revealActive && finalRevealSettleLatencyMillis < 0L) {
                                                finalRevealSettleLatencyMillis = elapsed
                                            }
                                            if (!followPending && finalFollowSettleLatencyMillis < 0L) {
                                                finalFollowSettleLatencyMillis = elapsed
                                            }
                                            if (!revealActive && !followPending) break
                                            withFrameNanos { }
                                        }
                                        finalSettleLatencyMillis =
                                            SystemClock.elapsedRealtime() - settleStartedAt
                                        publishResult()
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private data class BenchmarkConfig(
    val name: String,
    val targetCharacters: Int,
    val chunkSize: Int,
    val intervalMillis: Int,
    val multiBlock: Boolean,
    val autoFollow: Boolean,
    val backend: BenchmarkBackend,
    val parserBackend: BenchmarkParserBackend,
    val minimumParseIntervalMillis: Long,
    val adaptiveCadence: Boolean,
    val observerEnabled: Boolean,
    val textSelectionEnabled: Boolean,
    val sourceProfile: BenchmarkSourceProfile,
    val recordedAttributionMode: RecordedAttributionMode,
) {
    init {
        require(targetCharacters > 0)
        require(chunkSize > 0)
        require(intervalMillis >= 0)
    }

    companion object {
        fun from(bundle: Bundle?): BenchmarkConfig = BenchmarkConfig(
            name = bundle?.getString(EXTRA_SCENARIO) ?: "default",
            targetCharacters = bundle?.getInt(EXTRA_TARGET_CHARACTERS, 1_000) ?: 1_000,
            chunkSize = bundle?.getInt(EXTRA_CHUNK_SIZE, 16) ?: 16,
            intervalMillis = bundle?.getInt(EXTRA_INTERVAL_MILLIS, 16) ?: 16,
            multiBlock = bundle?.getBoolean(EXTRA_MULTI_BLOCK, false) ?: false,
            autoFollow = bundle?.getBoolean(EXTRA_AUTO_FOLLOW, true) ?: true,
            backend = BenchmarkBackend.fromWireName(bundle?.getString(EXTRA_BACKEND)),
            parserBackend = BenchmarkParserBackend.fromWireName(
                bundle?.getString(EXTRA_PARSER_BACKEND),
            ),
            minimumParseIntervalMillis = bundle?.getLong(EXTRA_PARSE_INTERVAL_MILLIS, 16L) ?: 16L,
            adaptiveCadence = bundle?.getBoolean(EXTRA_ADAPTIVE_CADENCE, true) ?: true,
            observerEnabled = bundle?.getBoolean(EXTRA_OBSERVER_ENABLED, true) ?: true,
            textSelectionEnabled = bundle?.getBoolean(EXTRA_TEXT_SELECTION_ENABLED, true) ?: true,
            sourceProfile = BenchmarkSourceProfile.fromWireName(
                bundle?.getString(EXTRA_SOURCE_PROFILE),
            ),
            recordedAttributionMode = RecordedAttributionMode.fromWireName(
                bundle?.getString(RecordedAttributionExtra),
            ),
        )
    }
}

private enum class BenchmarkSourceProfile(val wireName: String) {
    Plain("plain"),
    Structure("structure");

    companion object {
        fun fromWireName(value: String?): BenchmarkSourceProfile = entries.firstOrNull {
            it.wireName == value
        } ?: Plain
    }
}

private enum class BenchmarkParserBackend(val wireName: String) {
    JetBrains("jetbrains"),
    CommonMark("commonmark");

    companion object {
        fun fromWireName(value: String?): BenchmarkParserBackend = entries.firstOrNull {
            it.wireName == value
        } ?: JetBrains
    }
}

private enum class BenchmarkBackend(val wireName: String) {
    ReferenceDrawPhase("draw-phase-reference"),
    RecordedDrawPhase("draw-phase-recorded"),
    ExactMaskDrawPhase("draw-phase-exact-mask"),
    TextViewAlphaSpan("textview-alpha-span"),
    DynamicLayout("dynamic-layout");

    companion object {
        fun fromWireName(value: String?): BenchmarkBackend = when (value) {
            // Preserve old local replay intents while making the current default unambiguous.
            "legacy-draw-phase" -> ReferenceDrawPhase
            "draw-phase" -> ExactMaskDrawPhase
            else -> entries.firstOrNull { it.wireName == value } ?: ReferenceDrawPhase
        }
    }
}

private enum class BenchmarkStatus { Ready, Running, Done }

private class BenchmarkRenderObserver(
    attributionMode: RecordedAttributionMode,
) : TextRenderObserver {
    val recordedTelemetry = RecordedTextBenchmarkTelemetry(attributionMode)
    val compositionCount = AtomicInteger()
    val layoutCount = AtomicInteger()
    val drawCount = AtomicInteger()
    val maxDrawTextPasses = AtomicInteger()
    val maxDisplayListRecordPasses = AtomicInteger()
    val maxDisplayListReplayPasses = AtomicInteger()
    val maxActiveRangeCount = AtomicInteger()
    val maxMaskPathPasses = AtomicInteger()
    val maxOffscreenAreaPx = java.util.concurrent.atomic.AtomicLong()
    val maxFullLayoutRebuilds = AtomicInteger()
    val maxIncrementalReflows = AtomicInteger()
    val maxHeightChangeCount = AtomicInteger()
    val maxRevealSpanStructureChanges = AtomicInteger()
    val maxLayoutDurationNanos = java.util.concurrent.atomic.AtomicLong()
    val maxReflowDurationNanos = java.util.concurrent.atomic.AtomicLong()

    override fun onComposition() {
        compositionCount.incrementAndGet()
    }

    override fun onLayout() {
        layoutCount.incrementAndGet()
    }

    override fun onDraw(drawTextPasses: Int) {
        drawCount.incrementAndGet()
        maxDrawTextPasses.getAndUpdate { previous -> maxOf(previous, drawTextPasses) }
    }

    override fun onDiagnosticSample(sample: TextRenderDiagnosticSample) {
        recordedTelemetry.onDiagnosticSample(sample)
        maxActiveRangeCount.getAndUpdate { maxOf(it, sample.activeRangeCount) }
        maxDisplayListRecordPasses.getAndUpdate { maxOf(it, sample.displayListRecordPasses) }
        maxDisplayListReplayPasses.getAndUpdate { maxOf(it, sample.displayListReplayPasses) }
        maxMaskPathPasses.getAndUpdate { maxOf(it, sample.maskPathPasses) }
        maxOffscreenAreaPx.getAndUpdate { maxOf(it, sample.offscreenAreaPx) }
        maxFullLayoutRebuilds.getAndUpdate { maxOf(it, sample.fullLayoutRebuilds) }
        maxIncrementalReflows.getAndUpdate { maxOf(it, sample.incrementalReflows) }
        maxHeightChangeCount.getAndUpdate { maxOf(it, sample.heightChangeCount) }
        maxRevealSpanStructureChanges.getAndUpdate {
            maxOf(it, sample.revealSpanStructureChanges)
        }
        when (sample.event) {
            TextRenderDiagnosticEvent.Layout ->
                maxLayoutDurationNanos.getAndUpdate { maxOf(it, sample.durationNanos) }

            TextRenderDiagnosticEvent.FullLayoutRebuild,
            TextRenderDiagnosticEvent.IncrementalReflow,
            -> maxReflowDurationNanos.getAndUpdate { maxOf(it, sample.durationNanos) }

            TextRenderDiagnosticEvent.Composition,
            TextRenderDiagnosticEvent.Draw,
            TextRenderDiagnosticEvent.Release,
            -> Unit
        }
    }

    fun resetRecordedTelemetry() {
        recordedTelemetry.reset()
    }
}

private class BenchmarkSessionDiagnostics : StreamingSessionDiagnostics {
    private val lock = Any()
    private val durations = StreamingSessionWorkStage.entries.associateWith {
        mutableListOf<Long>()
    }
    private val durationsByRevision = StreamingSessionWorkStage.entries.associateWith {
        mutableMapOf<Long, Long>()
    }

    override fun onStageStarted(stage: StreamingSessionWorkStage, revision: Long) {
        if (Build.VERSION.SDK_INT >= 29) {
            Trace.beginAsyncSection(stage.traceName, stage.traceCookie(revision))
        }
    }

    override fun onStageFinished(sample: StreamingSessionDiagnosticSample) {
        if (Build.VERSION.SDK_INT >= 29) {
            Trace.endAsyncSection(sample.stage.traceName, sample.stage.traceCookie(sample.revision))
        }
        synchronized(lock) {
            durations.getValue(sample.stage) += sample.durationNanos
            durationsByRevision.getValue(sample.stage)[sample.revision] = sample.durationNanos
        }
    }

    fun reset() {
        synchronized(lock) {
            durations.values.forEach(MutableList<Long>::clear)
            durationsByRevision.values.forEach(MutableMap<Long, Long>::clear)
        }
    }

    fun percentileMillis(stage: StreamingSessionWorkStage, fraction: Double): Double =
        synchronized(lock) {
            durations.getValue(stage).map { it / 1_000_000.0 }.percentile(fraction)
        }

    fun durationMillis(stage: StreamingSessionWorkStage, revision: Long): Double =
        synchronized(lock) {
            durationsByRevision.getValue(stage)[revision]?.div(1_000_000.0) ?: 0.0
        }

    fun percentileMillisExcludingRevision(
        stage: StreamingSessionWorkStage,
        fraction: Double,
        excludedRevision: Long,
    ): Double = synchronized(lock) {
        durationsByRevision.getValue(stage)
            .asSequence()
            .filter { (revision, _) -> revision != excludedRevision }
            .map { (_, durationNanos) -> durationNanos / 1_000_000.0 }
            .toList()
            .percentile(fraction)
    }
}

private val StreamingSessionWorkStage.traceName: String
    get() = when (this) {
        StreamingSessionWorkStage.SourceUpdate -> "CSM/SourceUpdate"
        StreamingSessionWorkStage.Parse -> "CSM/Parse"
        StreamingSessionWorkStage.Diff -> "CSM/Diff"
    }

private fun StreamingSessionWorkStage.traceCookie(revision: Long): Int =
    ((revision xor (revision ushr 32)).toInt() * 31) + ordinal

private fun benchmarkSource(
    targetCharacters: Int,
    multiBlock: Boolean,
    profile: BenchmarkSourceProfile,
): String {
    if (profile == BenchmarkSourceProfile.Structure) {
        return buildString(targetCharacters + STRUCTURE_BENCHMARK_FRAGMENT.length) {
            while (length < targetCharacters) append(STRUCTURE_BENCHMARK_FRAGMENT)
        }.take(targetCharacters)
    }
    val sentence =
        "Streaming Markdown keeps stable blocks readable while the latest paragraph grows. "
    return buildString(targetCharacters + 100) {
        while (length < targetCharacters) {
            if (multiBlock && isNotEmpty() && length % 800 < sentence.length) append("\n\n")
            append(sentence)
        }
    }.take(targetCharacters)
}

private fun List<Double>.percentile(fraction: Double): Double {
    if (isEmpty()) return 0.0
    val sorted = sorted()
    val index = ceil((sorted.size - 1) * fraction).toInt().coerceIn(sorted.indices)
    return sorted[index]
}

private inline fun JetBrainsStructuralDiagnosticSnapshot?.averageMillis(
    totalNanos: (JetBrainsStructuralDiagnosticSnapshot) -> Long,
): Double {
    val snapshot = this ?: return 0.0
    if (snapshot.parserSamples == 0L) return 0.0
    return totalNanos(snapshot) / snapshot.parserSamples / 1_000_000.0
}

private fun usedManagedHeapBytes(): Long = Runtime.getRuntime().run { totalMemory() - freeMemory() }

private fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L

private const val START_BUTTON_TEXT = "Start benchmark"
private const val RESULT_FILE_NAME = "benchmark-result.json"
private const val EXTRA_SCENARIO = "scenario"
private const val EXTRA_TARGET_CHARACTERS = "targetCharacters"
private const val EXTRA_CHUNK_SIZE = "chunkSize"
private const val EXTRA_INTERVAL_MILLIS = "intervalMillis"
private const val EXTRA_MULTI_BLOCK = "multiBlock"
private const val EXTRA_AUTO_FOLLOW = "autoFollow"
private const val EXTRA_BACKEND = "backend"
private const val EXTRA_PARSER_BACKEND = "parserBackend"
private const val EXTRA_PARSE_INTERVAL_MILLIS = "minimumParseIntervalMillis"
private const val EXTRA_ADAPTIVE_CADENCE = "adaptiveCadence"
private const val EXTRA_OBSERVER_ENABLED = "observerEnabled"
private const val EXTRA_TEXT_SELECTION_ENABLED = "textSelectionEnabled"
private const val EXTRA_SOURCE_PROFILE = "sourceProfile"
private const val FINAL_SETTLE_TIMEOUT_MILLIS = 2_000L
private const val FINAL_DISTANCE_EPSILON_PX = 1f

private val STRUCTURE_BENCHMARK_FRAGMENT = """
    ## 结构检查点

    ```kotlin
    val first = 1

    val second = 2
    ```

    围栏后的正文保持在代码块外。

    - 宽松列表第一项

      同一列表项中的第二段。

      > 列表项中的引用。

      | 结构 | 终态 |
      |---|---|
      | 表格 | 稳定 |

          列表项中的缩进代码。

    - 宽松列表第二项

    1. 有序列表第一项

    2. 有序列表第二项

    ~~~~text
    波浪线围栏

    内部空行
    ~~~~

""".trimIndent() + "\n"
