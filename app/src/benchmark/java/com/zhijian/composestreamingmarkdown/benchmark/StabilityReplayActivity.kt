package com.zhijian.composestreamingmarkdown.benchmark

import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.zhijian.composestreamingmarkdown.compose.DrawPhaseTextRevealBackend
import com.zhijian.composestreamingmarkdown.compose.FollowMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownGeometryState
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageLoadState
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageLoader
import com.zhijian.composestreamingmarkdown.compose.MarkdownImagePolicy
import com.zhijian.composestreamingmarkdown.compose.MarkdownImageRequest
import com.zhijian.composestreamingmarkdown.compose.MarkdownMathRenderer
import com.zhijian.composestreamingmarkdown.compose.MarkdownMathRendererDiagnostics
import com.zhijian.composestreamingmarkdown.compose.MarkdownMotionSpec
import com.zhijian.composestreamingmarkdown.compose.MarkdownPresentationEvent
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceLifecycleDiagnostics
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceLifecycleState
import com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRenderers
import com.zhijian.composestreamingmarkdown.compose.MarkdownTextSelectionConfig
import com.zhijian.composestreamingmarkdown.compose.MarkdownTextSelectionState
import com.zhijian.composestreamingmarkdown.compose.MathRenderArtifact
import com.zhijian.composestreamingmarkdown.compose.MathRenderRequest
import com.zhijian.composestreamingmarkdown.compose.MathRenderResult
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowController
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowEffect
import com.zhijian.composestreamingmarkdown.compose.StreamingGeometryEffect
import com.zhijian.composestreamingmarkdown.compose.StreamingMarkdownDocument
import com.zhijian.composestreamingmarkdown.compose.StreamingTextSelectionFollowEffect
import com.zhijian.composestreamingmarkdown.compose.markdownGeometryViewport
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownGeometryState
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownResourceLifecycleState
import com.zhijian.composestreamingmarkdown.compose.rememberMarkdownTextSelectionState
import com.zhijian.composestreamingmarkdown.compose.rememberRevealLedger
import com.zhijian.composestreamingmarkdown.compose.rememberScrollViewportAdapter
import com.zhijian.composestreamingmarkdown.core.BlockChange
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownPlainTextSerializer
import com.zhijian.composestreamingmarkdown.core.MarkdownUpdate
import com.zhijian.composestreamingmarkdown.core.StreamingMarkdownSession
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.safetyStats
import com.zhijian.composestreamingmarkdown.parser.JetBrainsMarkdownParserFactory
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Release-like, deterministic Android replay host. It is present only in the benchmark build and
 * never performs network access or records corpus text in diagnostics.
 */
class StabilityReplayActivity : ComponentActivity() {
    private lateinit var replayViewModel: StabilityReplayViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val refreshRateMonitor = configureBenchmarkRefreshRate(
            BenchmarkRefreshMode.fromWireName(intent.getStringExtra(BenchmarkRefreshModeExtra)),
        )
        val config = StabilityReplayConfig.from(intent.extras)
        val source = loadCorpusSource(config)
        replayViewModel = ViewModelProvider(
            this,
            StabilityReplayViewModel.factory(application, config, source, refreshRateMonitor),
        )[StabilityReplayViewModel::class.java]
        setContent {
            ComposeStreamingMarkdownTheme {
                StabilityReplayScreen(replayViewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (::replayViewModel.isInitialized) replayViewModel.onLifecycleEvent("foreground")
    }

    override fun onStop() {
        if (::replayViewModel.isInitialized) replayViewModel.onLifecycleEvent("background")
        super.onStop()
    }

    private fun loadCorpusSource(config: StabilityReplayConfig): String {
        val base = assets.open("${config.caseId}.md").bufferedReader().use { it.readText() }
        if (config.targetUtf16Units <= 0 || config.targetUtf16Units == base.length) return base
        require(config.targetUtf16Units <= MaximumReplaySourceUtf16Units)
        return buildString(config.targetUtf16Units) {
            while (length < config.targetUtf16Units) {
                if (isNotEmpty()) append("\n\n")
                append(base)
            }
            setLength(config.targetUtf16Units)
        }
    }
}

@Composable
private fun StabilityReplayScreen(viewModel: StabilityReplayViewModel) {
    val documentState by viewModel.session.state.collectAsState()
    val status by viewModel.status.collectAsState()
    val scrollState = rememberScrollState()
    val viewport = rememberScrollViewportAdapter(scrollState)
    val followController = remember { StreamingFollowController() }
    val revealLedger = rememberRevealLedger()
    val geometryState = rememberMarkdownGeometryState()
    val lifecycleState = rememberMarkdownResourceLifecycleState()
    val selectionState = rememberMarkdownTextSelectionState()
    val resourceRenderers = remember(viewModel) { viewModel.resourceRenderers }

    StreamingFollowEffect(
        controller = followController,
        viewport = viewport,
        motionSpec = FollowMotionSpec(enabled = true),
    )
    StreamingGeometryEffect(
        geometryState = geometryState,
        controller = followController,
        viewport = viewport,
    )
    StreamingTextSelectionFollowEffect(
        selectionState = selectionState,
        controller = followController,
    )

    LaunchedEffect(documentState.sessionId) {
        followController.reset(enabled = true, initiallyAtEnd = true)
    }
    LaunchedEffect(documentState.revision, documentState.phase) {
        if (documentState.phase == StreamingSessionPhase.Failed) {
            // A rejected update deliberately preserves the last safe documentRevision. Wait for
            // one frame, then record the terminal presentation even though the document key did
            // not change and StreamingMarkdownDocument therefore emits no new presentation event.
            withFrameNanos { }
            viewModel.onDocumentPresented(documentState)
        }
    }
    LaunchedEffect(viewModel) {
        withFrameNanos { }
        withFrameNanos { }
        viewModel.start()
    }
    LaunchedEffect(viewModel, status) {
        if (status != StabilityReplayStatus.Running) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (isActive && viewModel.status.value == StabilityReplayStatus.Running) {
            val current = withFrameNanos { it }
            viewModel.recordFrameInterval(current - previous)
            previous = current
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.uiCommands.collect { command ->
            when (command) {
                StabilityReplayUiCommand.PauseForReading ->
                    followController.onTextSelectionStart()

                StabilityReplayUiCommand.ReturnToLatest -> followController.returnToLatest()
            }
        }
    }
    DisposableEffect(viewModel, lifecycleState) {
        viewModel.bindResourceDiagnostics(lifecycleState, geometryState, selectionState)
        onDispose { viewModel.unbindResourceDiagnostics(lifecycleState) }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Text(
                text = "STABILITY ${status.name}",
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag(StabilityStatusTag),
                style = MaterialTheme.typography.labelLarge,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .markdownGeometryViewport(geometryState)
                    .padding(16.dp),
            ) {
                StabilityMarkdownDocument(
                    state = documentState,
                    revealLedger = revealLedger,
                    geometryState = geometryState,
                    lifecycleState = lifecycleState,
                    selectionState = selectionState,
                    resourceRenderers = resourceRenderers,
                    onPresentation = { event ->
                        when (event) {
                            is MarkdownPresentationEvent.DocumentPresented -> {
                                val changed = documentState.diff?.changes.orEmpty().any {
                                    it !is BlockChange.Unchanged
                                }
                                if (changed) followController.onContentChanged(event.documentRevision)
                                if (documentState.phase == StreamingSessionPhase.Completed) {
                                    followController.onGenerationComplete()
                                }
                                viewModel.onDocumentPresented(documentState)
                            }

                            is MarkdownPresentationEvent.LayoutSizeChanged -> Unit
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun StabilityMarkdownDocument(
    state: MarkdownDocumentState,
    revealLedger: com.zhijian.composestreamingmarkdown.compose.RevealLedger,
    geometryState: MarkdownGeometryState,
    lifecycleState: MarkdownResourceLifecycleState,
    selectionState: MarkdownTextSelectionState,
    resourceRenderers: MarkdownResourceRenderers,
    onPresentation: (MarkdownPresentationEvent) -> Unit,
) {
    StreamingMarkdownDocument(
        state = state,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(StabilityDocumentTag),
        motionSpec = MarkdownMotionSpec(),
        revealLedger = revealLedger,
        revealBackend = DrawPhaseTextRevealBackend,
        textStyle = TextStyle(
            fontSize = 17.sp,
            lineHeight = 27.sp,
            textDirection = TextDirection.ContentOrRtl,
        ),
        resourceRenderers = resourceRenderers,
        resourceLifecycleState = lifecycleState,
        geometryState = geometryState,
        textSelectionConfig = MarkdownTextSelectionConfig(enabled = true),
        textSelectionState = selectionState,
        onPresentationEvent = onPresentation,
    )
}

private class StabilityReplayViewModel(
    application: Application,
    private val config: StabilityReplayConfig,
    private val source: String,
    private val refreshRateMonitor: BenchmarkRefreshRateMonitor,
) : AndroidViewModel(application) {
    val session = StreamingMarkdownSession(
        parserFactory = JetBrainsMarkdownParserFactory(),
        parentScope = viewModelScope,
    )
    private val imageLoader = FakeStabilityImageLoader(config.resourceMode)
    private val mathRenderer = FakeStabilityMathRenderer(config.resourceMode)
    val resourceRenderers = MarkdownResourceRenderers(
        imageLoader = imageLoader,
        imagePolicy = MarkdownImagePolicy.HttpsAllowlist(setOf("images.example.com")),
        mathRenderer = mathRenderer,
    )
    private val _status = MutableStateFlow(StabilityReplayStatus.Preparing)
    val status = _status.asStateFlow()
    private val _uiCommands = MutableSharedFlow<StabilityReplayUiCommand>(extraBufferCapacity = 4)
    val uiCommands = _uiCommands.asSharedFlow()
    private val maximumFrameIntervalNanos = AtomicLong(0L)
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)
    private val terminalReady = java.util.concurrent.atomic.AtomicBoolean(false)
    private val resultWritten = java.util.concurrent.atomic.AtomicBoolean(false)
    private val completedPresentation = CompletableDeferred<Unit>()
    private var lifecycleState: MarkdownResourceLifecycleState? = null
    private var geometryState: MarkdownGeometryState? = null
    private var selectionState: MarkdownTextSelectionState? = null
    private val outputDirectory = requireNotNull(application.getExternalFilesDir(null))
    private val outputLock = Any()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        refreshRateMonitor.start()
        _status.value = StabilityReplayStatus.Running
        writeHeartbeat("start")
        viewModelScope.launch(Dispatchers.Default) { replay() }
    }

    fun recordFrameInterval(intervalNanos: Long) {
        maximumFrameIntervalNanos.updateAndGet { previous -> maxOf(previous, intervalNanos) }
    }

    fun onLifecycleEvent(event: String) {
        if (started.get() && !resultWritten.get()) writeHeartbeat(event)
    }

    fun bindResourceDiagnostics(
        lifecycle: MarkdownResourceLifecycleState,
        geometry: MarkdownGeometryState,
        selection: MarkdownTextSelectionState,
    ) {
        lifecycleState = lifecycle
        geometryState = geometry
        selectionState = selection
    }

    fun unbindResourceDiagnostics(lifecycle: MarkdownResourceLifecycleState) {
        if (lifecycleState === lifecycle) {
            lifecycleState = null
            geometryState = null
            selectionState = null
        }
    }

    fun onDocumentPresented(state: MarkdownDocumentState) {
        if (state.phase == StreamingSessionPhase.Completed) {
            completedPresentation.complete(Unit)
        }
        val isTerminal = state.phase == StreamingSessionPhase.Failed ||
            terminalReady.get() && state.phase.isReplayTerminal()
        if (!isTerminal) return
        if (!resultWritten.compareAndSet(false, true)) return
        _status.value = if (state.phase == StreamingSessionPhase.Failed) {
            StabilityReplayStatus.Failed
        } else {
            StabilityReplayStatus.Done
        }
        val safety = state.document.safetyStats()
        val resources = lifecycleState?.diagnostics() ?: MarkdownResourceLifecycleDiagnostics(0, 0, 0)
        val semanticHash = MarkdownPlainTextSerializer.serialize(state.document).sha256()
        val refreshRate = refreshRateMonitor.stopAndSnapshot()
        writeJson(
            StabilityResultFileName,
            buildJsonObject {
                put("caseId", JsonPrimitive(config.caseId))
                put("planId", JsonPrimitive(config.planId))
                put("phase", JsonPrimitive(state.phase.name))
                put("inputRevision", JsonPrimitive(session.inputState.value.revision))
                put("documentRevision", JsonPrimitive(state.documentRevision))
                put("sourceLength", JsonPrimitive(state.source.length))
                put("semanticSha256", JsonPrimitive(semanticHash))
                put("structuralFingerprint", JsonPrimitive(safety.structuralFingerprint))
                put("blockCount", JsonPrimitive(safety.blockCount))
                put("inlineNodeCount", JsonPrimitive(safety.inlineNodeCount))
                put("maximumDepth", JsonPrimitive(safety.maximumDepth))
                put("failureCategory", JsonPrimitive(state.failure?.diagnosticCategory().orEmpty()))
                put("maximumWaitingRequests", JsonPrimitive(session.metrics.value.maximumWaitingRequests))
                put("maximumFrameIntervalMs", JsonPrimitive(maximumFrameIntervalNanos.get() / 1_000_000.0))
                put("resourceActiveRequests", JsonPrimitive(resources.activeRequests))
                put("resourceCancelledRequests", JsonPrimitive(resources.cancelledRequests))
                put("resourceDiscardedResults", JsonPrimitive(resources.discardedResults))
                put("imageRequests", JsonPrimitive(imageLoader.requestCount.get()))
                put("imageCancellations", JsonPrimitive(imageLoader.cancellationCount.get()))
                put("mathRequests", JsonPrimitive(mathRenderer.requestCount.get()))
                put("mathCancellations", JsonPrimitive(mathRenderer.cancellationCount.get()))
                put("selectionActive", JsonPrimitive(selectionState?.isSelectionActive == true))
                put("requestedRefreshMode", JsonPrimitive(refreshRate.requestedMode))
                put(
                    "requestedRefreshRateHz",
                    JsonPrimitive(refreshRate.requestedRefreshRateHz ?: 0f),
                )
                put("requestedDisplayModeId", JsonPrimitive(refreshRate.requestedDisplayModeId))
                put(
                    "requestedDisplayModeRefreshRateHz",
                    JsonPrimitive(refreshRate.requestedDisplayModeRefreshRateHz),
                )
                put(
                    "requestedDisplayModeMatched",
                    JsonPrimitive(refreshRate.requestedDisplayModeMatched),
                )
                put(
                    "measuredRefreshRateMatchedRequestedMode",
                    JsonPrimitive(refreshRate.measuredRefreshRateMatchedRequestedMode),
                )
                put(
                    "supportedMaximumRefreshRateHz",
                    JsonPrimitive(refreshRate.supportedMaximumRefreshRateHz),
                )
                put(
                    "activeRefreshRateMinimumHz",
                    JsonPrimitive(refreshRate.activeRefreshRateMinimumHz),
                )
                put(
                    "activeRefreshRateMaximumHz",
                    JsonPrimitive(refreshRate.activeRefreshRateMaximumHz),
                )
                put(
                    "activeRefreshRateLastHz",
                    JsonPrimitive(refreshRate.activeRefreshRateLastHz),
                )
                put(
                    "activeRefreshRateSwitchCount",
                    JsonPrimitive(refreshRate.activeRefreshRateSwitchCount),
                )
                put(
                    "highRefreshFrameFraction",
                    JsonPrimitive(refreshRate.highRefreshFrameFraction),
                )
                put(
                    "frameIntervalP50Millis",
                    JsonPrimitive(refreshRate.frameIntervalP50Millis),
                )
                put(
                    "frameIntervalP95Millis",
                    JsonPrimitive(refreshRate.frameIntervalP95Millis),
                )
                put(
                    "frameIntervalP99Millis",
                    JsonPrimitive(refreshRate.frameIntervalP99Millis),
                )
                put(
                    "recordedRefreshFrameCount",
                    JsonPrimitive(refreshRate.recordedFrameCount),
                )
                put("virtualDisplayCount", JsonPrimitive(refreshRate.virtualDisplayCount))
                put(
                    "maximumVirtualDisplayCount",
                    JsonPrimitive(refreshRate.maximumVirtualDisplayCount),
                )
                put("qualificationSchemaVersion", JsonPrimitive(2))
            },
        )
    }

    private suspend fun replay() {
        if (source.length > FastRejectThresholdUtf16Units) {
            session.submit(MarkdownUpdate.ReplaceSnapshot(source))
            return
        }
        var offset = 0
        var resetPerformed = false
        var replacementPerformed = false
        while (offset < source.length && session.state.value.phase != StreamingSessionPhase.Failed) {
            val end = (offset + config.chunkSize).coerceAtMost(source.length)
            val prefix = source.substring(0, end)
            val submittedRevision = when (config.transport) {
                StabilityReplayTransport.Append ->
                    session.submit(MarkdownUpdate.Append(source.substring(offset, end)))

                StabilityReplayTransport.PrefixSnapshot ->
                    session.submit(MarkdownUpdate.ReplaceSnapshot(prefix))

                StabilityReplayTransport.NonPrefixReplace -> {
                    if (!replacementPerformed && offset >= source.length / 2 && prefix.length > 2) {
                        val changed = prefix.replaceRange(0, 1, if (prefix[0] == 'x') "y" else "x")
                        session.submit(MarkdownUpdate.ReplaceSnapshot(changed))
                        replacementPerformed = true
                    }
                    session.submit(MarkdownUpdate.ReplaceSnapshot(prefix))
                }
            }
            offset = end
            if (end == SafetySourceLimitUtf16Units && source.length > end) {
                // Establish a real renderable safety checkpoint before submitting the one-unit
                // overflow. The subsequent rejection must preserve this exact document.
                session.awaitRendered(submittedRevision)
            }
            if (offset % HeartbeatRevisionInterval < config.chunkSize) writeHeartbeat("streaming")

            if (!resetPerformed && offset >= source.length / 2) {
                when (config.lifecycleStep) {
                    StabilityReplayLifecycleStep.None -> Unit
                    StabilityReplayLifecycleStep.PauseForReading ->
                        _uiCommands.tryEmit(StabilityReplayUiCommand.PauseForReading)

                    StabilityReplayLifecycleStep.ResetMidStream,
                    StabilityReplayLifecycleStep.SessionSwitchMidStream,
                    -> {
                        session.submit(MarkdownUpdate.Reset)
                        offset = 0
                    }

                    StabilityReplayLifecycleStep.CancelMidStream -> {
                        terminalReady.set(true)
                        session.submit(MarkdownUpdate.Cancel)
                        return
                    }
                }
                resetPerformed = true
            }
            if (config.cadenceMillis > 0) delay(config.cadenceMillis.toLong())
        }
        if (session.state.value.phase == StreamingSessionPhase.Failed) return
        when (config.finalization) {
            StabilityReplayFinalization.Complete -> {
                terminalReady.set(true)
                session.submit(MarkdownUpdate.Complete)
            }

            StabilityReplayFinalization.Cancel -> {
                terminalReady.set(true)
                session.submit(MarkdownUpdate.Cancel)
            }

            StabilityReplayFinalization.Reset -> {
                terminalReady.set(true)
                session.submit(MarkdownUpdate.Reset)
            }

            StabilityReplayFinalization.CompleteThenReset -> {
                val terminalRevision = session.submit(MarkdownUpdate.Complete)
                session.awaitRendered(terminalRevision)
                withTimeout(TerminalPresentationTimeoutMillis) {
                    completedPresentation.await()
                }
                terminalReady.set(true)
                session.submit(MarkdownUpdate.Reset)
            }
        }
    }

    private fun writeHeartbeat(event: String) {
        val input = session.inputState.value
        val state = session.state.value
        writeJson(
            StabilityHeartbeatFileName,
            buildJsonObject {
                put("event", JsonPrimitive(event))
                put("caseId", JsonPrimitive(config.caseId))
                put("planId", JsonPrimitive(config.planId))
                put("elapsedRealtimeMs", JsonPrimitive(SystemClock.elapsedRealtime()))
                put("inputRevision", JsonPrimitive(input.revision))
                put("documentRevision", JsonPrimitive(state.documentRevision))
                put("phase", JsonPrimitive(state.phase.name))
            },
        )
    }

    private fun writeJson(name: String, value: JsonObject) {
        runCatching {
            synchronized(outputLock) {
                File(outputDirectory, name).writeText(
                    Json.encodeToString(JsonObject.serializer(), value),
                )
            }
        }
    }

    override fun onCleared() {
        lifecycleState?.cancelScope()
        imageLoader.close()
        mathRenderer.close()
        session.close()
        super.onCleared()
    }

    companion object {
        fun factory(
            application: Application,
            config: StabilityReplayConfig,
            source: String,
            refreshRateMonitor: BenchmarkRefreshRateMonitor,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                StabilityReplayViewModel(
                    application,
                    config,
                    source,
                    refreshRateMonitor,
                ) as T
        }
    }
}

private class FakeStabilityImageLoader(
    private val mode: StabilityResourceMode,
) : MarkdownImageLoader {
    private val scope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = ConcurrentHashMap<com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId, Job>()
    val requestCount = AtomicInteger(0)
    val cancellationCount = AtomicInteger(0)

    @Composable
    override fun Render(
        request: MarkdownImageRequest,
        modifier: Modifier,
        contentDescription: String?,
        onStateChanged: (MarkdownImageLoadState) -> Unit,
    ) {
        val currentCallback = rememberUpdatedState(onStateChanged)
        DisposableEffect(request.requestId) {
            requestCount.incrementAndGet()
            currentCallback.value(MarkdownImageLoadState.Loading)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                when (mode) {
                    StabilityResourceMode.Success -> {
                        delay(ResourceDelayMillis)
                        currentCallback.value(
                            MarkdownImageLoadState.Success(
                                aspectRatio = 16f / 9f,
                                decodedWidthPx = request.targetWidthPx,
                                decodedHeightPx = request.targetHeightPx,
                            ),
                        )
                    }

                    StabilityResourceMode.Failure -> {
                        delay(ResourceDelayMillis)
                        currentCallback.value(MarkdownImageLoadState.Error("simulated"))
                    }

                    StabilityResourceMode.Timeout -> delay(LongResourceDelayMillis)
                    StabilityResourceMode.Stale -> withContext(NonCancellable) {
                        delay(ResourceDelayMillis * 3)
                        currentCallback.value(
                            MarkdownImageLoadState.Success(
                                aspectRatio = 4f / 3f,
                                decodedWidthPx = request.targetWidthPx,
                                decodedHeightPx = request.targetHeightPx,
                            ),
                        )
                    }
                }
            }
            jobs.put(request.requestId, job)?.cancel()
            job.invokeOnCompletion { jobs.remove(request.requestId, job) }
            job.start()
            onDispose { Unit }
        }
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            BasicText(
                text = contentDescription.orEmpty(),
                style = MaterialTheme.typography.labelSmall.copy(color = Color.Gray),
            )
        }
    }

    override fun cancel(requestId: com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId) {
        cancellationCount.incrementAndGet()
        if (mode != StabilityResourceMode.Stale) jobs.remove(requestId)?.cancel()
    }

    fun close() {
        scope.cancel()
        jobs.clear()
    }
}

private class FakeStabilityMathRenderer(
    private val mode: StabilityResourceMode,
) : MarkdownMathRenderer {
    private val cancelled = ConcurrentHashMap.newKeySet<com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId>()
    val requestCount = AtomicInteger(0)
    val cancellationCount = AtomicInteger(0)

    override suspend fun render(request: MathRenderRequest): MathRenderResult {
        requestCount.incrementAndGet()
        return try {
            when (mode) {
                StabilityResourceMode.Success -> {
                    delay(ResourceDelayMillis)
                    successArtifact(request)
                }

                StabilityResourceMode.Failure -> {
                    delay(ResourceDelayMillis)
                    MathRenderResult.Failure("simulated")
                }

                StabilityResourceMode.Timeout -> {
                    delay(LongResourceDelayMillis)
                    MathRenderResult.Failure("timeout")
                }

                StabilityResourceMode.Stale -> withContext(NonCancellable) {
                    delay(ResourceDelayMillis * 3)
                    successArtifact(request)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    override fun cancel(requestId: com.zhijian.composestreamingmarkdown.compose.MarkdownResourceRequestId) {
        cancelled += requestId
        cancellationCount.incrementAndGet()
    }

    override fun diagnostics(): MarkdownMathRendererDiagnostics = MarkdownMathRendererDiagnostics(
        activeRequests = (requestCount.get() - cancellationCount.get()).coerceAtLeast(0),
        cancellationCount = cancellationCount.get().toLong(),
        discardedResultCount = cancelled.size.toLong(),
    )

    fun close() {
        cancelled.clear()
    }

    private fun successArtifact(request: MathRenderRequest): MathRenderResult =
        MathRenderResult.Success(
            MathRenderArtifact(
                image = ImageBitmap(width = 96, height = 40),
                widthPx = 96,
                heightPx = 40,
                baselinePx = 30f,
                accessibilityText = request.latex.ifBlank { "math" },
            ),
        )
}

private data class StabilityReplayConfig(
    val caseId: String,
    val transport: StabilityReplayTransport,
    val chunkSize: Int,
    val cadenceMillis: Int,
    val finalization: StabilityReplayFinalization,
    val lifecycleStep: StabilityReplayLifecycleStep,
    val resourceMode: StabilityResourceMode,
    val targetUtf16Units: Int,
) {
    val planId: String = listOf(
        transport.wireName,
        chunkSize,
        cadenceMillis,
        finalization.wireName,
        lifecycleStep.wireName,
        resourceMode.wireName,
        targetUtf16Units,
    ).joinToString(":").sha256().take(16)

    init {
        require(caseId.matches(CorpusCaseIdPattern)) { "Invalid corpus case ID" }
        require(chunkSize in 1..4_096) { "Invalid replay chunk size" }
        require(cadenceMillis in setOf(0, 8, 20, 64, 200)) { "Invalid replay cadence" }
        require(targetUtf16Units in 0..MaximumReplaySourceUtf16Units) {
            "Invalid replay source size"
        }
    }

    companion object {
        fun from(bundle: Bundle?): StabilityReplayConfig = StabilityReplayConfig(
            caseId = bundle?.getString(ExtraCaseId) ?: "bootstrap-01-core-commonmark",
            transport = StabilityReplayTransport.from(bundle?.getString(ExtraTransport)),
            chunkSize = bundle?.getInt(ExtraChunkSize, 16) ?: 16,
            cadenceMillis = bundle?.getInt(ExtraCadenceMillis, 20) ?: 20,
            finalization = StabilityReplayFinalization.from(bundle?.getString(ExtraFinalization)),
            lifecycleStep = StabilityReplayLifecycleStep.from(bundle?.getString(ExtraLifecycle)),
            resourceMode = StabilityResourceMode.from(bundle?.getString(ExtraResourceMode)),
            targetUtf16Units = bundle?.getInt(ExtraTargetUtf16Units, 0) ?: 0,
        )
    }
}

private enum class StabilityReplayTransport(val wireName: String) {
    Append("append"),
    PrefixSnapshot("prefix-snapshot"),
    NonPrefixReplace("non-prefix-replace");

    companion object {
        fun from(value: String?): StabilityReplayTransport =
            entries.firstOrNull { it.wireName == value } ?: Append
    }
}

private enum class StabilityReplayFinalization(val wireName: String) {
    Complete("complete"),
    Cancel("cancel"),
    Reset("reset"),
    CompleteThenReset("complete-then-reset");

    companion object {
        fun from(value: String?): StabilityReplayFinalization =
            entries.firstOrNull { it.wireName == value } ?: Complete
    }
}

private enum class StabilityReplayLifecycleStep(val wireName: String) {
    None("none"),
    ResetMidStream("reset-mid-stream"),
    CancelMidStream("cancel-mid-stream"),
    SessionSwitchMidStream("session-switch-mid-stream"),
    PauseForReading("pause-for-reading");

    companion object {
        fun from(value: String?): StabilityReplayLifecycleStep =
            entries.firstOrNull { it.wireName == value } ?: None
    }
}

private enum class StabilityResourceMode(val wireName: String) {
    Success("success"),
    Failure("failure"),
    Timeout("timeout"),
    Stale("stale");

    companion object {
        fun from(value: String?): StabilityResourceMode =
            entries.firstOrNull { it.wireName == value } ?: Success
    }
}

private enum class StabilityReplayStatus {
    Preparing,
    Running,
    Done,
    Failed,
}

private enum class StabilityReplayUiCommand {
    PauseForReading,
    ReturnToLatest,
}

private fun StreamingSessionPhase.isReplayTerminal(): Boolean = when (this) {
    StreamingSessionPhase.Completed,
    StreamingSessionPhase.Cancelled,
    StreamingSessionPhase.Failed,
    -> true

    StreamingSessionPhase.Idle -> true
    StreamingSessionPhase.Streaming,
    StreamingSessionPhase.Completing,
    -> false
}

private fun com.zhijian.composestreamingmarkdown.core.StreamingMarkdownFailure.diagnosticCategory(): String =
    when (this) {
        is com.zhijian.composestreamingmarkdown.core.StreamingMarkdownFailure.LimitExceeded ->
            "LimitExceeded:${kind.name}"

        is com.zhijian.composestreamingmarkdown.core.StreamingMarkdownFailure.ParserFailed ->
            "ParserFailed:${category.name}"
    }

private fun String.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(toByteArray(StandardCharsets.UTF_8))
    .joinToString("") { byte -> "%02x".format(byte) }

private const val ExtraCaseId = "case_id"
private const val ExtraTransport = "transport"
private const val ExtraChunkSize = "chunk_size"
private const val ExtraCadenceMillis = "cadence_ms"
private const val ExtraFinalization = "finalization"
private const val ExtraLifecycle = "lifecycle"
private const val ExtraResourceMode = "resource_mode"
private const val ExtraTargetUtf16Units = "target_utf16_units"
private const val StabilityHeartbeatFileName = "stability-heartbeat.json"
private const val StabilityResultFileName = "stability-result.json"
private const val StabilityStatusTag = "stability_status"
private const val StabilityDocumentTag = "stability_document"
private const val HeartbeatRevisionInterval = 512
private const val FastRejectThresholdUtf16Units = 131_072
private const val SafetySourceLimitUtf16Units = 65_536
private const val MaximumReplaySourceUtf16Units = 1_000_000
private const val ResourceDelayMillis = 80L
private const val LongResourceDelayMillis = 30_000L
private const val TerminalPresentationTimeoutMillis = 10_000L
private val CorpusCaseIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")
