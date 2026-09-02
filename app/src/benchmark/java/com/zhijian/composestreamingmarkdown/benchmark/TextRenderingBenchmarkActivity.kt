package com.zhijian.composestreamingmarkdown.benchmark

import android.os.Bundle
import android.os.SystemClock
import android.os.Trace
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.zhijian.composestreamingmarkdown.compose.AndroidDynamicLayoutTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.AndroidTextViewAlphaSpanBackend
import com.zhijian.composestreamingmarkdown.compose.DrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.ExactMaskDrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.RecordedDrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.MarkdownMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownPresentationEvent
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.compose.TextRenderDiagnosticEvent
import com.zhijian.composestreamingmarkdown.compose.TextRenderDiagnosticSample
import com.zhijian.composestreamingmarkdown.compose.TextRenderObserver
import com.zhijian.composestreamingmarkdown.compose.TextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.rememberRevealLedger
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MotionIntent
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.RevealSegment
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Separates text drawing and text reflow from parsing, diffing, and automatic scrolling. */
class TextRenderingBenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val refreshRateMonitor = configureBenchmarkRefreshRate(
            BenchmarkRefreshMode.fromWireName(intent.getStringExtra(BenchmarkRefreshModeExtra)),
        )
        val config = TextRenderingBenchmarkConfig.from(intent.extras)
        configureRecordedAttribution(
            mode = config.recordedAttributionMode,
            isObserverEnabled = config.observerEnabled,
        )
        setContent {
            ComposeStreamingMarkdownTheme {
                TextRenderingBenchmarkScreen(
                    config = config,
                    refreshRateMonitor = refreshRateMonitor,
                    writeResult = { json ->
                        File(requireNotNull(getExternalFilesDir(null)), TextResultFileName)
                            .writeText(json)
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
private fun TextRenderingBenchmarkScreen(
    config: TextRenderingBenchmarkConfig,
    refreshRateMonitor: BenchmarkRefreshRateMonitor,
    writeResult: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val source = remember(config.targetCharacters) {
        isolatedBenchmarkSource(config.targetCharacters)
    }
    val backend = remember(config.backend) { config.backend.create() }
    val initialState = remember(source, config.mode) {
        when (config.mode) {
            TextBenchmarkMode.DrawOnly,
            TextBenchmarkMode.ResetLifecycle,
            TextBenchmarkMode.OffscreenReentry,
            -> isolatedDocumentState(source, revision = 1)
            TextBenchmarkMode.LayoutOnly -> isolatedInitialState()
        }
    }
    var state by remember { mutableStateOf(initialState) }
    val ledger = rememberRevealLedger()
    val observer = remember(config.recordedAttributionMode) {
        IsolatedTextRenderObserver(config.recordedAttributionMode)
    }
    var isReady by remember { mutableStateOf(false) }
    var resultText by remember { mutableStateOf("") }
    var peakManagedHeapBytes by remember { mutableLongStateOf(isolatedUsedHeapBytes()) }
    var heightChangeCount by remember { mutableLongStateOf(0L) }
    var lifecycleCyclesCompleted by remember { mutableStateOf(0) }
    var isContentVisible by remember { mutableStateOf(true) }
    val lazyListState = rememberLazyListState()
    val revisionStarts = remember { mutableMapOf<Long, Long>() }
    val sourceToRenderMillis = remember { mutableListOf<Double>() }
    val runStarted = remember { AtomicBoolean(false) }
    val resultPublished = remember { AtomicBoolean(false) }
    val measurementActive = remember { AtomicBoolean(false) }

    fun publishResult() {
        if (!resultPublished.compareAndSet(false, true)) return
        measurementActive.set(false)
        val refreshRate = refreshRateMonitor.stopAndSnapshot()
        val recordedTelemetry = observer.recordedTelemetry.snapshot()
        val json = buildString {
            append('{')
            append("\"scenario\":\"").append(config.name).append("\",")
            append("\"textRenderingOnly\":true,")
            append("\"mode\":\"").append(config.mode.wireName).append("\",")
            append("\"backend\":\"").append(config.backend.wireName).append("\",")
            append("\"observerEnabled\":").append(config.observerEnabled).append(',')
            append("\"targetCharacters\":").append(config.targetCharacters).append(',')
            append("\"chunkSize\":").append(config.chunkSize).append(',')
            append("\"intervalMillis\":").append(config.intervalMillis).append(',')
            append("\"revealCharacters\":").append(config.revealCharacters).append(',')
            append("\"lifecycleCyclesRequested\":").append(config.lifecycleCycles).append(',')
            append("\"lifecycleCyclesCompleted\":").append(lifecycleCyclesCompleted).append(',')
            append("\"sourceToRenderP50Ms\":")
                .append(sourceToRenderMillis.isolatedPercentile(0.50)).append(',')
            append("\"sourceToRenderP95Ms\":")
                .append(sourceToRenderMillis.isolatedPercentile(0.95)).append(',')
            append("\"compositionCount\":").append(observer.compositionCount.get()).append(',')
            append("\"layoutCount\":").append(observer.layoutCount.get()).append(',')
            append("\"drawCount\":").append(observer.drawCount.get()).append(',')
            append("\"maxDrawTextPasses\":").append(observer.maxDrawTextPasses.get()).append(',')
            append("\"maxDisplayListRecordPasses\":")
                .append(observer.maxDisplayListRecordPasses.get()).append(',')
            append("\"maxDisplayListReplayPasses\":")
                .append(observer.maxDisplayListReplayPasses.get()).append(',')
            append("\"maxActiveRangeCount\":").append(observer.maxActiveRangeCount.get()).append(',')
            append("\"maxMaskPathPasses\":").append(observer.maxMaskPathPasses.get()).append(',')
            append("\"maxOffscreenAreaPx\":").append(observer.maxOffscreenAreaPx.get()).append(',')
            appendRecordedTextTelemetryJson(recordedTelemetry)
            append("\"maxFullLayoutRebuilds\":")
                .append(observer.maxFullLayoutRebuilds.get()).append(',')
            append("\"maxIncrementalReflows\":")
                .append(observer.maxIncrementalReflows.get()).append(',')
            append("\"backendHeightChangeCount\":")
                .append(observer.maxHeightChangeCount.get()).append(',')
            append("\"maxRevealSpanStructureChanges\":")
                .append(observer.maxRevealSpanStructureChanges.get()).append(',')
            append("\"presentationHeightChangeCount\":").append(heightChangeCount).append(',')
            append("\"maxLayoutDurationNanos\":")
                .append(observer.maxLayoutDurationNanos.get()).append(',')
            append("\"maxReflowDurationNanos\":")
                .append(observer.maxReflowDurationNanos.get()).append(',')
            append("\"peakManagedHeapBytes\":").append(peakManagedHeapBytes).append(',')
            append("\"revealSettledAtResult\":")
                .append(!ledger.hasActiveAnimations(isolatedMonotonicMillis())).append(',')
            refreshRate.appendJsonFields(this)
            append("\"qualificationSchemaVersion\":2")
            append('}')
        }
        writeResult(json)
        resultText = "RESULT ${config.name}"
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        observer.reset()
        isReady = true
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Text rendering · ${config.name}")
                Text(
                    "${config.mode.wireName} · ${config.backend.wireName} · " +
                        "${config.targetCharacters} chars",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = TextRenderingStartButtonText,
                    modifier = Modifier
                        // Keep ripple and Material shader initialization outside draw/layout
                        // measurements. Cold startup has its own benchmark.
                        .clickable(
                            enabled = isReady,
                            interactionSource = null,
                            indication = null,
                        ) {
                            if (!runStarted.compareAndSet(false, true)) return@clickable
                            measurementActive.set(true)
                            refreshRateMonitor.start()
                            observer.reset()
                            peakManagedHeapBytes = isolatedUsedHeapBytes()
                            heightChangeCount = 0L
                            lifecycleCyclesCompleted = 0
                            isContentVisible = true
                            scope.launch {
                                when (config.mode) {
                                    TextBenchmarkMode.DrawOnly -> {
                                        state = isolatedDrawOnlyState(
                                            initial = initialState,
                                            revealCharacters = config.revealCharacters,
                                            segmentCharacters = config.chunkSize,
                                        )
                                        delay(IsolatedRevealSettleMillis)
                                    }

                                    TextBenchmarkMode.LayoutOnly -> {
                                        var revision = 0L
                                        var endExclusive = 0
                                        while (endExclusive < source.length) {
                                            endExclusive = (endExclusive + config.chunkSize)
                                                .coerceAtMost(source.length)
                                            revision += 1
                                            val startedAt = SystemClock.elapsedRealtimeNanos()
                                            Trace.beginSection(IsolatedSourceUpdateTrace)
                                            try {
                                                state = isolatedDocumentState(
                                                    source = source.substring(0, endExclusive),
                                                    revision = revision,
                                                    previous = state,
                                                )
                                                revisionStarts[revision] = startedAt
                                            } finally {
                                                Trace.endSection()
                                            }
                                            peakManagedHeapBytes = maxOf(
                                                peakManagedHeapBytes,
                                                isolatedUsedHeapBytes(),
                                            )
                                            if (config.intervalMillis == 0) {
                                                withFrameNanos { }
                                            } else {
                                                delay(config.intervalMillis.toLong())
                                            }
                                        }
                                        delay(IsolatedLayoutSettleMillis)
                                    }

                                    TextBenchmarkMode.ResetLifecycle -> {
                                        repeat(config.lifecycleCycles) { cycle ->
                                            isContentVisible = false
                                            withFrameNanos { }
                                            ledger.clear()
                                            val sessionState = isolatedDrawOnlyState(
                                                initial = initialState,
                                                revealCharacters = config.revealCharacters,
                                                segmentCharacters = config.chunkSize,
                                            ).copy(sessionId = "$IsolatedSessionId-reset-${cycle + 1}")
                                            state = sessionState
                                            isContentVisible = true
                                            withFrameNanos { }
                                            withFrameNanos { }
                                            lifecycleCyclesCompleted = cycle + 1
                                        }
                                        delay(IsolatedRevealSettleMillis)
                                    }

                                    TextBenchmarkMode.OffscreenReentry -> {
                                        state = isolatedDrawOnlyState(
                                            initial = initialState,
                                            revealCharacters = config.revealCharacters,
                                            segmentCharacters = config.chunkSize,
                                        )
                                        delay(IsolatedRevealSettleMillis)
                                        repeat(config.lifecycleCycles) { cycle ->
                                            lazyListState.scrollToItem(1)
                                            withFrameNanos { }
                                            withFrameNanos { }
                                            lazyListState.scrollToItem(0)
                                            withFrameNanos { }
                                            withFrameNanos { }
                                            lifecycleCyclesCompleted = cycle + 1
                                        }
                                    }
                                }
                                if (
                                    config.mode == TextBenchmarkMode.ResetLifecycle ||
                                    config.mode == TextBenchmarkMode.OffscreenReentry
                                ) {
                                    // MemoryUsageMetric(Last) needs a post-lifecycle heap sample;
                                    // keep this explicit GC confined to the retention cases.
                                    Runtime.getRuntime().gc()
                                    delay(IsolatedLifecycleGcSettleMillis)
                                    withFrameNanos { }
                                }
                                peakManagedHeapBytes = maxOf(
                                    peakManagedHeapBytes,
                                    isolatedUsedHeapBytes(),
                                )
                                publishResult()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    color = if (isReady) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (resultText.isNotEmpty()) Text(resultText)
            }
        }

        val markdownContent: @Composable () -> Unit = {
            if (isContentVisible) {
                StreamingMarkdownDocument(
                    state = state,
                    revealLedger = ledger,
                    revealBackend = backend,
                    motionSpec = MarkdownMotionSpec(
                        enabled = config.mode != TextBenchmarkMode.LayoutOnly,
                    ),
                    observer = observer.takeIf { config.observerEnabled },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
                    onPresentationEvent = { event ->
                        when (event) {
                            is MarkdownPresentationEvent.DocumentPresented -> {
                                revisionStarts.remove(event.documentRevision)?.let { startNanos ->
                                    sourceToRenderMillis +=
                                        (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0
                                }
                                revisionStarts.keys.removeAll { it < event.documentRevision }
                            }

                            is MarkdownPresentationEvent.LayoutSizeChanged -> {
                                if (measurementActive.get()) heightChangeCount += 1
                            }
                        }
                    },
                )
            }
        }
        if (config.mode == TextBenchmarkMode.OffscreenReentry) {
            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .weight(1f)
                    .padding(12.dp),
            ) {
                item(key = "markdown") { markdownContent() }
                item(key = "offscreen-target") { Spacer(Modifier.height(2_000.dp)) }
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                markdownContent()
            }
        }
    }
}

private data class TextRenderingBenchmarkConfig(
    val name: String,
    val mode: TextBenchmarkMode,
    val backend: TextBenchmarkBackend,
    val targetCharacters: Int,
    val chunkSize: Int,
    val intervalMillis: Int,
    val revealCharacters: Int,
    val observerEnabled: Boolean,
    val lifecycleCycles: Int,
    val recordedAttributionMode: RecordedAttributionMode,
) {
    init {
        require(targetCharacters > 0)
        require(chunkSize > 0)
        require(intervalMillis >= 0)
        require(revealCharacters > 0)
        require(lifecycleCycles > 0)
    }

    companion object {
        fun from(bundle: Bundle?): TextRenderingBenchmarkConfig = TextRenderingBenchmarkConfig(
            name = bundle?.getString(TextExtraScenario) ?: "text-rendering-default",
            mode = TextBenchmarkMode.fromWireName(bundle?.getString(TextExtraMode)),
            backend = TextBenchmarkBackend.fromWireName(bundle?.getString(TextExtraBackend)),
            targetCharacters = bundle?.getInt(TextExtraTargetCharacters, 10_000) ?: 10_000,
            chunkSize = bundle?.getInt(TextExtraChunkSize, 16) ?: 16,
            intervalMillis = bundle?.getInt(TextExtraIntervalMillis, 16) ?: 16,
            revealCharacters = bundle?.getInt(TextExtraRevealCharacters, 1_000) ?: 1_000,
            observerEnabled = bundle?.getBoolean(TextExtraObserverEnabled, true) ?: true,
            lifecycleCycles = bundle?.getInt(TextExtraLifecycleCycles, 20) ?: 20,
            recordedAttributionMode = RecordedAttributionMode.fromWireName(
                bundle?.getString(RecordedAttributionExtra),
            ),
        )
    }
}

private enum class TextBenchmarkMode(val wireName: String) {
    DrawOnly("draw-only"),
    LayoutOnly("layout-only"),
    ResetLifecycle("reset-lifecycle"),
    OffscreenReentry("offscreen-reentry");

    companion object {
        fun fromWireName(value: String?): TextBenchmarkMode = entries.firstOrNull {
            it.wireName == value
        } ?: DrawOnly
    }
}

private enum class TextBenchmarkBackend(
    val wireName: String,
    val create: () -> TextRevealBackend,
) {
    ReferenceDraw("draw-phase-reference", { DrawPhaseTextRevealBackend }),
    RecordedDraw("draw-phase-recorded", { RecordedDrawPhaseTextRevealBackend }),
    ExactMaskDraw("draw-phase-exact-mask", { ExactMaskDrawPhaseTextRevealBackend }),
    TextView("textview-alpha-span", { AndroidTextViewAlphaSpanBackend }),
    DynamicLayout("dynamic-layout", { AndroidDynamicLayoutTextRevealBackend });

    companion object {
        fun fromWireName(value: String?): TextBenchmarkBackend = when (value) {
            "legacy-draw-phase" -> ReferenceDraw
            "draw-phase" -> ExactMaskDraw
            else -> entries.firstOrNull { it.wireName == value } ?: ReferenceDraw
        }
    }
}

private class IsolatedTextRenderObserver(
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
    val maxOffscreenAreaPx = AtomicLong()
    val maxFullLayoutRebuilds = AtomicInteger()
    val maxIncrementalReflows = AtomicInteger()
    val maxHeightChangeCount = AtomicInteger()
    val maxRevealSpanStructureChanges = AtomicInteger()
    val maxLayoutDurationNanos = AtomicLong()
    val maxReflowDurationNanos = AtomicLong()

    override fun onComposition() {
        compositionCount.incrementAndGet()
    }

    override fun onLayout() {
        layoutCount.incrementAndGet()
    }

    override fun onDraw(drawTextPasses: Int) {
        drawCount.incrementAndGet()
        maxDrawTextPasses.getAndUpdate { maxOf(it, drawTextPasses) }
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

    fun reset() {
        recordedTelemetry.reset()
        compositionCount.set(0)
        layoutCount.set(0)
        drawCount.set(0)
        maxDrawTextPasses.set(0)
        maxDisplayListRecordPasses.set(0)
        maxDisplayListReplayPasses.set(0)
        maxActiveRangeCount.set(0)
        maxMaskPathPasses.set(0)
        maxOffscreenAreaPx.set(0)
        maxFullLayoutRebuilds.set(0)
        maxIncrementalReflows.set(0)
        maxHeightChangeCount.set(0)
        maxRevealSpanStructureChanges.set(0)
        maxLayoutDurationNanos.set(0)
        maxReflowDurationNanos.set(0)
    }
}

private fun isolatedInitialState() = MarkdownDocumentState.initial(IsolatedSessionId)

private fun isolatedDocumentState(
    source: String,
    revision: Long,
    previous: MarkdownDocumentState = isolatedInitialState(),
): MarkdownDocumentState {
    val parsed = if (source.isEmpty()) {
        MarkdownDocument.Empty
    } else {
        MarkdownDocument.of(
            blocks = listOf(
                ParagraphBlock(
                    id = IsolatedBlockId,
                    sourceRange = SourceRange(0, source.length),
                    content = InlineContent.plain(source),
                    contentVersion = revision,
                ),
            ),
            sourceLength = source.length,
        )
    }
    val diff = DocumentDiffer().diff(previous.document, parsed)
    return MarkdownDocumentState(
        sessionId = IsolatedSessionId,
        revision = revision,
        documentRevision = revision,
        source = source,
        document = diff.document,
        diff = diff,
        motionPlan = MotionPlanner().plan(revision, diff),
        phase = StreamingSessionPhase.Streaming,
    )
}

private fun isolatedDrawOnlyState(
    initial: MarkdownDocumentState,
    revealCharacters: Int,
    segmentCharacters: Int,
): MarkdownDocumentState {
    val textLength = initial.source.length
    val revealStart = (textLength - revealCharacters).coerceAtLeast(0)
    val ranges = buildList {
        var start = revealStart
        while (start < textLength) {
            val end = (start + segmentCharacters).coerceAtMost(textLength)
            add(RenderedRange(start, end))
            start = end
        }
    }
    val revision = initial.documentRevision + 1
    val contentVersion = initial.document.blocks.single().contentVersion
    return initial.copy(
        revision = revision,
        documentRevision = revision,
        motionPlan = MotionPlan(
            revision = revision,
            intents = listOf(
                MotionIntent.TextAppend(
                    blockId = IsolatedBlockId,
                    contentVersion = contentVersion,
                    segments = ranges.mapIndexed { index, range ->
                        RevealSegment(range, index, ranges.size)
                    },
                ),
            ),
        ),
    )
}

private fun isolatedBenchmarkSource(targetCharacters: Int): String {
    val sentence =
        "Long streaming text keeps every glyph, line break, and reveal alpha visually exact. "
    return buildString(targetCharacters + sentence.length) {
        while (length < targetCharacters) append(sentence)
    }.take(targetCharacters)
}

private fun List<Double>.isolatedPercentile(fraction: Double): Double {
    if (isEmpty()) return 0.0
    val sorted = sorted()
    val index = ceil((sorted.size - 1) * fraction).toInt().coerceIn(sorted.indices)
    return sorted[index]
}

private fun isolatedUsedHeapBytes(): Long = Runtime.getRuntime().run { totalMemory() - freeMemory() }

private fun isolatedMonotonicMillis(): Long = System.nanoTime() / 1_000_000L

private val IsolatedBlockId = BlockId("isolated-long-paragraph")
private const val IsolatedSessionId = "isolated-text-rendering-session"
private const val IsolatedSourceUpdateTrace = "CSM/SourceUpdate"
private const val TextRenderingStartButtonText = "Start text rendering benchmark"
private const val TextResultFileName = "benchmark-result.json"
private const val TextExtraScenario = "scenario"
private const val TextExtraMode = "mode"
private const val TextExtraBackend = "backend"
private const val TextExtraTargetCharacters = "targetCharacters"
private const val TextExtraChunkSize = "chunkSize"
private const val TextExtraIntervalMillis = "intervalMillis"
private const val TextExtraRevealCharacters = "revealCharacters"
private const val TextExtraObserverEnabled = "observerEnabled"
private const val TextExtraLifecycleCycles = "lifecycleCycles"
private const val IsolatedRevealSettleMillis = 750L
private const val IsolatedLayoutSettleMillis = 250L
private const val IsolatedLifecycleGcSettleMillis = 250L
