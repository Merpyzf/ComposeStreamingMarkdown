package com.zhijian.composestreamingmarkdown.compose

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownMotionRuntimeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun codeChromeConsumesTheSameBlockEnterTimelineAsItsBody() {
        val time = AtomicLong(0L)
        val block = CodeBlock(
            id = BlockId("motion-code"),
            sourceRange = SourceRange(0, 18),
            codeSourceRange = SourceRange(0, 15),
            code = "val answer = 42",
            language = "kotlin",
        )
        val state = insertedState(
            sessionId = "motion-code-session",
            document = MarkdownDocument.of(listOf(block), sourceLength = 18),
        )
        val theme = MarkdownTheme(
            codeBlockBackground = Color.Black,
            codeBlockContentColor = Color.White,
            codeBlockCornerRadius = 0.dp,
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .width(240.dp)
                    .background(Color.White)
                    .testTag(CodeCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    theme = theme,
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }

        composeRule.mainClock.advanceTimeByFrame()
        val initial = capturePixel(CodeCaptureTag, x = 1, y = 1)

        time.set(250L)
        composeRule.mainClock.advanceTimeByFrame()
        val midpoint = capturePixel(CodeCaptureTag, x = 1, y = 1)

        time.set(500L)
        composeRule.mainClock.advanceTimeByFrame()
        val completed = capturePixel(CodeCaptureTag, x = 1, y = 1)

        assertRgbNear(initial, expected = 255, tolerance = 1)
        assertRgbNear(midpoint, expected = 128, tolerance = 3)
        assertRgbNear(completed, expected = 0, tolerance = 1)
    }

    @Test
    fun imageBlockEnterAndResourceCrossfadeStayIndependentAndNoneSettlesWithoutReload() {
        val time = AtomicLong(0L)
        val imageRequests = AtomicInteger()
        val imageCancels = AtomicInteger()
        val imageCallback = AtomicReference<((MarkdownImageLoadState) -> Unit)?>(null)
        val image = ImageBlock(
            id = BlockId("motion-image"),
            sourceRange = SourceRange(0, 42),
            image = MarkdownImage(
                destination = "https://images.example.com/motion.png",
                altText = "motion image",
            ),
        )
        val state = insertedState(
            sessionId = "motion-image-session",
            document = MarkdownDocument.of(listOf(image), sourceLength = 42),
        )
        val imageLoader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                LaunchedEffect(request.requestId) {
                    imageRequests.incrementAndGet()
                    imageCallback.set(onStateChanged)
                }
                Box(modifier.background(Color.Green))
            }

            override fun cancel(requestId: MarkdownResourceRequestId) {
                imageCancels.incrementAndGet()
            }
        }
        val resources = MarkdownResourceRenderers(
            imageLoader = imageLoader,
            imagePolicy = MarkdownImagePolicy.HttpsAllowlist(setOf("images.example.com")),
        )
        val theme = MarkdownTheme(
            imagePlaceholderBackground = Color.Black,
            resourceCornerRadius = 0.dp,
        )
        var motionSpec by mutableStateOf(MarkdownMotionSpec())

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .width(160.dp)
                    .background(Color.White)
                    .testTag(ImageCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    motionSpec = motionSpec,
                    theme = theme,
                    resourceRenderers = resources,
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle {
            assertEquals(1, imageRequests.get())
            assertTrue(imageCallback.get() != null)
        }

        val beforeResource = capturePixel(ImageCaptureTag, x = SampleX, y = SampleY)
        assertRgbNear(beforeResource, expected = 255, tolerance = 1)

        time.set(250L)
        composeRule.mainClock.advanceTimeByFrame()
        val blockMidpoint = capturePixel(ImageCaptureTag, x = SampleX, y = SampleY)
        assertRgbNear(blockMidpoint, expected = 128, tolerance = 4)

        composeRule.runOnIdle {
            imageCallback.get()?.invoke(
                MarkdownImageLoadState.Success(
                    aspectRatio = 16f / 9f,
                    decodedWidthPx = 4_096,
                    decodedHeightPx = 4_096,
                ),
            )
        }
        val resourceMidpoint = advanceUntilPartialGreen(ImageCaptureTag)
        assertChannelNear(AndroidColor.red(resourceMidpoint), expected = 128, tolerance = 5)
        assertChannelNear(AndroidColor.blue(resourceMidpoint), expected = 128, tolerance = 5)

        // The root reaches its final layout/alpha independently while the 160 ms image transition
        // is still active.
        time.set(500L)
        composeRule.mainClock.advanceTimeByFrame()
        val blockCompleteResourceActive = capturePixel(ImageCaptureTag, SampleX, SampleY)
        assertChannelNear(AndroidColor.red(blockCompleteResourceActive), expected = 0, tolerance = 3)
        assertChannelNear(AndroidColor.blue(blockCompleteResourceActive), expected = 0, tolerance = 3)
        assertTrue(AndroidColor.green(blockCompleteResourceActive) in 1..254)

        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec.None }
        composeRule.mainClock.advanceTimeByFrame()
        assertSolidGreen(capturePixel(ImageCaptureTag, SampleX, SampleY))

        composeRule.runOnIdle { motionSpec = MarkdownMotionSpec() }
        composeRule.mainClock.advanceTimeByFrame()
        assertSolidGreen(capturePixel(ImageCaptureTag, SampleX, SampleY))
        composeRule.runOnIdle {
            assertEquals(1, imageRequests.get())
            assertEquals(0, imageCancels.get())
        }
    }

    @Test
    fun imagePresentationDoesNotLeakAcrossSessionsWithTheSameBlockIdentity() {
        val requests = AtomicInteger()
        val callback = AtomicReference<((MarkdownImageLoadState) -> Unit)?>(null)
        val image = ImageBlock(
            id = BlockId("shared-motion-image"),
            sourceRange = SourceRange(0, 42),
            image = MarkdownImage(
                destination = "https://images.example.com/shared.png",
                altText = "shared image",
            ),
        )
        val document = MarkdownDocument.of(listOf(image), sourceLength = 42)
        var state by mutableStateOf(insertedState("image-session-a", document))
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

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                Modifier
                    .width(160.dp)
                    .background(Color.White)
                    .testTag(SessionImageCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    motionSpec = MarkdownMotionSpec.None,
                    resourceRenderers = MarkdownResourceRenderers(
                        imageLoader = loader,
                        imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                            setOf("images.example.com"),
                        ),
                        imageGeometryPolicy = MarkdownImageGeometryPolicy.StableFrame(),
                    ),
                    theme = MarkdownTheme(resourceCornerRadius = 0.dp),
                )
            }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle {
            assertEquals(1, requests.get())
            callback.get()?.invoke(successfulImageState())
        }
        repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
        assertSolidGreen(capturePixel(SessionImageCaptureTag, SampleX, SampleY))

        composeRule.runOnIdle { state = insertedState("image-session-b", document) }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle {
            assertEquals(2, requests.get())
            callback.get()?.invoke(successfulImageState())
        }
        repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
        assertSolidGreen(capturePixel(SessionImageCaptureTag, SampleX, SampleY))
    }

    @Test
    fun blockMathEnterAndFadeThroughStayIndependentAndSelectionSettlesWithoutRerender() {
        val time = AtomicLong(0L)
        val mathRequests = AtomicInteger()
        val mathCancels = AtomicInteger()
        val mathResult = CompletableDeferred<MathRenderResult>()
        val selectionState = MarkdownTextSelectionState()
        val math = MathBlock(
            id = BlockId("motion-math"),
            sourceRange = SourceRange(0, 12),
            expressionSourceRange = SourceRange(2, 10),
            latex = "MMMMMMMM",
            delimiter = MarkdownMathDelimiter.DollarBlock,
        )
        val state = insertedState(
            sessionId = "motion-math-session",
            document = MarkdownDocument.of(listOf(math), sourceLength = 12),
        )
        val mathRenderer = object : MarkdownMathRenderer {
            override suspend fun render(request: MathRenderRequest): MathRenderResult {
                mathRequests.incrementAndGet()
                return mathResult.await()
            }

            override fun cancel(requestId: MarkdownResourceRequestId) {
                mathCancels.incrementAndGet()
            }
        }
        val resources = MarkdownResourceRenderers(
            mathRenderer = mathRenderer,
        )
        val fallbackStyle = TextStyle(
            color = Color.Black,
            background = Color.Black,
            fontSize = 24.sp,
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .width(160.dp)
                    .background(Color.White)
                    .testTag(MathCaptureTag),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    textStyle = fallbackStyle,
                    resourceRenderers = resources,
                    textSelectionState = selectionState,
                    timeSource = RevealTimeSource(time::get),
                )
            }
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle { assertEquals(1, mathRequests.get()) }

        assertRgbNear(
            capturePixel(MathCaptureTag, SampleX, SampleY),
            expected = 255,
            tolerance = 1,
        )
        time.set(250L)
        composeRule.mainClock.advanceTimeByFrame()
        assertRgbNear(
            capturePixel(MathCaptureTag, SampleX, SampleY),
            expected = 128,
            tolerance = 5,
        )
        time.set(500L)
        composeRule.mainClock.advanceTimeByFrame()
        assertRgbNear(
            capturePixel(MathCaptureTag, SampleX, SampleY),
            expected = 0,
            tolerance = 2,
        )

        composeRule.runOnIdle {
            mathResult.complete(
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
        advanceUntilPartialGreen(MathCaptureTag)

        composeRule.runOnIdle {
            selectionState.onRegionSelectionChanged(
                regionKey = "motion-math-selection",
                selectedText = "M",
            )
            assertTrue(selectionState.isSelectionActive)
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertSolidGreen(capturePixel(MathCaptureTag, SampleX, SampleY))

        composeRule.runOnIdle { selectionState.clearSelection() }
        composeRule.mainClock.advanceTimeByFrame()
        assertSolidGreen(capturePixel(MathCaptureTag, SampleX, SampleY))
        composeRule.runOnIdle {
            assertEquals(1, mathRequests.get())
            assertEquals(0, mathCancels.get())
        }
    }

    private fun capturePixel(tag: String, x: Int, y: Int): Int =
        composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap().getPixel(x, y)

    private fun assertRgbNear(pixel: Int, expected: Int, tolerance: Int) {
        listOf(
            AndroidColor.red(pixel),
            AndroidColor.green(pixel),
            AndroidColor.blue(pixel),
        ).forEach { channel ->
            assertTrue(
                "expected channel=$expected±$tolerance but was $channel (pixel=$pixel)",
                kotlin.math.abs(channel - expected) <= tolerance,
            )
        }
    }

    private fun advanceUntilPartialGreen(tag: String, maxFrames: Int = 8): Int {
        val observed = ArrayList<String>(maxFrames)
        repeat(maxFrames) {
            composeRule.mainClock.advanceTimeByFrame()
            val pixel = capturePixel(tag, SampleX, SampleY)
            val red = AndroidColor.red(pixel)
            val green = AndroidColor.green(pixel)
            val blue = AndroidColor.blue(pixel)
            observed += "$red/$green/$blue"
            val isNotSettledGreen = green < 250 || red > 3 || blue > 3
            if (green > red + 8 && green > blue + 8 && isNotSettledGreen) return pixel
        }
        throw AssertionError(
            "$tag did not expose an intermediate resource-alpha frame; observed=$observed",
        )
    }

    private fun assertSolidGreen(pixel: Int) {
        assertChannelNear(AndroidColor.red(pixel), expected = 0, tolerance = 2)
        assertChannelNear(AndroidColor.green(pixel), expected = 255, tolerance = 2)
        assertChannelNear(AndroidColor.blue(pixel), expected = 0, tolerance = 2)
    }

    private fun assertChannelNear(actual: Int, expected: Int, tolerance: Int) {
        assertTrue(
            "expected channel=$expected±$tolerance but was $actual",
            kotlin.math.abs(actual - expected) <= tolerance,
        )
    }

    private fun solidImageBitmap(width: Int, height: Int, color: Int): ImageBitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }.asImageBitmap()

    private fun successfulImageState() = MarkdownImageLoadState.Success(
        aspectRatio = 16f / 9f,
        decodedWidthPx = 4_096,
        decodedHeightPx = 2_304,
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

    private companion object {
        const val CodeCaptureTag = "motion-code-capture"
        const val ImageCaptureTag = "motion-image-capture"
        const val SessionImageCaptureTag = "motion-session-image-capture"
        const val MathCaptureTag = "motion-math-capture"
        const val SampleX = 8
        const val SampleY = 8
    }
}
