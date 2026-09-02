package com.zhijian.composestreamingmarkdown.core

import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class StreamingSessionPhase {
    Idle,
    Streaming,
    Completing,
    Completed,
    Cancelled,
    Failed,
}

/** Lightweight transport state. It never contains or republishes the accumulated source text. */
data class StreamingInputState(
    val sessionId: String,
    val revision: Long,
    val sourceLength: Int,
    val phase: StreamingSessionPhase,
) {
    companion object {
        fun initial(sessionId: String) = StreamingInputState(
            sessionId = sessionId,
            revision = 0,
            sourceLength = 0,
            phase = StreamingSessionPhase.Idle,
        )
    }
}

data class MarkdownDocumentState(
    val sessionId: String,
    /** Latest revision published as a renderable document or terminal state. */
    val revision: Long,
    /** Revision represented by [document]. */
    val documentRevision: Long,
    /** Immutable source snapshot represented by [document]. */
    val source: String,
    val document: MarkdownDocument,
    val diff: DocumentDiff?,
    val motionPlan: MotionPlan,
    val phase: StreamingSessionPhase,
    val failure: StreamingMarkdownFailure? = null,
) {
    companion object {
        fun initial(sessionId: String): MarkdownDocumentState = MarkdownDocumentState(
            sessionId = sessionId,
            revision = 0,
            documentRevision = 0,
            source = "",
            document = MarkdownDocument.Empty,
            diff = null,
            motionPlan = MotionPlan.empty(0),
            phase = StreamingSessionPhase.Idle,
        )
    }
}

data class StreamingSessionMetrics(
    val submittedParseRequests: Long = 0,
    val sourceSnapshots: Long = 0,
    val startedParses: Long = 0,
    val completedParses: Long = 0,
    val cancelledParses: Long = 0,
    val discardedParseResults: Long = 0,
    val coalescedBeforeStart: Long = 0,
    val failedParses: Long = 0,
    val rejectedUpdates: Long = 0,
) {
    /** The scheduler invariant is one running parse plus at most one latest waiting request. */
    val maximumWaitingRequests: Int = 1
}

/** Controls presentation cadence without changing lossless transport accumulation. */
sealed interface StreamingPresentationCadencePolicy {
    fun intervalMillis(sourceLength: Int): Long

    data class Fixed(
        val intervalMillis: Long,
    ) : StreamingPresentationCadencePolicy {
        init {
            require(intervalMillis >= 0L) { "intervalMillis must be non-negative" }
        }

        override fun intervalMillis(sourceLength: Int): Long = intervalMillis
    }

    data class Adaptive(
        val normalIntervalMillis: Long = 16L,
        val pressureIntervalMillis: Long = 32L,
        val pressureSourceLength: Int = 10_000,
    ) : StreamingPresentationCadencePolicy {
        init {
            require(normalIntervalMillis >= 0L) {
                "normalIntervalMillis must be non-negative"
            }
            require(pressureIntervalMillis >= 0L) {
                "pressureIntervalMillis must be non-negative"
            }
            require(pressureSourceLength > 0) { "pressureSourceLength must be positive" }
        }

        override fun intervalMillis(sourceLength: Int): Long =
            if (sourceLength >= pressureSourceLength) {
                pressureIntervalMillis
            } else {
                normalIntervalMillis
            }
    }
}

data class StreamingMarkdownSessionConfig(
    val presentationCadence: StreamingPresentationCadencePolicy =
        StreamingPresentationCadencePolicy.Adaptive(),
    val safetyPolicy: StreamingMarkdownSafetyPolicy = StreamingMarkdownSafetyPolicy(),
)

/** Append-only source owner. A String snapshot is created only when parsing is dispatched. */
internal class CanonicalSourceBuffer {
    private var builder = StringBuilder()
    private var generationValue: Long = 0

    val length: Int
        get() = builder.length

    val generation: Long
        get() = generationValue

    fun append(text: String) {
        builder.append(text)
    }

    fun replace(text: String) {
        builder = StringBuilder(text)
        generationValue += 1
    }

    fun clear() {
        builder = StringBuilder()
        generationValue += 1
    }

    fun snapshot(): String = builder.toString()
}

/**
 * Owns lossless source accumulation and latest-only presentation.
 *
 * Transport updates mutate [CanonicalSourceBuffer] and [inputState] only. Source snapshots are
 * created at presentation dispatch, so coalesced revisions do not repeatedly copy the full source
 * or recompose render consumers.
 */
class StreamingMarkdownSession(
    private val parserFactory: MarkdownParserFactory,
    parentScope: CoroutineScope,
    private val config: StreamingMarkdownSessionConfig = StreamingMarkdownSessionConfig(),
    private val parserDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val differ: DocumentDiffer = DocumentDiffer(),
    private val motionPlanner: MotionPlanner = MotionPlanner(),
    private val sessionIdFactory: () -> String = { UUID.randomUUID().toString() },
    private val diagnostics: StreamingSessionDiagnostics? = null,
) : AutoCloseable {
    constructor(
        parser: MarkdownDocumentParser,
        parentScope: CoroutineScope,
        config: StreamingMarkdownSessionConfig = StreamingMarkdownSessionConfig(),
        parserDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
        differ: DocumentDiffer = DocumentDiffer(),
        motionPlanner: MotionPlanner = MotionPlanner(),
        sessionIdFactory: () -> String = { UUID.randomUUID().toString() },
        diagnostics: StreamingSessionDiagnostics? = null,
    ) : this(
        parserFactory = parser.asParserFactory(),
        parentScope = parentScope,
        config = config,
        parserDispatcher = parserDispatcher,
        differ = differ,
        motionPlanner = motionPlanner,
        sessionIdFactory = sessionIdFactory,
        diagnostics = diagnostics,
    )

    private val lifecycleJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + lifecycleJob)
    private val mutationMutex = Mutex()
    private val canonicalSource = CanonicalSourceBuffer()
    private val initialSessionId = sessionIdFactory()
    private val _metrics = MutableStateFlow(StreamingSessionMetrics())
    private val incomingSignals = Channel<ParseSignal>(
        capacity = Channel.CONFLATED,
        onUndeliveredElement = ::recordCoalesced,
    )
    private val scheduledRequests = Channel<ParseRequest>(
        capacity = Channel.CONFLATED,
        onUndeliveredElement = { recordCoalesced(it.signal) },
    )
    private val _inputState = MutableStateFlow(StreamingInputState.initial(initialSessionId))
    private val _state = MutableStateFlow(MarkdownDocumentState.initial(initialSessionId))
    private val acceptedSequence = AtomicLong(0)
    private val activeProcessJob = AtomicReference<Job?>(null)
    private var latestSignal: ParseSignal? = null
    private val parserSessionLock = Any()
    private var parserSessionId: String? = null
    private var parserSession: MarkdownParserSession? = null

    val inputState: StateFlow<StreamingInputState> = _inputState.asStateFlow()
    val state: StateFlow<MarkdownDocumentState> = _state.asStateFlow()
    val metrics: StateFlow<StreamingSessionMetrics> = _metrics.asStateFlow()

    init {
        scope.launch { scheduleRequests() }
        scope.launch {
            for (request in scheduledRequests) {
                val processJob = launch { process(request) }
                activeProcessJob.set(processJob)
                try {
                    processJob.join()
                } finally {
                    activeProcessJob.compareAndSet(processJob, null)
                }
            }
        }
    }

    /** Accepts an update and returns the input revision assigned inside the current session. */
    suspend fun submit(update: MarkdownUpdate): Long = mutationMutex.withLock {
        val diagnosticRevision = if (update == MarkdownUpdate.Reset) {
            0
        } else {
            _inputState.value.revision + 1
        }
        measuredStage(StreamingSessionWorkStage.SourceUpdate, diagnosticRevision) {
            when (update) {
                is MarkdownUpdate.Append -> append(update.text)
                is MarkdownUpdate.ReplaceSnapshot -> replaceSnapshot(update.text)
                MarkdownUpdate.Complete -> terminate(StreamingSessionPhase.Completing)
                MarkdownUpdate.Cancel -> terminate(StreamingSessionPhase.Cancelled)
                MarkdownUpdate.Reset -> reset()
            }
        }
    }

    suspend fun awaitRendered(revision: Long, sessionId: String = state.value.sessionId) {
        state.filter {
            it.sessionId != sessionId ||
                it.documentRevision >= revision ||
                it.phase == StreamingSessionPhase.Failed
        }.first()
    }

    suspend fun awaitTerminal(sessionId: String = state.value.sessionId): MarkdownDocumentState =
        state.filter {
            it.sessionId != sessionId ||
                it.phase == StreamingSessionPhase.Completed ||
                it.phase == StreamingSessionPhase.Cancelled ||
                it.phase == StreamingSessionPhase.Failed
        }.first()

    private fun append(text: String): Long {
        ensureCanMutateSource()
        if (text.isEmpty()) return _inputState.value.revision
        val actualLength = canonicalSource.length.toLong() + text.length.toLong()
        if (actualLength > config.safetyPolicy.maxSourceUtf16Units) {
            return rejectInputLimit(
                kind = MarkdownLimitKind.SourceUtf16Units,
                limit = config.safetyPolicy.maxSourceUtf16Units,
                actual = actualLength.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            )
        }
        canonicalSource.append(text)
        return enqueueSignal(
            requestedPhase = StreamingSessionPhase.Streaming,
            terminalPhase = null,
            suppressMotion = false,
        )
    }

    private fun replaceSnapshot(text: String): Long {
        ensureCanMutateSource()
        if (text.length > config.safetyPolicy.maxSourceUtf16Units) {
            return rejectInputLimit(
                kind = MarkdownLimitKind.SourceUtf16Units,
                limit = config.safetyPolicy.maxSourceUtf16Units,
                actual = text.length,
            )
        }
        canonicalSource.replace(text)
        return enqueueSignal(
            requestedPhase = StreamingSessionPhase.Streaming,
            terminalPhase = null,
            suppressMotion = false,
        )
    }

    private fun terminate(requestedPhase: StreamingSessionPhase): Long {
        val current = _inputState.value
        check(current.phase != StreamingSessionPhase.Failed) { "Failed sessions must be reset" }
        check(current.phase != StreamingSessionPhase.Completed) { "Completed sessions must be reset" }
        if (current.phase == StreamingSessionPhase.Cancelled) return current.revision
        if (current.phase == StreamingSessionPhase.Completing &&
            requestedPhase == StreamingSessionPhase.Completing
        ) {
            return current.revision
        }
        return enqueueSignal(
            requestedPhase = requestedPhase,
            terminalPhase = if (requestedPhase == StreamingSessionPhase.Completing) {
                StreamingSessionPhase.Completed
            } else {
                StreamingSessionPhase.Cancelled
            },
            suppressMotion = requestedPhase == StreamingSessionPhase.Cancelled,
        )
    }

    private fun rejectInputLimit(
        kind: MarkdownLimitKind,
        limit: Int,
        actual: Int,
    ): Long {
        val input = _inputState.value
        val revision = input.revision + 1
        val failure = StreamingMarkdownFailure.LimitExceeded(kind, limit, actual)
        _inputState.value = input.copy(
            revision = revision,
            sourceLength = canonicalSource.length,
            phase = StreamingSessionPhase.Failed,
        )
        _state.update { current ->
            current.copy(
                revision = revision,
                phase = StreamingSessionPhase.Failed,
                failure = failure,
                motionPlan = MotionPlan.empty(revision),
            )
        }
        _metrics.update { metrics ->
            metrics.copy(rejectedUpdates = metrics.rejectedUpdates + 1)
        }
        diagnostics?.onStabilitySignal(
            MarkdownStabilitySignal(
                event = MarkdownStabilityEventKind.InputRejected,
                revision = revision,
                phase = StreamingSessionPhase.Failed,
                limitKind = kind,
                sourceLengthBucket = sizeBucket(canonicalSource.length),
            ),
        )
        return revision
    }

    private fun reset(): Long {
        // Reset deliberately invalidates the parser state, so it may cancel work that append and
        // snapshot updates leave running to preserve incremental parser continuity.
        activeProcessJob.get()?.cancel()
        canonicalSource.clear()
        val nextSessionId = sessionIdFactory()
        _inputState.value = StreamingInputState.initial(nextSessionId)
        _state.value = MarkdownDocumentState.initial(nextSessionId)
        val signal = ParseSignal(
            sessionId = nextSessionId,
            revision = 0,
            sequence = acceptedSequence.incrementAndGet(),
            sourceLength = 0,
            sourceGeneration = canonicalSource.generation,
            terminalPhase = null,
            suppressMotion = true,
            skipParsing = true,
        )
        latestSignal = signal
        check(incomingSignals.trySend(signal).isSuccess) {
            "StreamingMarkdownSession is closed"
        }
        return 0
    }

    private fun enqueueSignal(
        requestedPhase: StreamingSessionPhase,
        terminalPhase: StreamingSessionPhase?,
        suppressMotion: Boolean,
    ): Long {
        val current = _inputState.value
        val revision = current.revision + 1
        val signal = ParseSignal(
            sessionId = current.sessionId,
            revision = revision,
            sequence = acceptedSequence.incrementAndGet(),
            sourceLength = canonicalSource.length,
            sourceGeneration = canonicalSource.generation,
            terminalPhase = terminalPhase,
            suppressMotion = suppressMotion,
        )
        _inputState.value = current.copy(
            revision = revision,
            sourceLength = canonicalSource.length,
            phase = requestedPhase,
        )
        latestSignal = signal
        _metrics.update {
            it.copy(submittedParseRequests = it.submittedParseRequests + 1)
        }
        check(incomingSignals.trySend(signal).isSuccess) {
            "StreamingMarkdownSession is closed"
        }
        return revision
    }

    private suspend fun materializeLatest(afterSequence: Long): ParseRequest? =
        mutationMutex.withLock {
            val signal = latestSignal ?: return@withLock null
            if (signal.sequence <= afterSequence) return@withLock null
            if (signal.skipParsing) {
                return@withLock ParseRequest(
                    signal = signal,
                    source = "",
                    safetyPolicy = config.safetyPolicy,
                )
            }
            val snapshot = canonicalSource.snapshot()
            check(snapshot.length == signal.sourceLength) {
                "Latest signal must describe the canonical source snapshot"
            }
            _metrics.update { it.copy(sourceSnapshots = it.sourceSnapshots + 1) }
            ParseRequest(
                signal = signal,
                source = snapshot,
                safetyPolicy = config.safetyPolicy,
            )
        }

    private suspend fun process(request: ParseRequest) {
        if (request.signal.skipParsing) {
            withContext(parserDispatcher) { discardParserSession() }
            return
        }
        val previousDocument = mutationMutex.withLock {
            val current = _state.value
            if (
                current.sessionId != request.signal.sessionId ||
                current.documentRevision >= request.signal.revision
            ) {
                null
            } else {
                current.document
            }
        }
        if (previousDocument == null) {
            recordDiscarded()
            return
        }

        _metrics.update { it.copy(startedParses = it.startedParses + 1) }
        try {
            val result = withContext(parserDispatcher) {
                val parsed = measuredSuspendStage(
                    stage = StreamingSessionWorkStage.Parse,
                    revision = request.signal.revision,
                ) {
                    parserSessionFor(request.signal.sessionId).parse(request.parserRequest)
                }
                require(parsed.sourceLength == request.source.length) {
                    "Parser document sourceLength must match the canonical source"
                }
                val diff = measuredStage(
                    stage = StreamingSessionWorkStage.Diff,
                    revision = request.signal.revision,
                ) {
                    differ.diff(previousDocument, parsed)
                }
                val motion = if (request.signal.suppressMotion) {
                    MotionPlan.empty(request.signal.revision)
                } else {
                    motionPlanner.plan(
                        revision = request.signal.revision,
                        diff = diff,
                        context = MotionPlanningContext(
                            sourceMutation = request.mutation,
                            isComplete = request.signal.terminalPhase ==
                                StreamingSessionPhase.Completed,
                        ),
                    )
                }
                val safetyFallback = parsed.blocks.singleOrNull() as? UnsupportedBlock
                if (safetyFallback?.syntaxName?.startsWith("safety_") == true) {
                    val safetyStats = parsed.safetyStats()
                    diagnostics?.onStabilitySignal(
                        MarkdownStabilitySignal(
                            event = MarkdownStabilityEventKind.ReadableFallback,
                            revision = request.signal.revision,
                            phase = request.signal.terminalPhase
                                ?: StreamingSessionPhase.Streaming,
                            limitKind = safetyFallback.safetyLimitKindOrNull(),
                            sourceLengthBucket = sizeBucket(request.source.length),
                            blockCountBucket = sizeBucket(safetyStats.blockCount),
                            inlineNodeCountBucket = sizeBucket(safetyStats.inlineNodeCount),
                            maximumDepthBucket = sizeBucket(safetyStats.maximumDepth),
                            structuralFingerprint = safetyStats.structuralFingerprint,
                        ),
                    )
                }
                ParseResult(diff = diff, motionPlan = motion)
            }

            mutationMutex.withLock {
                val current = _state.value
                val input = _inputState.value
                val resultIsObsolete = input.revision != request.signal.revision
                if (
                    current.sessionId != request.signal.sessionId ||
                    current.documentRevision >= request.signal.revision ||
                    resultIsObsolete
                ) {
                    recordDiscarded()
                    return@withLock
                }

                val publishedPhase = request.signal.terminalPhase
                    ?: if (current.phase == StreamingSessionPhase.Idle) {
                        StreamingSessionPhase.Streaming
                    } else {
                        current.phase
                    }
                _state.value = current.copy(
                    revision = request.signal.revision,
                    documentRevision = request.signal.revision,
                    source = request.source,
                    document = result.diff.document,
                    diff = result.diff,
                    motionPlan = result.motionPlan,
                    phase = publishedPhase,
                    failure = null,
                )
                if (
                    request.signal.terminalPhase != null &&
                    input.sessionId == request.signal.sessionId &&
                    input.revision == request.signal.revision
                ) {
                    _inputState.value = input.copy(phase = request.signal.terminalPhase)
                }
                _metrics.update { it.copy(completedParses = it.completedParses + 1) }
            }
        } catch (cancelled: CancellationException) {
            _metrics.update { it.copy(cancelledParses = it.cancelledParses + 1) }
            throw cancelled
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is LinkageError) {
                throw failure
            }
            mutationMutex.withLock {
                val current = _state.value
                val input = _inputState.value
                if (
                    current.sessionId == request.signal.sessionId &&
                    input.sessionId == request.signal.sessionId &&
                    input.revision == request.signal.revision &&
                    current.documentRevision < request.signal.revision
                ) {
                    _inputState.value = input.copy(phase = StreamingSessionPhase.Failed)
                    val category = classifyParserFailure(failure)
                    _state.value = current.copy(
                        revision = request.signal.revision,
                        source = request.source,
                        phase = StreamingSessionPhase.Failed,
                        failure = StreamingMarkdownFailure.ParserFailed(category, failure),
                        motionPlan = MotionPlan.empty(request.signal.revision),
                    )
                    _metrics.update { it.copy(failedParses = it.failedParses + 1) }
                    diagnostics?.onStabilitySignal(
                        MarkdownStabilitySignal(
                            event = MarkdownStabilityEventKind.ParserFailed,
                            revision = request.signal.revision,
                            phase = StreamingSessionPhase.Failed,
                            parserFailureCategory = category,
                            sourceLengthBucket = sizeBucket(request.source.length),
                        ),
                    )
                } else {
                    recordDiscarded()
                }
            }
        }
    }

    /**
     * Separates transport cadence from presentation cadence while retaining one latest pending
     * revision. Complete, Cancel, and Reset cancel the cadence gate and flush immediately.
     */
    private suspend fun scheduleRequests() = coroutineScope {
        var gate: Deferred<Unit>? = null
        var pending: ParseSignal? = null
        var inputClosed = false
        var lastDispatchedSequence = 0L
        var lastDispatchedSessionId: String? = null
        var lastDispatchedSourceGeneration = -1L
        var lastDispatchedSourceLength = 0

        fun startGate(intervalMillis: Long): Deferred<Unit>? =
            if (intervalMillis == 0L) null else async { delay(intervalMillis) }

        suspend fun dispatchLatest() {
            val snapshotRequest = materializeLatest(lastDispatchedSequence) ?: return
            val mutation = when {
                lastDispatchedSessionId != snapshotRequest.signal.sessionId ->
                    MarkdownSourceMutation.Initial

                lastDispatchedSourceGeneration != snapshotRequest.signal.sourceGeneration ->
                    MarkdownSourceMutation.Replace

                snapshotRequest.source.length > lastDispatchedSourceLength ->
                    MarkdownSourceMutation.Append(
                        SourceRange(lastDispatchedSourceLength, snapshotRequest.source.length),
                    )

                snapshotRequest.source.length == lastDispatchedSourceLength ->
                    MarkdownSourceMutation.Reparse

                else -> MarkdownSourceMutation.Replace
            }
            val request = snapshotRequest.copy(mutation = mutation)
            lastDispatchedSequence = request.signal.sequence
            if (request.signal.skipParsing) {
                lastDispatchedSessionId = null
                lastDispatchedSourceGeneration = -1L
                lastDispatchedSourceLength = 0
            } else {
                lastDispatchedSessionId = request.signal.sessionId
                lastDispatchedSourceGeneration = request.signal.sourceGeneration
                lastDispatchedSourceLength = request.source.length
            }
            scheduledRequests.send(request)
            val interval = config.presentationCadence.intervalMillis(request.source.length)
            gate = if (request.signal.bypassesCadence) null else startGate(interval)
        }

        while (!inputClosed || pending != null) {
            val activeGate = gate
            if (activeGate == null) {
                val result = incomingSignals.receiveCatching()
                if (result.isClosed) {
                    inputClosed = true
                    break
                }
                dispatchLatest()
                continue
            }

            select<Unit> {
                incomingSignals.onReceiveCatching { result ->
                    if (result.isClosed) {
                        inputClosed = true
                    } else {
                        val signal = result.getOrThrow()
                        if (signal.bypassesCadence) {
                            pending?.let(::recordCoalesced)
                            pending = null
                            activeGate.cancel()
                            gate = null
                            dispatchLatest()
                        } else {
                            pending?.let(::recordCoalesced)
                            pending = signal
                        }
                    }
                }
                activeGate.onAwait {
                    gate = null
                    if (pending != null) {
                        pending = null
                        dispatchLatest()
                    }
                }
            }
        }

        gate?.cancel()
        scheduledRequests.close()
    }

    private fun recordCoalesced(signal: ParseSignal) {
        if (signal.skipParsing) return
        _metrics.update {
            it.copy(coalescedBeforeStart = it.coalescedBeforeStart + 1)
        }
    }

    private fun recordDiscarded() {
        _metrics.update {
            it.copy(discardedParseResults = it.discardedParseResults + 1)
        }
    }

    private fun ensureCanMutateSource() {
        check(
            _inputState.value.phase !in setOf(
                StreamingSessionPhase.Completing,
                StreamingSessionPhase.Completed,
                StreamingSessionPhase.Cancelled,
                StreamingSessionPhase.Failed,
            ),
        ) { "Terminal sessions must be reset before accepting more source" }
    }

    override fun close() {
        incomingSignals.close()
        lifecycleJob.cancel()
        discardParserSession()
    }

    private fun parserSessionFor(sessionId: String): MarkdownParserSession =
        synchronized(parserSessionLock) {
            if (parserSessionId != sessionId || parserSession == null) {
                parserSession?.close()
                parserSession = parserFactory.createSession()
                parserSessionId = sessionId
            }
            requireNotNull(parserSession)
        }

    private fun discardParserSession() {
        synchronized(parserSessionLock) {
            parserSession?.close()
            parserSession = null
            parserSessionId = null
        }
    }

    private inline fun <T> measuredStage(
        stage: StreamingSessionWorkStage,
        revision: Long,
        block: () -> T,
    ): T {
        val startedAt = System.nanoTime()
        diagnostics?.onStageStarted(stage, revision)
        return try {
            block()
        } finally {
            diagnostics?.onStageFinished(
                StreamingSessionDiagnosticSample(
                    stage = stage,
                    revision = revision,
                    durationNanos = System.nanoTime() - startedAt,
                ),
            )
        }
    }

    private suspend fun <T> measuredSuspendStage(
        stage: StreamingSessionWorkStage,
        revision: Long,
        block: suspend () -> T,
    ): T {
        val startedAt = System.nanoTime()
        diagnostics?.onStageStarted(stage, revision)
        return try {
            block()
        } finally {
            diagnostics?.onStageFinished(
                StreamingSessionDiagnosticSample(
                    stage = stage,
                    revision = revision,
                    durationNanos = System.nanoTime() - startedAt,
                ),
            )
        }
    }

    private data class ParseSignal(
        val sessionId: String,
        val revision: Long,
        val sequence: Long,
        val sourceLength: Int,
        val sourceGeneration: Long,
        val terminalPhase: StreamingSessionPhase?,
        val suppressMotion: Boolean,
        val skipParsing: Boolean = false,
    ) {
        val bypassesCadence: Boolean
            get() = terminalPhase != null || skipParsing
    }

    private data class ParseRequest(
        val signal: ParseSignal,
        val source: String,
        val mutation: MarkdownSourceMutation = MarkdownSourceMutation.Initial,
        val safetyPolicy: StreamingMarkdownSafetyPolicy,
    ) {
        val parserRequest: MarkdownParseRequest
            get() = MarkdownParseRequest(
                sessionId = signal.sessionId,
                revision = signal.revision,
                source = source,
                mutation = mutation,
                finalization = when (signal.terminalPhase) {
                    StreamingSessionPhase.Completed -> MarkdownParseFinalization.Complete
                    StreamingSessionPhase.Cancelled -> MarkdownParseFinalization.Cancel
                    else -> MarkdownParseFinalization.None
                },
                safetyPolicy = safetyPolicy,
            )
    }

    private data class ParseResult(
        val diff: DocumentDiff,
        val motionPlan: MotionPlan,
    )

}

private fun UnsupportedBlock.safetyLimitKindOrNull(): MarkdownLimitKind? {
    val suffix = syntaxName.removePrefix("safety_")
    return MarkdownLimitKind.entries.firstOrNull { it.name.equals(suffix, ignoreCase = true) }
}
