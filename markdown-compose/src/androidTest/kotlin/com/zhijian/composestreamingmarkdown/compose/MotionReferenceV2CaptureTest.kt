package com.zhijian.composestreamingmarkdown.compose

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in device capture for the immutable DrawPhase Motion Reference v2.
 *
 * The host capture script supplies `motionReferenceV2=true`; routine connected suites skip this
 * test so they do not create evidence that lacks a host source/APK identity manifest.
 */
@RunWith(AndroidJUnit4::class)
class MotionReferenceV2CaptureTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun captureFullFidelityTextAppendAtSwiftCheckpoints() {
        assumeTrue(MotionReferenceV2Artifacts.isEnabled)
        val time = AtomicLong(0L)
        val initialText = "Stable prefix remains fully visible."
        // Exactly 48 grapheme clusters in the appended payload (ASCII by design so the count is
        // invariant across platform segmenters). Whitespace still exercises Swift word grouping.
        val suffix = " One two three four five six seven eight nine 10"
        check(suffix.length == 48) { "Reference suffix must remain exactly 48 graphemes" }
        val initial = transition(initialState(), paragraphDocument(initialText), revision = 1)
        val appended = transition(
            initial,
            paragraphDocument(initialText + suffix),
            revision = 2,
        )
        val state = mutableStateOf(initial)
        val checkpoints = listOf(0L, 50L, 100L, 250L, 500L, 600L)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                Modifier
                    .width(320.dp)
                    .background(Color.White)
                    .testTag(CaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealBackend = DrawPhaseTextRevealBackend,
                    motionSpec = MarkdownMotionSpec(
                        performancePolicy = RevealPerformancePolicy(
                            mode = RevealPerformanceMode.FullFidelity,
                        ),
                    ),
                    timeSource = RevealTimeSource(time::get),
                    textStyle = TextStyle(
                        color = Color.Black,
                        fontSize = 18.sp,
                        lineHeight = 26.sp,
                    ),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()

        val frames = checkpoints.map { elapsed ->
            time.set(600L + elapsed)
            composeRule.mainClock.advanceTimeByFrame()
            captureFrame(Scenario, elapsed, CaptureTag)
        }
        assertArgbDifferent(frames.first(), frames.last())
        MotionReferenceV2Artifacts.writeScenario(
            scenario = Scenario,
            checkpointsMillis = checkpoints,
            parameters = linkedMapOf(
                "referenceBackend" to "DrawPhase",
                "performanceMode" to "FullFidelity",
                "updateProtocol" to "ReplaceSnapshot",
                "graphemesPerUpdate" to "48",
                "cadenceMillis" to "200",
                "revealDurationMillis" to "500",
                "staggerWindowMillis" to "100",
                "canvasWidthDp" to "320",
                "fontSizeSp" to "18",
                "lineHeightSp" to "26",
                "theme" to "light",
            ),
        )
    }

    @Test
    fun captureImageResourceTransitionAtReferenceCheckpoints() {
        assumeTrue(MotionReferenceV2Artifacts.isEnabled)
        val time = AtomicLong(0L)
        val requests = AtomicInteger()
        val callback = AtomicReference<((MarkdownImageLoadState) -> Unit)?>(null)
        val image = ImageBlock(
            id = BlockId("motion-reference-image"),
            sourceRange = SourceRange(0, 32),
            image = MarkdownImage(
                destination = "https://images.example.com/reference.png",
                altText = "reference image",
            ),
        )
        val state = insertedState(
            sessionId = "motion-reference-image-session",
            document = MarkdownDocument.of(listOf(image), sourceLength = 32),
        )
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                LaunchedEffect(request.requestId) {
                    requests.incrementAndGet()
                    callback.set(onStateChanged)
                }
                Box(modifier.background(Color.Green))
            }

            override fun cancel(requestId: MarkdownResourceRequestId) = Unit
        }
        var motionSpec by mutableStateOf(MarkdownMotionSpec())

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                Modifier
                    .width(160.dp)
                    .background(Color.White)
                    .testTag(ImageCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    motionSpec = motionSpec,
                    resourceRenderers = MarkdownResourceRenderers(
                        imageLoader = loader,
                        imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                            setOf("images.example.com"),
                        ),
                        imageGeometryPolicy = MarkdownImageGeometryPolicy.StableFrame(),
                    ),
                    theme = MarkdownTheme(
                        imagePlaceholderBackground = Color.Black,
                        resourceCornerRadius = 0.dp,
                    ),
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        time.set(600L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            assertEquals(1, requests.get())
            callback.get()?.invoke(
                MarkdownImageLoadState.Success(
                    aspectRatio = 16f / 9f,
                    decodedWidthPx = 4_096,
                    decodedHeightPx = 2_304,
                ),
            ) ?: error("Image callback was not installed")
        }
        // Accept the resource, commit final geometry, then release the image transition's one
        // frame start barrier. This captured frame is the 0 ms visual state.
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        val start = captureFrame(ImageScenario, 0L, ImageCaptureTag)
        composeRule.mainClock.advanceTimeBy(80L, ignoreFrameDuration = true)
        val midpoint = captureFrame(ImageScenario, 80L, ImageCaptureTag)
        composeRule.mainClock.advanceTimeBy(80L, ignoreFrameDuration = true)
        val completed = captureFrame(ImageScenario, 160L, ImageCaptureTag)
        assertArgbDifferent(start, midpoint)
        assertArgbDifferent(midpoint, completed)

        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec.None }
        composeRule.mainClock.advanceTimeByFrame()
        val settled = composeRule.onNodeWithTag(ImageCaptureTag).captureToImage()
        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec() }
        composeRule.mainClock.advanceTimeByFrame()
        assertArgbEqual(settled, composeRule.onNodeWithTag(ImageCaptureTag).captureToImage())
        composeRule.runOnIdle { assertEquals(1, requests.get()) }
        MotionReferenceV2Artifacts.writeScenario(
            scenario = ImageScenario,
            checkpointsMillis = listOf(0L, 80L, 160L),
            parameters = mapOf(
                "blockEnterDurationMillis" to "500",
                "resourceDurationMillis" to "160",
                "resourceEasing" to "ProductEaseOut",
                "geometryPolicy" to "StableFrame(16/9)",
                "theme" to "light",
            ),
        )
    }

    @Test
    fun captureMathResourceTransitionAtReferenceCheckpoints() {
        assumeTrue(MotionReferenceV2Artifacts.isEnabled)
        val time = AtomicLong(0L)
        val requests = AtomicInteger()
        val result = CompletableDeferred<MathRenderResult>()
        val math = MathBlock(
            id = BlockId("motion-reference-math"),
            sourceRange = SourceRange(0, 12),
            expressionSourceRange = SourceRange(2, 10),
            latex = "MMMMMMMM",
            delimiter = MarkdownMathDelimiter.DollarBlock,
        )
        val state = insertedState(
            sessionId = "motion-reference-math-session",
            document = MarkdownDocument.of(listOf(math), sourceLength = 12),
        )
        val renderer = object : MarkdownMathRenderer {
            override suspend fun render(request: MathRenderRequest): MathRenderResult {
                requests.incrementAndGet()
                return result.await()
            }

            override fun cancel(requestId: MarkdownResourceRequestId) = Unit
        }
        var motionSpec by mutableStateOf(MarkdownMotionSpec())

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                Modifier
                    .width(160.dp)
                    .background(Color.White)
                    .testTag(MathCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    motionSpec = motionSpec,
                    resourceRenderers = MarkdownResourceRenderers(mathRenderer = renderer),
                    textStyle = TextStyle(
                        color = Color.Black,
                        background = Color.Black,
                        fontSize = 24.sp,
                    ),
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        time.set(600L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            assertEquals(1, requests.get())
            result.complete(
                MathRenderResult.Success(
                    MathRenderArtifact(
                        image = solidImageBitmap(96, 40, AndroidColor.GREEN),
                        widthPx = 96,
                        heightPx = 40,
                        baselinePx = 30f,
                        accessibilityText = math.latex,
                    ),
                ),
            )
        }
        // Math commits geometry first and intentionally has two frame barriers before fade-through.
        repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
        val start = captureFrame(MathScenario, 0L, MathCaptureTag)
        composeRule.mainClock.advanceTimeBy(60L, ignoreFrameDuration = true)
        val midpoint = captureFrame(MathScenario, 60L, MathCaptureTag)
        composeRule.mainClock.advanceTimeBy(60L, ignoreFrameDuration = true)
        val completed = captureFrame(MathScenario, 120L, MathCaptureTag)
        assertArgbDifferent(start, midpoint)
        assertArgbDifferent(midpoint, completed)

        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec.None }
        composeRule.mainClock.advanceTimeByFrame()
        val settled = composeRule.onNodeWithTag(MathCaptureTag).captureToImage()
        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec() }
        composeRule.mainClock.advanceTimeByFrame()
        assertArgbEqual(settled, composeRule.onNodeWithTag(MathCaptureTag).captureToImage())
        composeRule.runOnIdle { assertEquals(1, requests.get()) }
        MotionReferenceV2Artifacts.writeScenario(
            scenario = MathScenario,
            checkpointsMillis = listOf(0L, 60L, 120L),
            parameters = mapOf(
                "blockEnterDurationMillis" to "500",
                "resourceDurationMillis" to "120",
                "resourceEasing" to "ProductEaseOut",
                "fadeThroughSwitch" to "0.35",
                "theme" to "light",
            ),
        )
    }

    @Test
    fun captureHighlightTransitionAndPolicyReenableDoesNotReplayIt() {
        assumeTrue(MotionReferenceV2Artifacts.isEnabled)
        val time = AtomicLong(0L)
        val requests = AtomicInteger()
        val result = CompletableDeferred<List<CodeHighlightSpan>>()
        val code = CodeBlock(
            id = BlockId("motion-reference-highlight"),
            sourceRange = SourceRange(0, 19),
            codeSourceRange = SourceRange(0, 16),
            code = "val answer = 42",
            language = "kotlin",
        )
        val state = insertedState(
            sessionId = "motion-reference-highlight-session",
            document = MarkdownDocument.of(listOf(code), sourceLength = 19),
        )
        val highlighter = CodeHighlighterFactory { _, _ ->
            CodeHighlighterSession {
                requests.incrementAndGet()
                result.await()
            }
        }
        var motionSpec by mutableStateOf(
            MarkdownMotionSpec(
                codeHighlightSettle = CodeHighlightSettleMotionSpec(
                    idleDelayMillis = 0L,
                    durationMillis = 120,
                ),
            ),
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                Modifier
                    .width(260.dp)
                    .background(Color.White)
                    .testTag(HighlightCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    motionSpec = motionSpec,
                    codeHighlighterFactory = highlighter,
                    theme = MarkdownTheme(
                        codeBlockBackground = Color.White,
                        codeBlockContentColor = Color.Black,
                        codeBlockCornerRadius = 0.dp,
                    ),
                    textStyle = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        time.set(600L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            assertEquals(1, requests.get())
            result.complete(
                listOf(
                    CodeHighlightSpan(
                        range = RenderedRange(0, 3),
                        color = Color.Green,
                        isBold = true,
                    ),
                ),
            )
        }
        // Drain the highlighter completion and recomposition without advancing the virtual frame
        // clock. The transition installs its target at progress=0 before awaiting its first frame.
        // Supplying exactly that first frame establishes Animatable's start timestamp while its
        // play time is still zero; subsequent 60 ms advances are therefore measured from it.
        composeRule.runOnIdle { assertEquals(1, requests.get()) }
        composeRule.mainClock.advanceTimeByFrame()
        val start = captureFrame(HighlightScenario, 0L, HighlightCaptureTag)
        composeRule.mainClock.advanceTimeBy(60L, ignoreFrameDuration = true)
        val midpoint = captureFrame(HighlightScenario, 60L, HighlightCaptureTag)
        composeRule.mainClock.advanceTimeBy(60L, ignoreFrameDuration = true)
        val completed = captureFrame(HighlightScenario, 120L, HighlightCaptureTag)
        assertArgbDifferent(start, midpoint)
        assertArgbDifferent(midpoint, completed)

        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec.None }
        composeRule.mainClock.advanceTimeByFrame()
        val settled = composeRule.onNodeWithTag(HighlightCaptureTag).captureToImage()
        composeRule.runOnIdle {
            motionSpec = MarkdownMotionSpec(
                codeHighlightSettle = CodeHighlightSettleMotionSpec(
                    idleDelayMillis = 0L,
                    durationMillis = 120,
                ),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertArgbEqual(settled, composeRule.onNodeWithTag(HighlightCaptureTag).captureToImage())
        composeRule.runOnIdle { assertEquals(1, requests.get()) }
        MotionReferenceV2Artifacts.writeScenario(
            scenario = HighlightScenario,
            checkpointsMillis = listOf(0L, 60L, 120L),
            parameters = mapOf(
                "idleDelayMillis" to "0",
                "transitionDurationMillis" to "120",
                "transitionEasing" to "ProductEaseOut",
                "theme" to "light",
            ),
        )
    }

    private fun captureFrame(
        scenario: String,
        checkpointMillis: Long,
        tag: String,
    ): ImageBitmap {
        val image = composeRule.onNodeWithTag(tag).captureToImage()
        MotionReferenceV2Artifacts.writeFrame(
            scenario = scenario,
            checkpointMillis = checkpointMillis,
            image = image,
        )
        return image
    }

    private fun assertArgbEqual(expected: ImageBitmap, actual: ImageBitmap) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        val expectedPixels = IntArray(expected.width * expected.height)
        val actualPixels = IntArray(actual.width * actual.height)
        expected.asAndroidBitmap().getPixels(
            expectedPixels,
            0,
            expected.width,
            0,
            0,
            expected.width,
            expected.height,
        )
        actual.asAndroidBitmap().getPixels(
            actualPixels,
            0,
            actual.width,
            0,
            0,
            actual.width,
            actual.height,
        )
        var changedPixels = 0
        var maximumChannelDifference = 0
        expectedPixels.indices.forEach { index ->
            val expectedPixel = expectedPixels[index]
            val actualPixel = actualPixels[index]
            if (expectedPixel != actualPixel) changedPixels += 1
            maximumChannelDifference = maxOf(
                maximumChannelDifference,
                kotlin.math.abs(AndroidColor.alpha(expectedPixel) - AndroidColor.alpha(actualPixel)),
                kotlin.math.abs(AndroidColor.red(expectedPixel) - AndroidColor.red(actualPixel)),
                kotlin.math.abs(AndroidColor.green(expectedPixel) - AndroidColor.green(actualPixel)),
                kotlin.math.abs(AndroidColor.blue(expectedPixel) - AndroidColor.blue(actualPixel)),
            )
        }
        assertEquals(
            "Frames differ: changedPixels=$changedPixels, maximumChannelDifference=$maximumChannelDifference",
            0,
            changedPixels,
        )
    }

    private fun assertArgbDifferent(first: ImageBitmap, second: ImageBitmap) {
        assertEquals(first.width, second.width)
        assertEquals(first.height, second.height)
        val firstPixels = IntArray(first.width * first.height)
        val secondPixels = IntArray(second.width * second.height)
        first.asAndroidBitmap().getPixels(
            firstPixels,
            0,
            first.width,
            0,
            0,
            first.width,
            first.height,
        )
        second.asAndroidBitmap().getPixels(
            secondPixels,
            0,
            second.width,
            0,
            0,
            second.width,
            second.height,
        )
        assertTrue("Expected checkpoint frames to differ", !firstPixels.contentEquals(secondPixels))
    }

    private fun solidImageBitmap(width: Int, height: Int, color: Int): ImageBitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }.asImageBitmap()

    private fun initialState() = MarkdownDocumentState(
        sessionId = "motion-reference-v2",
        revision = 0,
        documentRevision = 0,
        source = "",
        document = MarkdownDocument.Empty,
        diff = null,
        motionPlan = MotionPlan.empty(0),
        phase = StreamingSessionPhase.Idle,
    )

    private fun insertedState(
        sessionId: String,
        document: MarkdownDocument,
    ): MarkdownDocumentState {
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        return MarkdownDocumentState(
            sessionId = sessionId,
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(document.sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Streaming,
        )
    }

    private fun transition(
        previous: MarkdownDocumentState,
        document: MarkdownDocument,
        revision: Long,
    ): MarkdownDocumentState {
        val diff = DocumentDiffer().diff(previous.document, document)
        return previous.copy(
            revision = revision,
            documentRevision = revision,
            source = document.blocks.joinToString("\n\n") { it.renderedText },
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(revision, diff),
            phase = StreamingSessionPhase.Streaming,
        )
    }

    private fun paragraphDocument(text: String): MarkdownDocument = MarkdownDocument.of(
        blocks = listOf(
            ParagraphBlock(
                id = BlockId("motion-reference-paragraph"),
                sourceRange = SourceRange(0, text.length),
                content = InlineContent.plain(text),
            ),
        ),
        sourceLength = text.length,
    )

    private companion object {
        const val Scenario = "text-append-full-fidelity"
        const val CaptureTag = "motion-reference-v2-capture"
        const val ImageScenario = "image-resource"
        const val ImageCaptureTag = "motion-reference-v2-image"
        const val MathScenario = "math-resource"
        const val MathCaptureTag = "motion-reference-v2-math"
        const val HighlightScenario = "highlight-resource"
        const val HighlightCaptureTag = "motion-reference-v2-highlight"
    }
}
