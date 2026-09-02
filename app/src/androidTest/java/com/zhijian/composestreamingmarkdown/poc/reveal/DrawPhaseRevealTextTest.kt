package com.zhijian.composestreamingmarkdown.poc.reveal

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrawPhaseRevealTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun controlledProgress_keepsFinalSemanticsAndLayoutWhileOnlyDrawingAgain() {
        val prefix = "Stable prefix remains fully visible."
        val finalText = "$prefix New words fade by localized group, including spaces."
        val plan = PocRevealPlanner.plan(prefix, finalText, locale = Locale.US)
        val playTime = mutableFloatStateOf(0f)
        val counters = PocRenderCounters()
        val layoutResult = AtomicReference<TextLayoutResult>()

        composeRule.setContent {
            Box(
                modifier = Modifier
                    .width(320.dp)
                    .background(Color.White)
                    .testTag(CAPTURE_TAG)
            ) {
                DrawPhaseRevealText(
                    plan = plan,
                    playTimeMillis = { playTime.floatValue },
                    modifier = Modifier
                        .width(320.dp)
                        .testTag(RENDERER_TAG),
                    style = TEST_TEXT_STYLE,
                    counters = counters,
                    onTextLayout = layoutResult::set
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RENDERER_TAG, useUnmergedTree = true)
            .assertTextEquals(finalText)
        composeRule.onAllNodesWithText(finalText, useUnmergedTree = true)
            .assertCountEquals(1)

        val images = linkedMapOf<Int, ImageBitmap>()
        val checkpoints = listOf(0, 50, 100, 250, 500, 600)
        val zeroImage = composeRule.onNodeWithTag(CAPTURE_TAG).captureToImage()
        images[0] = zeroImage
        saveEvidenceImage(zeroImage, 0)
        composeRule.waitForIdle()

        val baselineCounters = counters.snapshot()
        val baselineLayout = layoutResult.get().evidence()

        checkpoints.drop(1).forEach { checkpoint ->
            composeRule.runOnIdle {
                playTime.floatValue = checkpoint.toFloat()
            }
            composeRule.waitForIdle()

            val image = composeRule.onNodeWithTag(CAPTURE_TAG).captureToImage()
            images[checkpoint] = image
            saveEvidenceImage(image, checkpoint)

            assertEquals(baselineLayout, layoutResult.get().evidence())
            assertEquals(images.getValue(0).width, image.width)
            assertEquals(images.getValue(0).height, image.height)
        }

        val finalCounters = counters.snapshot()
        assertEquals(baselineCounters.compositionCount, finalCounters.compositionCount)
        assertEquals(baselineCounters.layoutCount, finalCounters.layoutCount)
        assertTrue(finalCounters.drawCount > baselineCounters.drawCount)

        val darkness = checkpoints.map { images.getValue(it).darkness() }
        darkness.zipWithNext().forEach { (before, after) ->
            assertTrue("Expected reveal darkness to be monotonic: $darkness", after >= before)
        }
        assertTrue(darkness[1] > darkness[0])
        assertTrue(darkness[2] > darkness[1])
        assertTrue(darkness[3] > darkness[2])
        assertTrue(darkness[4] > darkness[3])
        assertTrue(darkness[5] > darkness[4])

        val prefixBounds = layoutResult.get()
            .getPathForRange(0, prefix.length)
            .getBounds()
        checkpoints.drop(1).forEach { checkpoint ->
            val difference = images.getValue(0).meanRgbDifference(
                other = images.getValue(checkpoint),
                left = floor(prefixBounds.left).toInt(),
                top = floor(prefixBounds.top).toInt(),
                right = ceil(prefixBounds.right).toInt(),
                bottom = ceil(prefixBounds.bottom).toInt()
            )
            assertTrue(
                "Stable prefix changed at ${checkpoint}ms; mean RGB difference=$difference",
                difference <= 0.5
            )
        }
    }

    @Test
    fun animationDisabled_hasTheSamePixelsAtZeroAndFinalTime() {
        val text = "Animation disabled shows the complete final text immediately."
        val plan = PocRevealPlanner.plan(
            previousText = "Animation disabled",
            currentText = text,
            animationEnabled = false,
            locale = Locale.US
        )
        val playTime = mutableFloatStateOf(0f)

        composeRule.setContent {
            Box(
                modifier = Modifier
                    .width(320.dp)
                    .background(Color.White)
                    .testTag(CAPTURE_TAG)
            ) {
                DrawPhaseRevealText(
                    plan = plan,
                    playTimeMillis = { playTime.floatValue },
                    modifier = Modifier
                        .width(320.dp)
                        .testTag(RENDERER_TAG),
                    style = TEST_TEXT_STYLE
                )
            }
        }

        val zeroImage = composeRule.onNodeWithTag(CAPTURE_TAG).captureToImage()
        composeRule.runOnIdle {
            playTime.floatValue = 600f
        }
        val finalImage = composeRule.onNodeWithTag(CAPTURE_TAG).captureToImage()

        assertEquals(PocRevealMode.NONE, plan.mode)
        assertEquals(zeroImage.argbPixels().toList(), finalImage.argbPixels().toList())
        composeRule.onNodeWithTag(RENDERER_TAG, useUnmergedTree = true)
            .assertTextEquals(text)
    }

    @Test
    fun unicodeCjkEmojiCombiningRtlAndMultilineRangesRenderWithoutFailure() {
        val samples = listOf(
            UnicodeSample("旧文本", "旧文本，新增内容逐步出现。", Locale.SIMPLIFIED_CHINESE),
            UnicodeSample("Emoji 👋🏽", "Emoji 👋🏽 and 🚀 fade safely!", Locale.US),
            UnicodeSample("Café", "Café and e\u0301 stay intact.", Locale.US),
            UnicodeSample("النص ثابت", "النص ثابت والمحتوى الجديد يظهر تدريجياً.", Locale.forLanguageTag("ar")),
            UnicodeSample("First line\nSecond line", "First line\nSecond line keeps its final wrapping.", Locale.US)
        )
        val sampleIndex = mutableIntStateOf(0)
        val playTime = mutableFloatStateOf(0f)

        composeRule.setContent {
            val sample = samples[sampleIndex.intValue]
            val plan = remember(sample) {
                PocRevealPlanner.plan(sample.previous, sample.current, locale = sample.locale)
            }
            Box(
                modifier = Modifier
                    .width(280.dp)
                    .background(Color.White)
                    .testTag(CAPTURE_TAG)
            ) {
                DrawPhaseRevealText(
                    plan = plan,
                    playTimeMillis = { playTime.floatValue },
                    modifier = Modifier
                        .width(280.dp)
                        .testTag(RENDERER_TAG),
                    style = TEST_TEXT_STYLE.copy(textDirection = TextDirection.ContentOrRtl)
                )
            }
        }

        samples.forEachIndexed { index, sample ->
            composeRule.runOnIdle {
                sampleIndex.intValue = index
                playTime.floatValue = 0f
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(RENDERER_TAG, useUnmergedTree = true)
                .assertTextEquals(sample.current)
            val zeroDarkness = composeRule.onNodeWithTag(CAPTURE_TAG).captureToImage().darkness()

            composeRule.runOnIdle {
                playTime.floatValue = 600f
            }
            composeRule.waitForIdle()
            val finalDarkness = composeRule.onNodeWithTag(CAPTURE_TAG).captureToImage().darkness()
            assertTrue("Expected new Unicode content to become visible", finalDarkness > zeroDarkness)
        }
    }

    @Test
    fun automaticPlayback_isDrivenByTheComposeTestClock() {
        val text = "Clock controlled reveal"
        val plan = PocRevealPlanner.plan(null, text, locale = Locale.US)
        lateinit var playbackState: PocRevealPlaybackState

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            playbackState = remember { PocRevealPlaybackState(initialPlayTimeMillis = 0f) }
            LaunchedEffect(Unit) {
                playbackState.play()
            }
            DrawPhaseRevealText(
                plan = plan,
                playTimeMillis = { playbackState.playTimeMillis },
                modifier = Modifier
                    .width(240.dp)
                    .testTag(RENDERER_TAG),
                style = TEST_TEXT_STYLE
            )
        }

        composeRule.mainClock.advanceTimeByFrame()
        val checkpoints = listOf(0L, 50L, 100L, 250L, 500L, 600L)
        var previousCheckpoint = 0L
        val sampledTimes = mutableListOf<Float>()

        checkpoints.forEach { checkpoint ->
            composeRule.mainClock.advanceTimeBy(
                milliseconds = checkpoint - previousCheckpoint,
                ignoreFrameDuration = true
            )
            composeRule.runOnIdle {
                sampledTimes += playbackState.playTimeMillis
            }
            previousCheckpoint = checkpoint
        }

        sampledTimes.zipWithNext().forEach { (before, after) ->
            assertTrue("Playback time must be monotonic: $sampledTimes", after >= before)
        }
        assertEquals(0f, sampledTimes.first(), 0.5f)
        assertTrue(
            "The deadline sample must be within one frame of completion: $sampledTimes",
            sampledTimes.last() in 584f..600f
        )

        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            assertEquals(600f, playbackState.playTimeMillis, 0.5f)
        }
    }

    private fun saveEvidenceImage(image: ImageBitmap, checkpoint: Int) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = requireNotNull(context.getExternalFilesDir(null))
        val directory = File(root, EVIDENCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs())
        FileOutputStream(File(directory, "append-${checkpoint.toString().padStart(3, '0')}ms.png")).use {
            check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun TextLayoutResult.evidence(): LayoutEvidence = LayoutEvidence(
        width = size.width,
        height = size.height,
        lineCount = lineCount
    )

    private fun ImageBitmap.darkness(): Long = argbPixels().sumOf { color ->
        (255 - AndroidColor.red(color)).toLong() +
            (255 - AndroidColor.green(color)).toLong() +
            (255 - AndroidColor.blue(color)).toLong()
    }

    private fun ImageBitmap.argbPixels(): IntArray {
        val pixels = IntArray(width * height)
        asAndroidBitmap().getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels
    }

    private fun ImageBitmap.meanRgbDifference(
        other: ImageBitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Double {
        assertEquals(width, other.width)
        assertEquals(height, other.height)
        val firstPixels = argbPixels()
        val secondPixels = other.argbPixels()
        val safeLeft = left.coerceIn(0, width)
        val safeTop = top.coerceIn(0, height)
        val safeRight = right.coerceIn(safeLeft, width)
        val safeBottom = bottom.coerceIn(safeTop, height)
        var totalDifference = 0L
        var channelCount = 0L

        for (y in safeTop until safeBottom) {
            for (x in safeLeft until safeRight) {
                val first = firstPixels[y * width + x]
                val second = secondPixels[y * width + x]
                totalDifference += abs(AndroidColor.red(first) - AndroidColor.red(second))
                totalDifference += abs(AndroidColor.green(first) - AndroidColor.green(second))
                totalDifference += abs(AndroidColor.blue(first) - AndroidColor.blue(second))
                channelCount += 3
            }
        }
        return if (channelCount == 0L) 0.0 else totalDifference.toDouble() / channelCount
    }

    private data class LayoutEvidence(
        val width: Int,
        val height: Int,
        val lineCount: Int
    )

    private data class UnicodeSample(
        val previous: String,
        val current: String,
        val locale: Locale
    )

    private companion object {
        const val CAPTURE_TAG = "reveal-capture"
        const val RENDERER_TAG = "reveal-renderer"
        const val EVIDENCE_DIRECTORY = "reveal-poc"

        val TEST_TEXT_STYLE = TextStyle(
            color = Color.Black,
            fontSize = 18.sp,
            lineHeight = 24.sp
        )
    }
}
