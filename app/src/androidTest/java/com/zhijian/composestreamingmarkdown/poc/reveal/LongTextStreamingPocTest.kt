package com.zhijian.composestreamingmarkdown.poc.reveal

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LongTextStreamingPocTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun generationCanPauseResumeCompleteAndResetWithoutLosingContent() {
        val source = buildString {
            repeat(8) { index ->
                append("第${index + 1}段会持续追加文本，并验证暂停之后不会偷偷消费新的片段。")
                append('\n')
            }
        }
        val chunks = PocLongTextChunker.chunk(
            text = source,
            locale = Locale.SIMPLIFIED_CHINESE,
            targetUtf16Length = 12
        )
        val tickSource = ManualTickSource()
        setLongTextContent(
            source = source,
            targetChunkLength = 12,
            tickSource = tickSource
        )

        composeRule.onNodeWithText("等待开始").assertExists()
        composeRule.onNodeWithTag(LONG_STREAM_PRIMARY_ACTION_TAG).performClick()
        composeRule.onNodeWithText("正在生成").assertExists()

        tickSource.tick()
        awaitRenderedText(chunks.first())
        composeRule.onNodeWithTag(LONG_STREAM_PRIMARY_ACTION_TAG).performClick()
        composeRule.onNodeWithText("已暂停").assertExists()

        composeRule.mainClock.advanceTimeBy(1_000L, ignoreFrameDuration = true)
        composeRule.onNodeWithTag(LONG_STREAM_TEXT_TAG, useUnmergedTree = true)
            .assertTextEquals(chunks.first())

        composeRule.onNodeWithTag(LONG_STREAM_PRIMARY_ACTION_TAG).performClick()
        chunks.drop(1).forEachIndexed { index, chunk ->
            tickSource.tick()
            awaitRenderedText(chunks.take(index + 2).joinToString(separator = ""))
        }

        awaitRenderedText(source)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("已完成").assertExists()
            }.isSuccess
        }

        composeRule.onNodeWithTag(LONG_STREAM_RESET_TAG).performClick()
        composeRule.onNodeWithText("等待开始").assertExists()
        composeRule.onNodeWithTag(LONG_STREAM_TEXT_TAG, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule.onNodeWithText("点击“开始生成”查看长文本持续追加效果。").assertExists()
    }

    @Test
    fun manualReadingSuspendsFollowCountsNewChunksAndCanJumpBackToLatest() {
        val source = POC_LONG_TEXT_SOURCE
        val chunks = PocLongTextChunker.chunk(
            text = source,
            locale = Locale.SIMPLIFIED_CHINESE,
            targetUtf16Length = 64
        )
        val tickSource = ManualTickSource()
        setLongTextContent(
            source = source,
            targetChunkLength = 64,
            tickSource = tickSource
        )
        composeRule.onNodeWithTag(LONG_STREAM_PRIMARY_ACTION_TAG).performClick()

        val initialChunkCount = minOf(8, chunks.size - 3)
        repeat(initialChunkCount) { tickSource.tick() }
        val initialText = chunks.take(initialChunkCount).joinToString(separator = "")
        awaitRenderedText(initialText)
        saveEvidence(
            composeRule.onNodeWithTag(LONG_STREAM_EVIDENCE_ROOT_TAG).captureToImage(),
            "generating-controls.png"
        )

        composeRule.onNodeWithTag(LONG_STREAM_VIEWPORT_TAG).performScrollTo()
        composeRule.onNodeWithTag(LONG_STREAM_VIEWPORT_TAG).performTouchInput {
            swipeDown()
        }
        composeRule.waitUntil(timeoutMillis = 2_000L) {
            runCatching {
                composeRule.onNodeWithTag(LONG_STREAM_JUMP_TO_LATEST_TAG).assertExists()
            }.isSuccess
        }

        repeat(3) { tickSource.tick() }
        val textAfterNewChunks = chunks.take(initialChunkCount + 3).joinToString(separator = "")
        awaitRenderedText(textAfterNewChunks)
        composeRule.onNodeWithText("回到最新 · +3 片段").assertExists()
        composeRule.onNodeWithTag(LONG_STREAM_JUMP_TO_LATEST_TAG)
            .performScrollTo()
            .assertIsDisplayed()
        saveEvidence(
            composeRule.onNodeWithTag(LONG_STREAM_VIEWPORT_TAG).captureToImage(),
            "reading-paused.png"
        )

        composeRule.onNodeWithTag(LONG_STREAM_JUMP_TO_LATEST_TAG)
            .performClick()
        composeRule.waitUntil(timeoutMillis = 2_000L) {
            runCatching {
                composeRule.onNodeWithTag(LONG_STREAM_JUMP_TO_LATEST_TAG).assertDoesNotExist()
            }.isSuccess
        }
        composeRule.onNodeWithTag(LONG_STREAM_RESET_TAG).performScrollTo().performClick()
    }

    private fun setLongTextContent(
        source: String,
        targetChunkLength: Int,
        tickSource: PocStreamingTickSource
    ) {
        composeRule.setContent {
            MaterialTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .testTag(LONG_STREAM_EVIDENCE_ROOT_TAG)
                ) {
                    LongTextStreamingPoc(
                        sourceText = source,
                        locale = Locale.SIMPLIFIED_CHINESE,
                        targetChunkLength = targetChunkLength,
                        initialSpeed = PocStreamingSpeed.FAST,
                        tickSource = tickSource
                    )
                }
            }
        }
    }

    private fun awaitRenderedText(expected: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithTag(LONG_STREAM_TEXT_TAG, useUnmergedTree = true)
                    .assertTextEquals(expected)
            }.isSuccess
        }
    }

    private fun saveEvidence(image: ImageBitmap, fileName: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = requireNotNull(context.getExternalFilesDir(null))
        val directory = File(root, EVIDENCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs())
        FileOutputStream(File(directory, fileName)).use { output ->
            assertTrue(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }

    private class ManualTickSource : PocStreamingTickSource {
        private val ticks = Channel<Unit>(capacity = Channel.UNLIMITED)

        override suspend fun awaitNext(intervalMillis: Long) {
            ticks.receive()
        }

        fun tick() {
            check(ticks.trySend(Unit).isSuccess)
        }
    }

    private companion object {
        const val LONG_STREAM_EVIDENCE_ROOT_TAG = "long-stream-evidence-root"
        const val EVIDENCE_DIRECTORY = "long-stream-poc"
    }
}
