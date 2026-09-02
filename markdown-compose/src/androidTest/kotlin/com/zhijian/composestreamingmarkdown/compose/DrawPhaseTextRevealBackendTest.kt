package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrawPhaseTextRevealBackendTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun alphaFramesExposeFinalSemanticsWithoutCompositionOrLayoutWork() {
        val time = AtomicLong(0)
        val timeSource = RevealTimeSource(time::get)
        val ledger = RevealLedger()
        val observer = CountingObserver()
        val initial = transition(initialState(), paragraphDocument("Stable prefix"), 1)
        val appended = transition(initial, paragraphDocument("Stable prefix and new words."), 2)
        val state = mutableStateOf(initial)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(300.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    timeSource = timeSource,
                    observer = observer,
                    modifier = Modifier.testTag(DOCUMENT_TAG),
                    textStyle = TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText("Stable prefix and new words.", useUnmergedTree = true)
            .assertTextEquals("Stable prefix and new words.")

        val baseline = observer.snapshot()
        val baselineLayout = observer.latestLayout ?: error("Expected a text layout")
        listOf(650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            time.set(checkpoint)
            composeRule.mainClock.advanceTimeByFrame()
        }

        val final = observer.snapshot()
        val finalLayout = observer.latestLayout ?: error("Expected a final text layout")
        assertEquals(baseline.compositions, final.compositions)
        assertEquals(baseline.layouts, final.layouts)
        assertTrue(final.draws > baseline.draws)
        assertEquals(baselineLayout.size, finalLayout.size)
        assertEquals(baselineLayout.lineCount, finalLayout.lineCount)
    }

    @Test
    fun appendAfterIdleUsesCurrentMonotonicTimeInsteadOfSleepingFrameClock() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val initial = transition(initialState(), paragraphDocument("Stable prefix"), 1)
        val appended = transition(
            initial,
            paragraphDocument("Stable prefix after a long idle period."),
            2,
        )
        val state = mutableStateOf(initial)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state.value,
                revealLedger = ledger,
                timeSource = RevealTimeSource(time::get),
                textStyle = TextStyle(color = Color.Black, fontSize = 16.sp),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(10_000)

        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle {
            assertTrue(ledger.hasActiveAnimations(10_000))
            assertTrue(
                ledger.frame(BlockId("paragraph"), appended.source.length, 10_000)
                    .ranges.isNotEmpty(),
            )
        }
    }

    @Test
    fun updatingTailBlockDoesNotRecomposeOrRelayoutHistoricalBlock() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val historicalObserver = CountingObserver()
        val tailObserver = CountingObserver()
        val initialDocument = twoParagraphDocument("Historical block", "Tail")
        val initial = transition(initialState(), initialDocument, 1)
        val next = transition(initial, twoParagraphDocument("Historical block", "Tail appended"), 2)
        val state = mutableStateOf(initial)
        val backend = RoutingBackend(
            observers = mapOf(
                BlockId("history") to historicalObserver,
                BlockId("tail") to tailObserver,
            ),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state.value,
                revealLedger = ledger,
                revealBackend = backend,
                timeSource = RevealTimeSource(time::get),
                textStyle = TextStyle(fontSize = 16.sp),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        val historicalBaseline = historicalObserver.snapshot()
        val tailBaseline = tailObserver.snapshot()

        composeRule.runOnIdle { state.value = next }
        composeRule.mainClock.advanceTimeByFrame()

        assertEquals(historicalBaseline.compositions, historicalObserver.snapshot().compositions)
        assertEquals(historicalBaseline.layouts, historicalObserver.snapshot().layouts)
        assertTrue(tailObserver.snapshot().compositions > tailBaseline.compositions)
        assertTrue(tailObserver.snapshot().layouts > tailBaseline.layouts)
    }

    @Test
    fun updatingTailOfTwoHundredBlocksSkipsTheEntireStableHistory() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val firstObserver = CountingObserver()
        val middleObserver = CountingObserver()
        val tailObserver = CountingObserver()
        val initialDocument = manyParagraphDocument(
            count = 200,
            tailText = "Tail",
        )
        val initial = transition(initialState(), initialDocument, 1)
        val next = transition(
            initial,
            manyParagraphDocument(count = 200, tailText = "Tail appended"),
            2,
        )
        val state = mutableStateOf(initial)
        val backend = RoutingBackend(
            observers = mapOf(
                BlockId("block-0") to firstObserver,
                BlockId("block-100") to middleObserver,
                BlockId("block-199") to tailObserver,
            ),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state.value,
                revealLedger = ledger,
                revealBackend = backend,
                timeSource = RevealTimeSource(time::get),
                textStyle = TextStyle(fontSize = 16.sp),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        val firstBaseline = firstObserver.snapshot()
        val middleBaseline = middleObserver.snapshot()
        val tailBaseline = tailObserver.snapshot()

        composeRule.runOnIdle { state.value = next }
        composeRule.mainClock.advanceTimeByFrame()

        assertEquals(firstBaseline.compositions, firstObserver.snapshot().compositions)
        assertEquals(firstBaseline.layouts, firstObserver.snapshot().layouts)
        assertEquals(middleBaseline.compositions, middleObserver.snapshot().compositions)
        assertEquals(middleBaseline.layouts, middleObserver.snapshot().layouts)
        assertTrue(tailObserver.snapshot().compositions > tailBaseline.compositions)
        assertTrue(tailObserver.snapshot().layouts > tailBaseline.layouts)
    }

    @Test
    fun widthAndTypographyRelayoutContinueTheExistingAbsoluteRevealTimeline() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val state = transition(initialState(), paragraphDocument("A paragraph that wraps."), 1)
        val blockId = state.document.blocks.single().id
        val width = mutableStateOf(300.dp)
        val style = mutableStateOf(TextStyle(fontSize = 16.sp, lineHeight = 22.sp))

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(width.value)) {
                StreamingMarkdownDocument(
                    state = state,
                    revealLedger = ledger,
                    timeSource = RevealTimeSource(time::get),
                    textStyle = style.value,
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(250)
        composeRule.mainClock.advanceTimeByFrame()
        val alphaBeforeRelayout = composeRule.runOnIdle {
            ledger.frame(blockId, state.source.length, time.get()).blockAlpha
        }

        composeRule.runOnIdle {
            width.value = 190.dp
            style.value = TextStyle(fontSize = 19.sp, lineHeight = 28.sp)
        }
        composeRule.mainClock.advanceTimeByFrame()
        val alphaAfterRelayout = composeRule.runOnIdle {
            ledger.frame(blockId, state.source.length, time.get()).blockAlpha
        }

        assertEquals(alphaBeforeRelayout, alphaAfterRelayout, 0.00001f)
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            assertTrue(ledger.frame(blockId, state.source.length, time.get()).isFullyVisible)
        }
    }

    @Test
    fun disposingAndReenteringAfterTheDeadlineDoesNotReplayTheBlock() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val state = transition(initialState(), paragraphDocument("Offscreen text"), 1)
        val blockId = state.document.blocks.single().id
        val isVisible = mutableStateOf(true)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            if (isVisible.value) {
                StreamingMarkdownDocument(
                    state = state,
                    revealLedger = ledger,
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(100)
        composeRule.runOnIdle { isVisible.value = false }
        composeRule.mainClock.advanceTimeByFrame()

        time.set(1_000)
        composeRule.runOnIdle { isVisible.value = true }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithText("Offscreen text", useUnmergedTree = true)
            .assertTextEquals("Offscreen text")
        composeRule.runOnIdle {
            assertTrue(ledger.frame(blockId, state.source.length, time.get()).isFullyVisible)
            assertTrue(!ledger.hasActiveAnimations(time.get()))
        }
    }

    @Test
    fun exactMaskKeepsFullTextDrawPassesIndependentFromActiveRangeCount() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val observer = DrawDiagnosticObserver()
        val initial = transition(initialState(), paragraphDocument("Prefix"), 1)
        val appendedText = buildString {
            append("Prefix")
            repeat(80) { index -> append(" word").append(index) }
        }
        val appended = transition(initial, paragraphDocument(appendedText), 2)
        val state = mutableStateOf(initial)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(320.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = ExactMaskDrawPhaseTextRevealBackend,
                    motionSpec = MarkdownMotionSpec(
                        performancePolicy = RevealPerformancePolicy(
                            mode = RevealPerformanceMode.FullFidelity,
                        ),
                    ),
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = TextStyle(color = Color.Black, fontSize = 16.sp, lineHeight = 23.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        // The first frame publishes the new TextLayoutResult; mask drawing starts on the next one.
        composeRule.mainClock.advanceTimeByFrame()
        time.set(650)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        assertTrue(
            "Expected many active ranges, got ${observer.maxActiveRanges.get()}",
            observer.maxActiveRanges.get() > 40,
        )
        assertTrue(
            "Expected visible range masks, got ${observer.maxMaskPathPasses.get()}",
            observer.maxMaskPathPasses.get() > 20,
        )
        assertTrue(
            "Whitespace-only ranges must not allocate a mask pass",
            observer.maxMaskPathPasses.get() <= observer.maxActiveRanges.get(),
        )
        assertTrue("Expected stable + one active tile text draw", observer.maxTextDrawPasses.get() <= 2)
        assertTrue(observer.maxOffscreenAreaPx.get() > 0)
    }

    @Test
    fun exactMaskCandidateIsRejectedWhenPremultipliedAlphaChangesPixels() {
        val time = AtomicLong(0)
        val initial = transition(initialState(), paragraphDocument("Stable prefix"), 1)
        val finalText = "Stable prefix 新增 words 👋🏽 and e\u0301 reveal across lines."
        val appended = transition(initial, paragraphDocument(finalText), 2)
        val exactState = mutableStateOf(initial.copy(sessionId = "exact-mask-session"))
        val referenceState = mutableStateOf(initial.copy(sessionId = "exact-reference-session"))
        val exactLedger = RevealLedger()
        val referenceLedger = RevealLedger()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Column {
                Box(
                    Modifier
                        .width(280.dp)
                        .background(Color.White)
                        .testTag(VISUAL_CAPTURE_TAG),
                ) {
                    StreamingMarkdownDocument(
                        state = exactState.value,
                        revealLedger = exactLedger,
                        revealBackend = ExactMaskDrawPhaseTextRevealBackend,
                        timeSource = RevealTimeSource(time::get),
                        textStyle = TextStyle(
                            color = Color.Black,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                        ),
                    )
                }
                Box(
                    Modifier
                        .width(280.dp)
                        .background(Color.White)
                        .testTag(EXACT_REFERENCE_VISUAL_CAPTURE_TAG),
                ) {
                    StreamingMarkdownDocument(
                        state = referenceState.value,
                        revealLedger = referenceLedger,
                        revealBackend = DrawPhaseTextRevealBackend,
                        timeSource = RevealTimeSource(time::get),
                        textStyle = TextStyle(
                            color = Color.Black,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                        ),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            exactState.value = appended.copy(sessionId = "exact-mask-session")
            referenceState.value = appended.copy(sessionId = "exact-reference-session")
        }
        composeRule.mainClock.advanceTimeByFrame()

        var foundIntermediateMismatch = false
        listOf(600L, 650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            time.set(checkpoint)
            composeRule.mainClock.advanceTimeByFrame()
            val exact = composeRule.onNodeWithTag(VISUAL_CAPTURE_TAG).captureToImage()
            val legacy = composeRule.onNodeWithTag(EXACT_REFERENCE_VISUAL_CAPTURE_TAG)
                .captureToImage()

            val difference = pixelDifference(exact, legacy)
            if (checkpoint == 600L || checkpoint == 1_200L) {
                assertEquals("Expected endpoint parity at ${checkpoint}ms", 0, difference.changedPixels)
            } else if (difference.maxChannelDifference > 1) {
                foundIntermediateMismatch = true
            }
        }
        assertTrue(
            "The exact-mask candidate must stay rejected until intermediate pixels match",
            foundIntermediateMismatch,
        )
    }

    @Test
    fun recordedDrawCandidateMatchesReferenceAtEverySwiftCheckpoint() {
        val time = AtomicLong(0)
        val initial = transition(initialState(), paragraphDocument("Stable prefix"), 1)
        val finalText = "Stable prefix 新增 words 👋🏽 and e\u0301 reveal across lines."
        val appended = transition(initial, paragraphDocument(finalText), 2)
        val recordedState = mutableStateOf(initial.copy(sessionId = "recorded-session"))
        val referenceState = mutableStateOf(initial.copy(sessionId = "reference-session"))
        val recordedLedger = RevealLedger()
        val referenceLedger = RevealLedger()
        val captureWidth = mutableStateOf(280.dp)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Column {
                Box(
                    Modifier
                        .width(captureWidth.value)
                        .background(Color.White)
                        .testTag(RECORDED_VISUAL_CAPTURE_TAG),
                ) {
                    StreamingMarkdownDocument(
                        state = recordedState.value,
                        revealLedger = recordedLedger,
                        revealBackend = RecordedDrawPhaseTextRevealBackend,
                        timeSource = RevealTimeSource(time::get),
                        textStyle = TextStyle(
                            color = Color.Black,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                        ),
                    )
                }
                Box(
                    Modifier
                        .width(captureWidth.value)
                        .background(Color.White)
                        .testTag(REFERENCE_VISUAL_CAPTURE_TAG),
                ) {
                    StreamingMarkdownDocument(
                        state = referenceState.value,
                        revealLedger = referenceLedger,
                        revealBackend = DrawPhaseTextRevealBackend,
                        timeSource = RevealTimeSource(time::get),
                        textStyle = TextStyle(
                            color = Color.Black,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                        ),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            recordedState.value = appended.copy(sessionId = "recorded-session")
            referenceState.value = appended.copy(sessionId = "reference-session")
            // Exercise the candidate's layout-mismatch/cache-rebuild guard in the same revision.
            captureWidth.value = 260.dp
        }
        composeRule.mainClock.advanceTimeByFrame()

        listOf(600L, 650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            time.set(checkpoint)
            composeRule.mainClock.advanceTimeByFrame()
            val recorded = composeRule.onNodeWithTag(RECORDED_VISUAL_CAPTURE_TAG).captureToImage()
            val reference = composeRule.onNodeWithTag(REFERENCE_VISUAL_CAPTURE_TAG).captureToImage()

            val difference = pixelDifference(recorded, reference)
            assertEquals(
                "checkpoint=$checkpoint max=${difference.maxChannelDifference} " +
                    "changed=${difference.changedPixels}",
                0,
                difference.changedPixels,
            )
            assertEquals(
                "checkpoint=$checkpoint must be byte-for-byte identical",
                0,
                difference.maxChannelDifference,
            )
        }
    }

    @Test
    fun recordedDirectAttributionMatchesReferenceWithoutRecordOrReplay() {
        val previousProperty = System.getProperty(RECORDED_ATTRIBUTION_PROPERTY)
        System.setProperty(RECORDED_ATTRIBUTION_PROPERTY, "direct")
        try {
            val time = AtomicLong(0)
            val initial = transition(initialState(), paragraphDocument("Stable prefix"), 1)
            val appended = transition(
                initial,
                paragraphDocument("Stable prefix direct attribution suffix."),
                2,
            )
            val recordedState = mutableStateOf(initial.copy(sessionId = "recorded-direct"))
            val referenceState = mutableStateOf(initial.copy(sessionId = "reference-direct"))
            val recordedLedger = RevealLedger()
            val referenceLedger = RevealLedger()
            val observer = RecordedDiagnosticObserver()

            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                Column {
                    Box(
                        Modifier
                            .width(260.dp)
                            .background(Color.White)
                            .testTag(RECORDED_VISUAL_CAPTURE_TAG),
                    ) {
                        StreamingMarkdownDocument(
                            state = recordedState.value,
                            revealLedger = recordedLedger,
                            revealBackend = RecordedDrawPhaseTextRevealBackend,
                            timeSource = RevealTimeSource(time::get),
                            observer = observer,
                            textStyle = TextStyle(
                                color = Color.Black,
                                fontSize = 18.sp,
                                lineHeight = 26.sp,
                            ),
                        )
                    }
                    Box(
                        Modifier
                            .width(260.dp)
                            .background(Color.White)
                            .testTag(REFERENCE_VISUAL_CAPTURE_TAG),
                    ) {
                        StreamingMarkdownDocument(
                            state = referenceState.value,
                            revealLedger = referenceLedger,
                            revealBackend = DrawPhaseTextRevealBackend,
                            timeSource = RevealTimeSource(time::get),
                            textStyle = TextStyle(
                                color = Color.Black,
                                fontSize = 18.sp,
                                lineHeight = 26.sp,
                            ),
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeByFrame()
            time.set(600L)
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.runOnIdle {
                recordedState.value = appended.copy(sessionId = "recorded-direct")
                referenceState.value = appended.copy(sessionId = "reference-direct")
            }

            listOf(600L, 650L, 850L).forEach { checkpoint ->
                time.set(checkpoint)
                composeRule.mainClock.advanceTimeByFrame()
                val recorded = composeRule.onNodeWithTag(RECORDED_VISUAL_CAPTURE_TAG)
                    .captureToImage()
                val reference = composeRule.onNodeWithTag(REFERENCE_VISUAL_CAPTURE_TAG)
                    .captureToImage()
                val difference = pixelDifference(recorded, reference)
                assertEquals("checkpoint=$checkpoint", 0, difference.changedPixels)
                assertEquals("checkpoint=$checkpoint", 0, difference.maxChannelDifference)
            }

            composeRule.runOnIdle {
                val activeDraws = observer.samples.filter {
                    it.event == TextRenderDiagnosticEvent.Draw && it.activeRangeCount > 0
                }
                assertTrue(activeDraws.isNotEmpty())
                assertEquals(
                    0,
                    activeDraws.sumOf(TextRenderDiagnosticSample::displayListRecordPasses),
                )
                assertEquals(
                    0,
                    activeDraws.sumOf(TextRenderDiagnosticSample::displayListReplayPasses),
                )
                assertEquals(
                    0L,
                    activeDraws.maxOf(TextRenderDiagnosticSample::offscreenAreaPx),
                )
            }
        } finally {
            if (previousProperty == null) {
                System.clearProperty(RECORDED_ATTRIBUTION_PROPERTY)
            } else {
                System.setProperty(RECORDED_ATTRIBUTION_PROPERTY, previousProperty)
            }
        }
    }

    @Test
    fun recordedGenerationChangeDrawsDirectWithoutReplayingTheOldLayer() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val initial = transition(initialState(), paragraphDocument("Stable"), 1)
        val firstAppend = transition(initial, paragraphDocument("Stable first suffix"), 2)
        val secondAppend = transition(
            firstAppend,
            paragraphDocument("Stable first suffix second suffix"),
            3,
        )
        val state = mutableStateOf(initial)
        val observer = RecordedDiagnosticObserver()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(260.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = RecordedDrawPhaseTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { state.value = firstAppend }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(650L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            assertTrue(
                observer.samples.any {
                    it.event == TextRenderDiagnosticEvent.Draw &&
                        it.displayListRecordPasses == 1 &&
                        it.displayListReplayPasses > 0
                },
            )
            state.value = secondAppend
        }

        // Keep the shared frame stamp unchanged. A new generation must use exact direct drawing;
        // the promoted layer from the previous generation is retained but cannot be replayed.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            val firstNewGenerationDraw = observer.samples.last {
                it.event == TextRenderDiagnosticEvent.Draw && it.textDrawPasses > 0
            }
            assertTrue(firstNewGenerationDraw.activeRangeCount > 0)
            assertEquals(0, firstNewGenerationDraw.displayListRecordPasses)
            assertEquals(0, firstNewGenerationDraw.displayListReplayPasses)
        }
    }

    @Test
    fun recordedDrawCandidateRecordsAnActiveBandAndClearsItOnceAtCompletion() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val stablePrefix = List(24) { index -> "stable-$index" }.joinToString(" ")
        val initial = transition(initialState(), paragraphDocument(stablePrefix), 1)
        val appended = transition(
            initial,
            paragraphDocument("$stablePrefix short suffix."),
            2,
        )
        val state = mutableStateOf(initial)
        val observer = RecordedDiagnosticObserver()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(240.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = RecordedDrawPhaseTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            val firstGenerationDraw = observer.samples.last {
                it.event == TextRenderDiagnosticEvent.Draw
            }
            assertTrue(firstGenerationDraw.activeRangeCount > 0)
            assertEquals(0, firstGenerationDraw.displayListRecordPasses)
            assertEquals(0, firstGenerationDraw.displayListReplayPasses)
        }
        time.set(650)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        time.set(1_200)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle {
            val draws = observer.samples.filter { it.event == TextRenderDiagnosticEvent.Draw }
            assertEquals(
                draws.joinToString(),
                1,
                draws.sumOf(TextRenderDiagnosticSample::displayListRecordPasses),
            )
            assertEquals(
                1,
                observer.samples
                    .filter { it.event == TextRenderDiagnosticEvent.Release }
                    .sumOf(TextRenderDiagnosticSample::displayListRecordPasses),
            )
            assertTrue(draws.any { it.displayListReplayPasses > 0 })
            val recorded = draws.single { it.displayListRecordPasses == 1 }
            assertTrue(recorded.offscreenAreaPx > 0L)
            val layoutArea = recorded.layoutWidthPx.toLong() * recorded.layoutHeightPx.toLong()
            assertTrue(layoutArea > 0L)
            val bandToLayoutRatio = recorded.offscreenAreaPx.toFloat() / layoutArea.toFloat()
            assertTrue(bandToLayoutRatio > 0f)
            assertTrue(bandToLayoutRatio < 1f)
        }
    }

    @Test
    fun recordedDrawClearsTheRetainedLayerWhenCacheRebuildsAtCompletion() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val stablePrefix = List(24) { index -> "stable-$index" }.joinToString(" ")
        val initial = transition(initialState(), paragraphDocument(stablePrefix), 1)
        val appended = transition(initial, paragraphDocument("$stablePrefix suffix."), 2)
        val state = mutableStateOf(initial)
        val width = mutableStateOf(240.dp)
        val observer = RecordedDiagnosticObserver()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(width.value)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = RecordedDrawPhaseTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(650)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        // Rebuild drawWithCache and complete before another active frame can overwrite the old
        // layer. The remembered owner must still issue one empty 1x1 record.
        composeRule.runOnIdle {
            width.value = 300.dp
            time.set(1_200)
        }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle {
            assertEquals(
                1,
                observer.samples
                    .filter { it.event == TextRenderDiagnosticEvent.Release }
                    .sumOf(TextRenderDiagnosticSample::displayListRecordPasses),
            )
        }
    }

    private class RoutingBackend(
        private val observers: Map<BlockId, TextRenderObserver>,
    ) : TextRevealBackend {
        @Composable
        override fun Render(
            input: TextRenderInput,
            ledger: RevealLedger,
            frameClock: RevealFrameClock,
            modifier: Modifier,
            style: TextStyle,
            observer: TextRenderObserver?,
        ) {
            DrawPhaseTextRevealBackend.Render(
                input = input,
                ledger = ledger,
                frameClock = frameClock,
                modifier = modifier,
                style = style,
                observer = observers[input.blockId],
            )
        }
    }

    private class CountingObserver : TextRenderObserver {
        private val compositions = AtomicInteger()
        private val layouts = AtomicInteger()
        private val draws = AtomicInteger()
        @Volatile
        var latestLayout: TextLayoutResult? = null

        override fun onComposition() {
            compositions.incrementAndGet()
        }

        override fun onComposeTextLayout(result: TextLayoutResult) {
            latestLayout = result
            layouts.incrementAndGet()
        }

        override fun onDraw(drawTextPasses: Int) {
            draws.incrementAndGet()
        }

        fun snapshot() = Counts(compositions.get(), layouts.get(), draws.get())
    }

    private class DrawDiagnosticObserver : TextRenderObserver {
        val maxActiveRanges = AtomicInteger()
        val maxTextDrawPasses = AtomicInteger()
        val maxMaskPathPasses = AtomicInteger()
        val maxOffscreenAreaPx = AtomicLong()

        override fun onDiagnosticSample(sample: TextRenderDiagnosticSample) {
            if (sample.event != TextRenderDiagnosticEvent.Draw) return
            maxActiveRanges.getAndUpdate { maxOf(it, sample.activeRangeCount) }
            maxTextDrawPasses.getAndUpdate { maxOf(it, sample.textDrawPasses) }
            maxMaskPathPasses.getAndUpdate { maxOf(it, sample.maskPathPasses) }
            maxOffscreenAreaPx.getAndUpdate { maxOf(it, sample.offscreenAreaPx) }
        }
    }

    private class RecordedDiagnosticObserver : TextRenderObserver {
        val samples = CopyOnWriteArrayList<TextRenderDiagnosticSample>()

        override fun onDiagnosticSample(sample: TextRenderDiagnosticSample) {
            samples += sample
        }
    }

    private data class Counts(val compositions: Int, val layouts: Int, val draws: Int)

    private companion object {
        const val DOCUMENT_TAG = "formal-streaming-document"
        const val VISUAL_CAPTURE_TAG = "exact-mask-visual-capture"
        const val EXACT_REFERENCE_VISUAL_CAPTURE_TAG = "exact-reference-visual-capture"
        const val RECORDED_VISUAL_CAPTURE_TAG = "recorded-draw-visual-capture"
        const val REFERENCE_VISUAL_CAPTURE_TAG = "reference-draw-visual-capture"
        const val RECORDED_ATTRIBUTION_PROPERTY =
            "com.zhijian.composestreamingmarkdown.recorded.attribution"
    }
}

private fun pixelDifference(exact: ImageBitmap, legacy: ImageBitmap): PixelDifference {
    assertEquals(legacy.width, exact.width)
    assertEquals(legacy.height, exact.height)
    val exactPixels = IntArray(exact.width * exact.height)
    val legacyPixels = IntArray(legacy.width * legacy.height)
    exact.asAndroidBitmap().getPixels(exactPixels, 0, exact.width, 0, 0, exact.width, exact.height)
    legacy.asAndroidBitmap().getPixels(legacyPixels, 0, legacy.width, 0, 0, legacy.width, legacy.height)
    var maxChannelDifference = 0
    var changedPixels = 0
    exactPixels.indices.forEach { index ->
        val first = exactPixels[index]
        val second = legacyPixels[index]
        val channelDifference = maxOf(
            kotlin.math.abs(android.graphics.Color.red(first) - android.graphics.Color.red(second)),
            kotlin.math.abs(android.graphics.Color.green(first) - android.graphics.Color.green(second)),
            kotlin.math.abs(android.graphics.Color.blue(first) - android.graphics.Color.blue(second)),
            kotlin.math.abs(android.graphics.Color.alpha(first) - android.graphics.Color.alpha(second)),
        )
        if (first != second) changedPixels += 1
        maxChannelDifference = maxOf(maxChannelDifference, channelDifference)
    }
    return PixelDifference(maxChannelDifference, changedPixels)
}

private data class PixelDifference(val maxChannelDifference: Int, val changedPixels: Int)

private fun initialState() = MarkdownDocumentState(
    sessionId = "session",
    revision = 0,
    documentRevision = 0,
    source = "",
    document = MarkdownDocument.Empty,
    diff = null,
    motionPlan = MotionPlan.empty(0),
    phase = StreamingSessionPhase.Idle,
)

private fun transition(
    previous: MarkdownDocumentState,
    parsed: MarkdownDocument,
    revision: Long,
): MarkdownDocumentState {
    val diff = DocumentDiffer().diff(previous.document, parsed)
    return previous.copy(
        revision = revision,
        documentRevision = revision,
        source = parsed.blocks.joinToString("\n\n") { it.renderedText },
        document = diff.document,
        diff = diff,
        motionPlan = MotionPlanner().plan(revision, diff),
        phase = StreamingSessionPhase.Streaming,
    )
}

private fun paragraphDocument(text: String): MarkdownDocument = MarkdownDocument.of(
    blocks = listOf(
        ParagraphBlock(
            id = BlockId("paragraph"),
            sourceRange = SourceRange(0, text.length),
            content = InlineContent.plain(text),
        ),
    ),
    sourceLength = text.length,
)

private fun twoParagraphDocument(first: String, second: String): MarkdownDocument {
    val sourceLength = first.length + 2 + second.length
    return MarkdownDocument.of(
        blocks = listOf(
            ParagraphBlock(
                id = BlockId("history"),
                sourceRange = SourceRange(0, first.length),
                content = InlineContent.plain(first),
            ),
            ParagraphBlock(
                id = BlockId("tail"),
                sourceRange = SourceRange(first.length + 2, sourceLength),
                content = InlineContent.plain(second, sourceStart = first.length + 2),
            ),
        ),
        sourceLength = sourceLength,
    )
}

private fun manyParagraphDocument(count: Int, tailText: String): MarkdownDocument {
    require(count > 0)
    var sourceStart = 0
    val blocks = List(count) { index ->
        val text = if (index == count - 1) tailText else "Historical block $index"
        ParagraphBlock(
            id = BlockId("block-$index"),
            sourceRange = SourceRange(sourceStart, sourceStart + text.length),
            content = InlineContent.plain(text, sourceStart = sourceStart),
        ).also {
            sourceStart += text.length + 2
        }
    }
    return MarkdownDocument.of(
        blocks = blocks,
        sourceLength = (sourceStart - 2).coerceAtLeast(0),
    )
}
