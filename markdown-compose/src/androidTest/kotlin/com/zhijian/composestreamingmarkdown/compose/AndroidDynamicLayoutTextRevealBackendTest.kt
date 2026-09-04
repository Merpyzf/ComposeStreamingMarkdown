package com.zhijian.composestreamingmarkdown.compose

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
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
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidDynamicLayoutTextRevealBackendTest {
    @Test
    fun unsupportedComposeStyleFailsExplicitlyInsteadOfSilentlyDowngrading() {
        val failure = runCatching {
            validateDynamicLayoutTextStyle(TextStyle(fontWeight = FontWeight.Bold))
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("fontWeight"))
    }

    @Test
    fun adaptiveSelectorUsesDynamicOnlyForVerifiedPlainTextStyles() {
        assertTrue(
            supportsDynamicLayoutTextStyle(
                TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
            ),
        )
        assertFalse(supportsDynamicLayoutTextStyle(TextStyle(fontWeight = FontWeight.Bold)))
    }

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun strictAppendUsesIncrementalReflowAndAlphaFramesOnlyDraw() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val observer = DynamicCountingObserver()
        val initial = dynamicTransition(dynamicInitialState(), "Stable prefix", revision = 1)
        val appended = dynamicTransition(
            initial,
            "Stable prefix and newly revealed words.",
            revision = 2,
        )
        val state = mutableStateOf(initial)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(300.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = AndroidDynamicLayoutTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        val rebuildsBeforeAppend = observer.maxFullLayoutRebuilds.get()

        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText(
            "Stable prefix and newly revealed words.",
            useUnmergedTree = true,
        ).assertTextEquals("Stable prefix and newly revealed words.")
        assertEquals(rebuildsBeforeAppend, observer.maxFullLayoutRebuilds.get())
        assertTrue(observer.maxIncrementalReflows.get() >= 1)

        val compositionBaseline = observer.compositions.get()
        val layoutBaseline = observer.layouts.get()
        val drawBaseline = observer.draws.get()
        val spanStructureBaseline = observer.maxRevealSpanStructureChanges.get()
        listOf(650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            time.set(checkpoint)
            composeRule.mainClock.advanceTimeByFrame()
        }

        assertEquals(compositionBaseline, observer.compositions.get())
        assertEquals(layoutBaseline, observer.layouts.get())
        assertTrue(observer.draws.get() > drawBaseline)
        assertEquals(1, observer.maxTextDrawPasses.get())
        assertEquals(spanStructureBaseline, observer.maxRevealSpanStructureChanges.get())
    }

    @Test
    fun replacementWidthAndTypographyChangesUseExplicitFullRebuildsWithoutReplay() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val observer = DynamicCountingObserver()
        val initial = dynamicTransition(
            dynamicInitialState(),
            "A longer original paragraph with emoji 👍🏽 and wrapping text.",
            revision = 1,
        )
        val replacement = dynamicTransition(initial, "替换后的短文本。", revision = 2)
        val state = mutableStateOf(initial)
        val width = mutableStateOf(300.dp)
        val style = mutableStateOf(TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp))

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(width.value)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = AndroidDynamicLayoutTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = style.value,
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        val initialRebuilds = observer.maxFullLayoutRebuilds.get()

        composeRule.runOnIdle { state.value = replacement }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText("替换后的短文本。", useUnmergedTree = true)
            .assertTextEquals("替换后的短文本。")
        assertTrue(observer.maxFullLayoutRebuilds.get() > initialRebuilds)
        composeRule.runOnIdle {
            assertTrue(!ledger.hasActiveAnimations(time.get()))
        }

        val replacementRebuilds = observer.maxFullLayoutRebuilds.get()
        composeRule.runOnIdle {
            width.value = 210.dp
            style.value = TextStyle(
                color = Color.Black,
                fontSize = 19.sp,
                lineHeight = 28.sp,
                textDirection = TextDirection.ContentOrRtl,
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(observer.maxFullLayoutRebuilds.get() > replacementRebuilds)
        composeRule.onNodeWithText("替换后的短文本。", useUnmergedTree = true)
            .assertTextEquals("替换后的短文本。")
    }

    @Test
    fun staticPixelsMatchComposeVisualReference() {
        val time = AtomicLong(600)
        val text = "Compose visual baseline 中文 👋🏽 e\u0301\nSecond line and punctuation."
        val state = mutableStateOf(dynamicTransition(dynamicInitialState(), text, revision = 1))
        val ledger = RevealLedger()
        val backend = mutableStateOf<TextRevealBackend>(DrawPhaseTextRevealBackend)
        val observer = DynamicVisualObserver()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                Modifier
                    .width(300.dp)
                    .background(Color.White)
                    .testTag(DYNAMIC_VISUAL_TAG),
            ) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = backend.value,
                    timeSource = RevealTimeSource(time::get),
                    motionSpec = MarkdownMotionSpec(enabled = false),
                    textStyle = TextStyle(color = Color.Black, fontSize = 18.sp, lineHeight = 26.sp),
                    observer = observer,
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        val composeReference = composeRule.onNodeWithTag(DYNAMIC_VISUAL_TAG).captureToImage()

        composeRule.runOnIdle {
            state.value = state.value.copy(sessionId = "dynamic-layout-visual-candidate")
            backend.value = AndroidDynamicLayoutTextRevealBackend
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val dynamic = composeRule.onNodeWithTag(DYNAMIC_VISUAL_TAG).captureToImage()

        val difference = dynamicPixelDifference(composeReference, dynamic)
        val composeLayout = requireNotNull(observer.composeLayout.get())
        val dynamicLayout = requireNotNull(observer.dynamicLayout.get())
        val layoutEvidence =
            "Compose(lines=${composeLayout.lineCount}, size=${composeLayout.size}, " +
                "firstBaseline=${composeLayout.firstBaseline}, lastBaseline=${composeLayout.lastBaseline}); " +
                "lastBottom=${composeLayout.getLineBottom(composeLayout.lineCount - 1)}, " +
                "lastAscent=${composeLayout.getLineTop(composeLayout.lineCount - 1) - composeLayout.lastBaseline}, " +
                "lastDescent=${composeLayout.getLineBottom(composeLayout.lineCount - 1) - composeLayout.lastBaseline}); " +
                "Dynamic(lines=${dynamicLayout.lineCount}, " +
                "size=${dynamicLayout.layoutWidthPx}x${dynamicLayout.layoutHeightPx}, " +
                "firstBaseline=${dynamicLayout.firstBaselinePx}, " +
                "lastBaseline=${dynamicLayout.lastBaselinePx}, " +
                "lastBottom=${dynamicLayout.lastLineBottomPx}, " +
                "lastAscent=${dynamicLayout.lastLineAscentPx}, " +
                "lastDescent=${dynamicLayout.lastLineDescentPx})"
        assertEquals(layoutEvidence, composeReference.width, dynamic.width)
        assertEquals(layoutEvidence, composeReference.height, dynamic.height)
        assertTrue(
            "DynamicLayout visual mismatch: max=${difference.maxChannelDifference}, " +
                "changed=${difference.changedPixels}",
            difference.maxChannelDifference <= 1 && difference.changedPixels == 0,
        )
    }

    @Test
    fun presentationGeometryChangesOnlyWhenMeasuredTextHeightChanges() {
        val time = AtomicLong(0)
        val initial = dynamicTransition(dynamicInitialState(), "Short", revision = 1)
        val sameLine = dynamicTransition(initial, "Short suffix", revision = 2)
        val wrapped = dynamicTransition(
            sameLine,
            "Short suffix " + "long wrapped content ".repeat(24),
            revision = 3,
        )
        val state = mutableStateOf(initial)
        val geometryEvents = AtomicInteger()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(300.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealBackend = AndroidDynamicLayoutTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    motionSpec = MarkdownMotionSpec.None,
                    textStyle = TextStyle(color = Color.Black, fontSize = 16.sp, lineHeight = 23.sp),
                    onPresentationEvent = { event ->
                        if (event is MarkdownPresentationEvent.LayoutSizeChanged) {
                            geometryEvents.incrementAndGet()
                        }
                    },
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        geometryEvents.set(0)

        composeRule.runOnIdle { state.value = sameLine }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(0, geometryEvents.get())

        composeRule.runOnIdle { state.value = wrapped }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(geometryEvents.get() > 0)
    }

    @Test
    fun revealPixelsMatchLegacyReferenceAtEverySwiftCheckpoint() {
        val time = AtomicLong(0)
        val initialText = "Stable prefix."
        val finalText = initialText +
            " English words, 中文标点，emoji 👋🏽, e\u0301, العربية RTL.\n" +
            "LongWordWithoutSoftBreak0123456789 and another line."
        val initial = dynamicTransition(dynamicInitialState(), initialText, revision = 1)
        val appended = dynamicTransition(initial, finalText, revision = 2)
        val state = mutableStateOf(initial)
        val legacyLedger = RevealLedger()
        val dynamicLedger = RevealLedger()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Column {
                Box(
                    Modifier
                        .width(300.dp)
                        .background(Color.White)
                        .testTag(DYNAMIC_LEGACY_FRAME_TAG),
                ) {
                    StreamingMarkdownDocument(
                        state = state.value,
                        revealLedger = legacyLedger,
                        revealBackend = DrawPhaseTextRevealBackend,
                        timeSource = RevealTimeSource(time::get),
                        textStyle = TextStyle(
                            color = Color.Black,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                            textDirection = TextDirection.ContentOrLtr,
                        ),
                    )
                }
                Box(
                    Modifier
                        .width(300.dp)
                        .background(Color.White)
                        .testTag(DYNAMIC_CANDIDATE_FRAME_TAG),
                ) {
                    StreamingMarkdownDocument(
                        state = state.value,
                        revealLedger = dynamicLedger,
                        revealBackend = AndroidDynamicLayoutTextRevealBackend,
                        timeSource = RevealTimeSource(time::get),
                        textStyle = TextStyle(
                            color = Color.Black,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                            textDirection = TextDirection.ContentOrLtr,
                        ),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        listOf(600L, 650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            time.set(checkpoint)
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            val legacy = composeRule.onNodeWithTag(DYNAMIC_LEGACY_FRAME_TAG).captureToImage()
            val dynamic = composeRule.onNodeWithTag(DYNAMIC_CANDIDATE_FRAME_TAG).captureToImage()
            val difference = dynamicPixelDifference(legacy, dynamic)
            assertEquals("checkpoint=$checkpoint", legacy.width, dynamic.width)
            assertEquals("checkpoint=$checkpoint", legacy.height, dynamic.height)
            val message = "checkpoint=$checkpoint max=${difference.maxChannelDifference} " +
                "changed=${difference.changedPixels} samples=${difference.samples}"
            when {
                checkpoint == 600L || checkpoint == 1_200L -> {
                    assertEquals(message, 0, difference.changedPixels)
                    assertEquals(message, 0, difference.maxChannelDifference)
                }

                Build.VERSION.SDK_INT == 26 -> assertTrue(
                    message,
                    difference.maxChannelDifference <= 4 && difference.changedPixels <= 16,
                )

                else -> assertTrue(
                    message,
                    difference.maxChannelDifference <= 1 && difference.changedPixels == 0,
                )
            }
        }
    }

    @Test
    fun resetReleasesLargeMutableBufferWithinFiveMegabytes() {
        val time = AtomicLong(0)
        val observer = DynamicCountingObserver()
        val prewarm = dynamicTransition(
            MarkdownDocumentState.initial("prewarm-session"),
            "Prewarm DynamicLayout.",
            revision = 1,
        )
        val state = mutableStateOf(prewarm)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(300.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealBackend = AndroidDynamicLayoutTextRevealBackend,
                    timeSource = RevealTimeSource(time::get),
                    motionSpec = MarkdownMotionSpec.None,
                    observer = observer,
                    textStyle = TextStyle(color = Color.Black, fontSize = 16.sp, lineHeight = 23.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            state.value = MarkdownDocumentState.initial("post-prewarm-session")
        }
        composeRule.mainClock.advanceTimeByFrame()
        forceManagedCollection()
        val baselineBytes = usedManagedHeapBytes()

        val longText = buildString(50_000) {
            while (length < 50_000) append("Long exact text buffer 中文 emoji 👋🏽. ")
        }.take(50_000)
        val largeState = dynamicTransition(
            MarkdownDocumentState.initial("large-session"),
            longText,
            revision = 1,
        )
        composeRule.runOnIdle { state.value = largeState }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            state.value = MarkdownDocumentState.initial("post-large-session")
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        forceManagedCollection()

        val retainedBytes = (usedManagedHeapBytes() - baselineBytes).coerceAtLeast(0L)
        assertTrue("retained=$retainedBytes bytes", retainedBytes <= 5L * 1024L * 1024L)
        assertTrue(observer.releaseCount.get() >= 2)
    }

    private class DynamicCountingObserver : TextRenderObserver {
        val compositions = AtomicInteger()
        val layouts = AtomicInteger()
        val draws = AtomicInteger()
        val maxTextDrawPasses = AtomicInteger()
        val maxFullLayoutRebuilds = AtomicInteger()
        val maxIncrementalReflows = AtomicInteger()
        val maxRevealSpanStructureChanges = AtomicInteger()
        val releaseCount = AtomicInteger()

        override fun onComposition() {
            compositions.incrementAndGet()
        }

        override fun onLayout() {
            layouts.incrementAndGet()
        }

        override fun onDraw(drawTextPasses: Int) {
            draws.incrementAndGet()
            maxTextDrawPasses.getAndUpdate { maxOf(it, drawTextPasses) }
        }

        override fun onDiagnosticSample(sample: TextRenderDiagnosticSample) {
            maxFullLayoutRebuilds.getAndUpdate { maxOf(it, sample.fullLayoutRebuilds) }
            maxIncrementalReflows.getAndUpdate { maxOf(it, sample.incrementalReflows) }
            maxRevealSpanStructureChanges.getAndUpdate {
                maxOf(it, sample.revealSpanStructureChanges)
            }
            if (sample.event == TextRenderDiagnosticEvent.Release) releaseCount.incrementAndGet()
        }
    }

    private class DynamicVisualObserver : TextRenderObserver {
        val composeLayout = AtomicReference<TextLayoutResult?>()
        val dynamicLayout = AtomicReference<TextRenderDiagnosticSample?>()

        override fun onComposeTextLayout(result: TextLayoutResult) {
            composeLayout.set(result)
        }

        override fun onDiagnosticSample(sample: TextRenderDiagnosticSample) {
            if (
                sample.backend == TextRenderBackendId.DynamicLayout &&
                sample.event == TextRenderDiagnosticEvent.Layout
            ) {
                dynamicLayout.set(sample)
            }
        }
    }

    private companion object {
        const val DYNAMIC_VISUAL_TAG = "dynamic-layout-visual-capture"
        const val DYNAMIC_LEGACY_FRAME_TAG = "dynamic-layout-legacy-frame"
        const val DYNAMIC_CANDIDATE_FRAME_TAG = "dynamic-layout-candidate-frame"
    }
}

private fun forceManagedCollection() {
    repeat(3) {
        Runtime.getRuntime().gc()
        System.runFinalization()
    }
}

private fun usedManagedHeapBytes(): Long = Runtime.getRuntime().run { totalMemory() - freeMemory() }

private fun dynamicPixelDifference(first: ImageBitmap, second: ImageBitmap): DynamicPixelDifference {
    if (first.width != second.width || first.height != second.height) {
        return DynamicPixelDifference(255, Int.MAX_VALUE, emptyList())
    }
    val firstPixels = IntArray(first.width * first.height)
    val secondPixels = IntArray(second.width * second.height)
    first.asAndroidBitmap().getPixels(firstPixels, 0, first.width, 0, 0, first.width, first.height)
    second.asAndroidBitmap().getPixels(secondPixels, 0, second.width, 0, 0, second.width, second.height)
    var maxChannelDifference = 0
    var changedPixels = 0
    val samples = mutableListOf<String>()
    firstPixels.indices.forEach { index ->
        val left = firstPixels[index]
        val right = secondPixels[index]
        val difference = maxOf(
            kotlin.math.abs(android.graphics.Color.red(left) - android.graphics.Color.red(right)),
            kotlin.math.abs(android.graphics.Color.green(left) - android.graphics.Color.green(right)),
            kotlin.math.abs(android.graphics.Color.blue(left) - android.graphics.Color.blue(right)),
            kotlin.math.abs(android.graphics.Color.alpha(left) - android.graphics.Color.alpha(right)),
        )
        if (difference > 1) {
            changedPixels += 1
            if (samples.size < 8) {
                val x = index % first.width
                val y = index / first.width
                samples += "($x,$y):${Integer.toHexString(left)}->${Integer.toHexString(right)}"
            }
        }
        maxChannelDifference = maxOf(maxChannelDifference, difference)
    }
    return DynamicPixelDifference(maxChannelDifference, changedPixels, samples)
}

private data class DynamicPixelDifference(
    val maxChannelDifference: Int,
    val changedPixels: Int,
    val samples: List<String>,
)

private fun dynamicInitialState() = MarkdownDocumentState(
    sessionId = "dynamic-layout-session",
    revision = 0,
    documentRevision = 0,
    source = "",
    document = MarkdownDocument.Empty,
    diff = null,
    motionPlan = MotionPlan.empty(0),
    phase = StreamingSessionPhase.Idle,
)

private fun dynamicTransition(
    previous: MarkdownDocumentState,
    text: String,
    revision: Long,
): MarkdownDocumentState {
    val parsed = MarkdownDocument.of(
        blocks = listOf(
            ParagraphBlock(
                id = BlockId("dynamic-layout-paragraph"),
                sourceRange = SourceRange(0, text.length),
                content = InlineContent.plain(text),
            ),
        ),
        sourceLength = text.length,
    )
    val diff = DocumentDiffer().diff(previous.document, parsed)
    return previous.copy(
        revision = revision,
        documentRevision = revision,
        source = text,
        document = diff.document,
        diff = diff,
        motionPlan = MotionPlanner().plan(revision, diff),
        phase = StreamingSessionPhase.Streaming,
    )
}
