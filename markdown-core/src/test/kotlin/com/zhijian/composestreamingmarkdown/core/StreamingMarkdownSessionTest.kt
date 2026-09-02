package com.zhijian.composestreamingmarkdown.core

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingMarkdownSessionTest {
    @Test
    fun `source-only parser revisions still publish canonical source and revision`() = runTest {
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ ->
                MarkdownDocument.of(emptyList(), sourceLength = source.length)
            },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "session" },
        )

        val first = session.submit(MarkdownUpdate.Append("hidden"))
        advanceUntilIdle()
        assertEquals(first, session.state.value.documentRevision)

        val second = session.submit(MarkdownUpdate.Append(" tail"))
        advanceUntilIdle()
        session.awaitRendered(second)

        assertEquals(second, session.state.value.documentRevision)
        assertEquals("hidden tail", session.state.value.source)
        assertEquals("hidden tail".length, session.inputState.value.sourceLength)

        val complete = session.submit(MarkdownUpdate.Complete)
        advanceUntilIdle()
        assertEquals(complete, session.state.value.documentRevision)
        assertEquals("hidden tail", session.state.value.source)
        assertEquals(StreamingSessionPhase.Completed, session.state.value.phase)
        session.close()
    }

    @Test
    fun `parse cadence keeps latest revision without losing canonical source`() = runTest {
        val parsedSources = mutableListOf<String>()
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ ->
                parsedSources += source
                paragraphDocument(source)
            },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(20),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "session" },
        )

        session.submit(MarkdownUpdate.Append("a"))
        runCurrent()
        assertEquals("a", session.state.value.document.blocks.single().renderedText)

        session.submit(MarkdownUpdate.Append("b"))
        runCurrent()
        session.submit(MarkdownUpdate.Append("c"))
        session.submit(MarkdownUpdate.Append("d"))
        runCurrent()
        advanceTimeBy(19)
        runCurrent()
        assertEquals("a", session.state.value.document.blocks.single().renderedText)

        advanceTimeBy(1)
        runCurrent()
        assertEquals("abcd", session.state.value.document.blocks.single().renderedText)
        assertEquals("abcd", session.state.value.source)
        assertTrue(session.metrics.value.coalescedBeforeStart >= 1)

        session.submit(MarkdownUpdate.Complete)
        advanceUntilIdle()
        assertEquals(StreamingSessionPhase.Completed, session.state.value.phase)
        assertEquals("abcd", session.state.value.document.blocks.single().renderedText)
        assertTrue(parsedSources.size < 5)
        session.close()
    }

    @Test
    fun `conflated parsing never drops appended characters and complete flushes latest revision`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            parserDispatcher = dispatcher,
            sessionIdFactory = { "session" },
        )

        assertEquals(1, session.submit(MarkdownUpdate.Append("Hello")))
        assertEquals(2, session.submit(MarkdownUpdate.Append(" world")))
        assertEquals(3, session.submit(MarkdownUpdate.Complete))
        advanceUntilIdle()

        val state = session.state.value
        assertEquals("Hello world", state.source)
        assertEquals("Hello world", state.document.blocks.single().renderedText)
        assertEquals(3, state.documentRevision)
        assertEquals(StreamingSessionPhase.Completed, state.phase)
        assertNull(state.failure)
        session.close()
    }

    @Test
    fun `non-cancellable stale parse cannot overwrite a newer revision`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parsedSources = mutableListOf<String>()
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ ->
                if (source == "old") withContext(NonCancellable) { delay(100) }
                parsedSources += source
                paragraphDocument(source)
            },
            parentScope = this,
            parserDispatcher = dispatcher,
            sessionIdFactory = { "session" },
        )

        session.submit(MarkdownUpdate.ReplaceSnapshot("old"))
        runCurrent()
        session.submit(MarkdownUpdate.ReplaceSnapshot("new"))
        session.submit(MarkdownUpdate.Complete)
        advanceUntilIdle()

        assertEquals("new", session.state.value.document.blocks.single().renderedText)
        assertEquals(StreamingSessionPhase.Completed, session.state.value.phase)
        assertTrue("old" in parsedSources)
        assertTrue("new" in parsedSources)
        assertTrue(session.metrics.value.discardedParseResults > 0)
        assertEquals(0L, session.metrics.value.cancelledParses)
        session.close()
    }

    @Test
    fun `latest parser failure publishes a failed phase and metric`() = runTest {
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { _, _ -> error("parser failure") },
            parentScope = this,
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "session" },
        )

        session.submit(MarkdownUpdate.Append("broken"))
        advanceUntilIdle()

        assertEquals(StreamingSessionPhase.Failed, session.state.value.phase)
        assertEquals("broken", session.state.value.source)
        assertEquals(1L, session.metrics.value.failedParses)
        session.close()
    }

    @Test
    fun `cancel publishes final source without reveal motion`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            parserDispatcher = dispatcher,
            sessionIdFactory = { "session" },
        )

        session.submit(MarkdownUpdate.Append("partial"))
        session.submit(MarkdownUpdate.Cancel)
        advanceUntilIdle()

        val state = session.state.value
        assertEquals(StreamingSessionPhase.Cancelled, state.phase)
        assertEquals("partial", state.document.blocks.single().renderedText)
        assertTrue(state.motionPlan.intents.isEmpty())
        session.close()
    }

    @Test
    fun `reset creates an empty independent session and resets revision`() = runTest {
        val ids = ArrayDeque(listOf("first", "second"))
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { ids.removeFirst() },
        )

        session.submit(MarkdownUpdate.Append("old"))
        session.submit(MarkdownUpdate.Reset)
        advanceUntilIdle()

        val state = session.state.value
        assertEquals("second", state.sessionId)
        assertEquals(0, state.revision)
        assertEquals("", state.source)
        assertEquals(MarkdownDocument.Empty, state.document)
        assertEquals(StreamingSessionPhase.Idle, state.phase)
        session.close()
    }

    @Test
    fun `reset cancels running work and closes the invalidated parser session`() = runTest {
        var closedSessions = 0
        val factory = MarkdownParserFactory {
            object : MarkdownParserSession {
                override suspend fun parse(request: MarkdownParseRequest): MarkdownDocument {
                    delay(10_000)
                    return paragraphDocument(request.source)
                }

                override fun close() {
                    closedSessions += 1
                }
            }
        }
        val ids = ArrayDeque(listOf("first", "second"))
        val session = StreamingMarkdownSession(
            parserFactory = factory,
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { ids.removeFirst() },
        )

        session.submit(MarkdownUpdate.Append("old"))
        runCurrent()
        session.submit(MarkdownUpdate.Reset)
        advanceUntilIdle()

        assertEquals("second", session.state.value.sessionId)
        assertEquals(StreamingSessionPhase.Idle, session.state.value.phase)
        assertEquals(1L, session.metrics.value.cancelledParses)
        assertEquals(1, closedSessions)
        session.close()
    }

    @Test
    fun `diagnostics report source parse and diff with matching revisions`() = runTest {
        val starts = mutableListOf<Pair<StreamingSessionWorkStage, Long>>()
        val finishes = mutableListOf<StreamingSessionDiagnosticSample>()
        val diagnostics = object : StreamingSessionDiagnostics {
            override fun onStageStarted(stage: StreamingSessionWorkStage, revision: Long) {
                starts += stage to revision
            }

            override fun onStageFinished(sample: StreamingSessionDiagnosticSample) {
                finishes += sample
            }
        }
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "diagnostic-session" },
            diagnostics = diagnostics,
        )

        session.submit(MarkdownUpdate.Append("diagnosed"))
        advanceUntilIdle()

        assertEquals(
            setOf(
                StreamingSessionWorkStage.SourceUpdate,
                StreamingSessionWorkStage.Parse,
                StreamingSessionWorkStage.Diff,
            ),
            finishes.map { it.stage }.toSet(),
        )
        assertTrue(finishes.all { it.revision == 1L && it.durationNanos >= 0L })
        assertEquals(
            starts.sortedBy { it.first.ordinal },
            finishes.map { it.stage to it.revision }.sortedBy { it.first.ordinal },
        )
        session.close()
    }

    @Test
    fun `transport updates publish lightweight input state without copying render source`() = runTest {
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(100),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "input-session" },
        )

        repeat(1_000) {
            session.submit(MarkdownUpdate.Append("x"))
        }

        assertEquals(1_000L, session.inputState.value.revision)
        assertEquals(1_000, session.inputState.value.sourceLength)
        assertEquals(0L, session.state.value.revision)
        assertEquals("", session.state.value.source)
        assertEquals(0L, session.metrics.value.sourceSnapshots)

        runCurrent()

        assertEquals(1_000L, session.state.value.documentRevision)
        assertEquals(1_000, session.state.value.source.length)
        assertEquals(1L, session.metrics.value.sourceSnapshots)
        session.close()
    }

    @Test
    fun `adaptive cadence changes deterministically at ten thousand characters`() {
        val policy = StreamingPresentationCadencePolicy.Adaptive()

        assertEquals(16L, policy.intervalMillis(9_999))
        assertEquals(32L, policy.intervalMillis(10_000))
        assertEquals(32L, policy.intervalMillis(50_000))
    }

    @Test
    fun `complete bypasses a pending fixed cadence and flushes final source`() = runTest {
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(10_000),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "terminal-session" },
        )

        session.submit(MarkdownUpdate.Append("first"))
        runCurrent()
        session.submit(MarkdownUpdate.Append(" second"))
        session.submit(MarkdownUpdate.Complete)
        runCurrent()

        assertEquals("first second", session.state.value.source)
        assertEquals(StreamingSessionPhase.Completed, session.state.value.phase)
        assertEquals(StreamingSessionPhase.Completed, session.inputState.value.phase)
        session.close()
    }

    @Test
    fun `parser sessions receive explicit mutations and complete canonical reparse`() = runTest {
        val requests = mutableListOf<MarkdownParseRequest>()
        var createdSessions = 0
        var closedSessions = 0
        val factory = MarkdownParserFactory {
            createdSessions += 1
            object : MarkdownParserSession {
                override suspend fun parse(request: MarkdownParseRequest): MarkdownDocument {
                    requests += request
                    return paragraphDocument(request.source)
                }

                override fun close() {
                    closedSessions += 1
                }
            }
        }
        val ids = ArrayDeque(listOf("first", "second"))
        val session = StreamingMarkdownSession(
            parserFactory = factory,
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { ids.removeFirst() },
        )

        session.submit(MarkdownUpdate.Append("a"))
        runCurrent()
        session.submit(MarkdownUpdate.Append("b"))
        runCurrent()
        session.submit(MarkdownUpdate.Complete)
        runCurrent()

        assertTrue(requests[0].mutation is MarkdownSourceMutation.Initial)
        assertEquals(SourceRange(1, 2), (requests[1].mutation as MarkdownSourceMutation.Append).range)
        assertTrue(requests[2].mutation is MarkdownSourceMutation.Reparse)
        assertTrue(requests[2].isComplete)

        session.submit(MarkdownUpdate.Reset)
        runCurrent()
        session.submit(MarkdownUpdate.Append("z"))
        runCurrent()

        assertEquals(2, createdSessions)
        assertTrue(closedSessions >= 1)
        assertEquals("second", requests.last().sessionId)
        assertTrue(requests.last().mutation is MarkdownSourceMutation.Initial)
        session.close()
    }

    @Test
    fun `cancel immediately asks parser to canonicalize its visible tail`() = runTest {
        val requests = mutableListOf<MarkdownParseRequest>()
        val session = StreamingMarkdownSession(
            parserFactory = MarkdownParserFactory {
                object : MarkdownParserSession {
                    override suspend fun parse(request: MarkdownParseRequest): MarkdownDocument {
                        requests += request
                        return paragraphDocument(request.source)
                    }
                }
            },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "cancel-finalization" },
        )

        session.submit(MarkdownUpdate.Append("tail"))
        runCurrent()
        session.submit(MarkdownUpdate.Cancel)
        runCurrent()

        assertEquals(MarkdownParseFinalization.Cancel, requests.last().finalization)
        assertTrue(requests.last().shouldCanonicalizeTail)
        assertTrue(!requests.last().isComplete)
        assertEquals(StreamingSessionPhase.Cancelled, session.state.value.phase)
        assertEquals("tail", session.state.value.document.blocks.single().renderedText)
        session.close()
    }

    @Test
    fun `source limit rejects append atomically and keeps the last safe document`() = runTest {
        var parseCount = 0
        val signals = mutableListOf<MarkdownStabilitySignal>()
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ ->
                parseCount += 1
                paragraphDocument(source)
            },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
                safetyPolicy = StreamingMarkdownSafetyPolicy(maxSourceUtf16Units = 8),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "bounded" },
            diagnostics = object : StreamingSessionDiagnostics {
                override fun onStabilitySignal(signal: MarkdownStabilitySignal) {
                    signals += signal
                }
            },
        )

        session.submit(MarkdownUpdate.Append("12345678"))
        advanceUntilIdle()
        assertEquals("12345678", session.state.value.source)
        assertEquals(1, parseCount)

        val failedRevision = session.submit(MarkdownUpdate.Append("9"))
        advanceUntilIdle()

        assertEquals(2L, failedRevision)
        assertEquals(StreamingSessionPhase.Failed, session.state.value.phase)
        assertEquals("12345678", session.state.value.source)
        assertEquals("12345678", session.state.value.document.blocks.single().renderedText)
        assertEquals(8, session.inputState.value.sourceLength)
        assertEquals(1, parseCount)
        assertEquals(1L, session.metrics.value.rejectedUpdates)
        assertEquals(
            MarkdownLimitKind.SourceUtf16Units,
            (session.state.value.failure as StreamingMarkdownFailure.LimitExceeded).kind,
        )
        assertEquals(MarkdownStabilityEventKind.InputRejected, signals.single().event)
        assertEquals(16, signals.single().sourceLengthBucket)
        session.close()
    }

    @Test
    fun `reset recovers a session after an oversized snapshot`() = runTest {
        val ids = ArrayDeque(listOf("failed", "recovered"))
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { source, _ -> paragraphDocument(source) },
            parentScope = this,
            config = StreamingMarkdownSessionConfig(
                presentationCadence = StreamingPresentationCadencePolicy.Fixed(0),
                safetyPolicy = StreamingMarkdownSafetyPolicy(maxSourceUtf16Units = 4),
            ),
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { ids.removeFirst() },
        )

        session.submit(MarkdownUpdate.ReplaceSnapshot("12345"))
        assertEquals(StreamingSessionPhase.Failed, session.state.value.phase)
        assertEquals("", session.state.value.source)

        session.submit(MarkdownUpdate.Reset)
        session.submit(MarkdownUpdate.Append("safe"))
        advanceUntilIdle()

        assertEquals("recovered", session.state.value.sessionId)
        assertEquals(StreamingSessionPhase.Streaming, session.state.value.phase)
        assertEquals("safe", session.state.value.document.blocks.single().renderedText)
        assertNull(session.state.value.failure)
        session.close()
    }

    @Test
    fun `parser failures are classified without changing the typed failure contract`() = runTest {
        val session = StreamingMarkdownSession(
            parser = MarkdownDocumentParser { _, _ -> throw IndexOutOfBoundsException() },
            parentScope = this,
            parserDispatcher = StandardTestDispatcher(testScheduler),
            sessionIdFactory = { "classified" },
        )

        session.submit(MarkdownUpdate.Append("broken"))
        advanceUntilIdle()

        val failure = session.state.value.failure as StreamingMarkdownFailure.ParserFailed
        assertEquals(MarkdownParserFailureCategory.InvalidRange, failure.category)
        session.close()
    }
}
