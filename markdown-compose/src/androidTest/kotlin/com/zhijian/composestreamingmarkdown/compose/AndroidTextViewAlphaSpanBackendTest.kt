package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidTextViewAlphaSpanBackendTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun alphaFramesKeepFinalSemanticsAndOneTextDrawWithoutRelayout() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val observer = CountingObserver()
        val initial = textViewTransition(textViewInitialState(), textViewDocument("Stable prefix"), 1)
        val appended = textViewTransition(
            initial,
            textViewDocument("Stable prefix and newly revealed words."),
            2,
        )
        val state = mutableStateOf(initial)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.width(300.dp)) {
                StreamingMarkdownDocument(
                    state = state.value,
                    revealLedger = ledger,
                    revealBackend = AndroidTextViewAlphaSpanBackend,
                    timeSource = RevealTimeSource(time::get),
                    observer = observer,
                    textStyle = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle { state.value = appended }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText(
            "Stable prefix and newly revealed words.",
            useUnmergedTree = true,
        ).assertTextEquals("Stable prefix and newly revealed words.")

        val baseline = observer.snapshot()
        listOf(650L, 700L, 850L, 1_100L, 1_200L).forEach { checkpoint ->
            time.set(checkpoint)
            composeRule.mainClock.advanceTimeByFrame()
        }
        val final = observer.snapshot()

        assertEquals(baseline.compositions, final.compositions)
        assertEquals(baseline.layouts, final.layouts)
        assertTrue(final.draws > baseline.draws)
        assertEquals(1, final.maxDrawTextPasses)
    }

    @Test
    fun replacementAndShorteningReplaceTheEditableBufferWithoutRevealReplay() {
        val time = AtomicLong(0)
        val ledger = RevealLedger()
        val initial = textViewTransition(
            textViewInitialState(),
            textViewDocument("A longer original paragraph with emoji 👍🏽."),
            1,
        )
        val replacement = textViewTransition(initial, textViewDocument("替换后的短文本。"), 2)
        val state = mutableStateOf(initial)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state.value,
                revealLedger = ledger,
                revealBackend = AndroidTextViewAlphaSpanBackend,
                timeSource = RevealTimeSource(time::get),
                textStyle = TextStyle(fontSize = 18.sp),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        time.set(600)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle { state.value = replacement }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithText("替换后的短文本。", useUnmergedTree = true)
            .assertTextEquals("替换后的短文本。")
        composeRule.runOnIdle {
            assertTrue(!ledger.hasActiveAnimations(time.get()))
        }
    }

    private class CountingObserver : TextRenderObserver {
        private val compositions = AtomicInteger()
        private val layouts = AtomicInteger()
        private val draws = AtomicInteger()
        private val maxDrawTextPasses = AtomicInteger()

        override fun onComposition() {
            compositions.incrementAndGet()
        }

        override fun onLayout() {
            layouts.incrementAndGet()
        }

        override fun onDraw(drawTextPasses: Int) {
            draws.incrementAndGet()
            maxDrawTextPasses.getAndUpdate { previous -> maxOf(previous, drawTextPasses) }
        }

        fun snapshot() = Counts(
            compositions = compositions.get(),
            layouts = layouts.get(),
            draws = draws.get(),
            maxDrawTextPasses = maxDrawTextPasses.get(),
        )
    }

    private data class Counts(
        val compositions: Int,
        val layouts: Int,
        val draws: Int,
        val maxDrawTextPasses: Int,
    )
}

private fun textViewInitialState() = MarkdownDocumentState(
    sessionId = "text-view-session",
    revision = 0,
    documentRevision = 0,
    source = "",
    document = MarkdownDocument.Empty,
    diff = null,
    motionPlan = MotionPlan.empty(0),
    phase = StreamingSessionPhase.Idle,
)

private fun textViewTransition(
    previous: MarkdownDocumentState,
    parsed: MarkdownDocument,
    revision: Long,
): MarkdownDocumentState {
    val diff = DocumentDiffer().diff(previous.document, parsed)
    return previous.copy(
        revision = revision,
        documentRevision = revision,
        source = parsed.blocks.single().renderedText,
        document = diff.document,
        diff = diff,
        motionPlan = MotionPlanner().plan(revision, diff),
        phase = StreamingSessionPhase.Streaming,
    )
}

private fun textViewDocument(text: String): MarkdownDocument = MarkdownDocument.of(
    blocks = listOf(
        ParagraphBlock(
            id = BlockId("text-view-paragraph"),
            sourceRange = SourceRange(0, text.length),
            content = InlineContent.plain(text),
        ),
    ),
    sourceLength = text.length,
)
