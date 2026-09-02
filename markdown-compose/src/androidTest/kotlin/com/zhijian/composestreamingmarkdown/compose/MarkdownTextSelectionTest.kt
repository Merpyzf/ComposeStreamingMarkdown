package com.zhijian.composestreamingmarkdown.compose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownPlainTextSerializer
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.system.measureNanoTime

@RunWith(AndroidJUnit4::class)
class MarkdownTextSelectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun longPressFreezesPresentedRevisionAndClearPublishesOnlyLatest() {
        val initial = documentState("selectable stream", revision = 1)
        val latest = documentState("selectable stream latest", revision = 2, previous = initial)
        val current = mutableStateOf(initial)
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = current.value,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }

        composeRule.onNodeWithText("selectable stream").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }
        composeRule.runOnIdle {
            assertEquals(1L, selectionState.frozenDocumentRevision)
            current.value = latest
        }

        composeRule.onNodeWithText("selectable stream").assertExists()
        composeRule.onNodeWithText("selectable stream latest").assertDoesNotExist()

        composeRule.runOnIdle { selectionState.clearSelection() }
        composeRule.waitUntil(timeoutMillis = 3_000) { !selectionState.isSelectionActive }
        composeRule.onNodeWithText("selectable stream latest").assertExists()
        composeRule.runOnIdle {
            assertFalse(selectionState.isSelectionActive)
            assertTrue(selectionState.frozenDocumentRevision == null)
        }
    }

    @Test
    fun lazySelectionLongPressCopiesTheTouchedWord() {
        val state = documentState("TARGET trailing", revision = 1)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var clipboard: ClipboardManager
        instrumentation.runOnMainSync {
            clipboard = instrumentation.targetContext
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("reset", ""))
        }
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }

        composeRule.onNodeWithText("TARGET trailing").performTouchInput {
            longClick(position = Offset(x = 20f, y = center.y))
        }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }
        UiDevice.getInstance(instrumentation).pressKeyCode(
            KeyEvent.KEYCODE_C,
            KeyEvent.META_CTRL_ON,
        )
        composeRule.waitUntil(timeoutMillis = 3_000) {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.coerceToText(instrumentation.targetContext)
                ?.toString() == "TARGET"
        }
    }

    @Test
    fun adjacentPlainTextBlocksShareOneContinuousNativeSelectionRegion() {
        val state = adjacentTextDocumentState()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var clipboard: ClipboardManager
        instrumentation.runOnMainSync {
            clipboard = instrumentation.targetContext
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("reset", ""))
        }
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }

        composeRule.onNodeWithText("FIRST").performTouchInput {
            longClick(position = Offset(x = 20f, y = center.y))
        }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }
        val device = UiDevice.getInstance(instrumentation)
        composeRule.runOnIdle { selectionState.selectAllInActiveRegion() }
        device.pressKeyCode(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
        composeRule.waitUntil(timeoutMillis = 3_000) {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.coerceToText(instrumentation.targetContext)
                ?.toString()
                ?.let { copied ->
                    copied.indexOf("FIRST") < copied.indexOf("SECOND") &&
                        copied.indexOf("SECOND") < copied.indexOf("THIRD")
                } == true
        }
    }

    @Test
    fun tappingAnotherBlockClearsTheActiveSelectionWithoutStartingANewOne() {
        val state = independentSelectionRegionsState()
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }
        composeRule.onNodeWithText("FIRST area").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }

        composeRule.onNodeWithText("SECOND code").performTouchInput { click() }

        composeRule.waitUntil(timeoutMillis = 3_000) { !selectionState.isSelectionActive }
        composeRule.runOnIdle { assertFalse(selectionState.isSelectionActive) }
    }

    @Test
    fun tappingDocumentSpacingOutsideTheActiveRegionClearsSelection() {
        val state = independentSelectionRegionsState()
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                modifier = Modifier.testTag("selection-document"),
                motionSpec = MarkdownMotionSpec.None,
                theme = MarkdownTheme(blockSpacing = 48.dp),
                textSelectionState = selectionState,
            )
        }
        composeRule.onNodeWithText("FIRST area").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }

        val documentBounds = composeRule.onNodeWithTag("selection-document")
            .fetchSemanticsNode().boundsInRoot
        val firstBounds = composeRule.onNodeWithText("FIRST area")
            .fetchSemanticsNode().boundsInRoot
        val secondBounds = composeRule.onNodeWithText("SECOND code")
            .fetchSemanticsNode().boundsInRoot
        val gapCenterY = (firstBounds.bottom + secondBounds.top) / 2f
        assertTrue("Expected a tappable gap between selection regions", gapCenterY > firstBounds.bottom)

        composeRule.onNodeWithTag("selection-document").performTouchInput {
            click(
                position = Offset(
                    x = center.x,
                    y = gapCenterY - documentBounds.top,
                ),
            )
        }

        composeRule.waitUntil(timeoutMillis = 3_000) { !selectionState.isSelectionActive }
    }

    @Test
    fun tappingAnExcludedBlockClearsTheActiveSelection() {
        val source = "FIRST area\n\n![excluded image alt](https://example.com/image.png)"
        val state = multiBlockDocumentState(
            source = source,
            blocks = listOf(
                ParagraphBlock(
                    id = BlockId("excluded-first-region"),
                    sourceRange = SourceRange(0, 10),
                    content = InlineContent.plain("FIRST area", sourceStart = 0),
                ),
                ImageBlock(
                    id = BlockId("excluded-target"),
                    sourceRange = SourceRange(12, source.length),
                    image = MarkdownImage(
                        destination = "https://example.com/image.png",
                        altText = "excluded image alt",
                    ),
                ),
            ),
        )
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }
        composeRule.onNodeWithText("FIRST area").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }

        composeRule.onNodeWithText("excluded image alt").performTouchInput { click() }

        composeRule.waitUntil(timeoutMillis = 3_000) { !selectionState.isSelectionActive }
    }

    @Test
    fun longPressingAnotherBlockSwitchesSelectionInTheSameGesture() {
        val state = independentSelectionRegionsState()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var clipboard: ClipboardManager
        instrumentation.runOnMainSync {
            clipboard = instrumentation.targetContext
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("reset", ""))
        }
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }
        composeRule.onNodeWithText("FIRST area").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }

        composeRule.onNodeWithText("SECOND code").performTouchInput {
            longClick(position = Offset(x = 20f, y = center.y))
        }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            selectionState.isSelectionActive && selectionState.frozenDocumentRevision == 1L
        }
        UiDevice.getInstance(instrumentation).pressKeyCode(
            KeyEvent.KEYCODE_C,
            KeyEvent.META_CTRL_ON,
        )
        composeRule.waitUntil(timeoutMillis = 3_000) {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.coerceToText(instrumentation.targetContext)
                ?.toString() == "SECOND"
        }
    }

    @Test
    fun swipingAnotherBlockDoesNotClearTheActiveSelection() {
        val state = independentSelectionRegionsState()
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }

        composeRule.onNodeWithText("FIRST area").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }

        composeRule.onNodeWithText("SECOND code").performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertTrue(selectionState.isSelectionActive) }
    }

    @Test
    fun imageAndBlockMathFallbacksStayOutsideNativeSelection() {
        val sourceLength = 80
        val document = MarkdownDocument.of(
            listOf(
                ImageBlock(
                    id = BlockId("image"),
                    sourceRange = SourceRange(0, 30),
                    image = MarkdownImage(
                        destination = "https://example.com/image.png",
                        altText = "excluded image alt",
                    ),
                ),
                MathBlock(
                    id = BlockId("math"),
                    sourceRange = SourceRange(31, 45),
                    expressionSourceRange = SourceRange(33, 43),
                    latex = "excluded_math",
                    delimiter = MarkdownMathDelimiter.DollarBlock,
                ),
            ),
            sourceLength,
        )
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "excluded-selection-test",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlan.empty(1),
            phase = StreamingSessionPhase.Completed,
        )
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
            )
        }

        composeRule.onNodeWithText("excluded image alt").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertFalse(selectionState.isSelectionActive) }

        composeRule.onNodeWithText("excluded_math").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertFalse(selectionState.isSelectionActive) }
    }

    @Test
    fun asynchronousImageGeometryStaysFrozenUntilSelectionClears() {
        val paragraph = ParagraphBlock(
            id = BlockId("selection-anchor"),
            sourceRange = SourceRange(0, 24),
            content = InlineContent.plain("select while image loads"),
        )
        val image = ImageBlock(
            id = BlockId("deferred-image"),
            sourceRange = SourceRange(25, 64),
            image = MarkdownImage(
                destination = "https://images.example.com/deferred.png",
                altText = "deferred image",
            ),
        )
        val document = MarkdownDocument.of(listOf(paragraph, image), sourceLength = 64)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "resource-freeze-test",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(64),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlan.empty(1),
            phase = StreamingSessionPhase.Completed,
        )
        val emittedState = mutableStateOf<MarkdownImageLoadState>(MarkdownImageLoadState.Loading)
        val documentHeight = AtomicInteger()
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                val current = emittedState.value
                LaunchedEffect(current) { onStateChanged(current) }
                Box(modifier)
            }
        }
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                modifier = Modifier.onSizeChanged { size -> documentHeight.set(size.height) },
                motionSpec = MarkdownMotionSpec.None,
                textSelectionState = selectionState,
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                ),
            )
        }
        composeRule.waitUntil(timeoutMillis = 3_000) { documentHeight.get() > 0 }
        val placeholderHeight = documentHeight.get()

        composeRule.onNodeWithText("select while image loads").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }
        composeRule.runOnIdle {
            emittedState.value = MarkdownImageLoadState.Success(
                aspectRatio = 1f,
                decodedWidthPx = 2_000,
                decodedHeightPx = 2_000,
            )
        }
        composeRule.waitForIdle()
        assertEquals(placeholderHeight, documentHeight.get())

        composeRule.runOnIdle { selectionState.clearSelection() }
        composeRule.waitUntil(timeoutMillis = 3_000) { documentHeight.get() > placeholderHeight }
        assertFalse(selectionState.isSelectionActive)
    }

    @Test
    fun linkLongPressStartsSelectionWhileShortClickStillDispatchesOnce() {
        val link = MarkdownLink("https://example.com/selection")
        val paragraph = ParagraphBlock(
            id = BlockId("linked-paragraph"),
            sourceRange = SourceRange(0, 11),
            content = InlineContent.plain(
                text = "linked text",
                styles = InlineStyleSet(link = link),
            ),
        )
        val document = MarkdownDocument.of(listOf(paragraph), sourceLength = 11)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "link-selection-test",
            revision = 1,
            documentRevision = 1,
            source = "linked text",
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlan.empty(1),
            phase = StreamingSessionPhase.Completed,
        )
        val clickCount = AtomicInteger()
        val interactions = object : MarkdownInteractionHandler {
            override fun onLinkClick(link: MarkdownLink) {
                clickCount.incrementAndGet()
            }
        }
        lateinit var selectionState: MarkdownTextSelectionState

        composeRule.setContent {
            selectionState = rememberMarkdownTextSelectionState()
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                interactionHandler = interactions,
                textSelectionState = selectionState,
            )
        }

        composeRule.onNodeWithText("linked text").performTouchInput { longClick() }
        composeRule.waitUntil(timeoutMillis = 3_000) { selectionState.isSelectionActive }
        assertEquals(0, clickCount.get())

        composeRule.runOnIdle { selectionState.clearSelection() }
        composeRule.onNodeWithText("linked text").performFirstLinkClick()
        composeRule.runOnIdle { assertEquals(1, clickCount.get()) }
    }

    @Test
    fun fullTextSelectionCopiesTheExactSemanticSnapshotThroughTheSystem() {
        val expected = "First paragraph\n\n1. مرحبا 😀\n\tcell"
        val snapshot = MarkdownSelectionSnapshot(
            sessionId = "system-copy",
            documentRevision = 7,
            phase = StreamingSessionPhase.Completed,
            plainText = expected,
            markdownSource = "# source",
        )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var clipboard: ClipboardManager
        instrumentation.runOnMainSync {
            // API 26 constructs ClipboardManager with a Handler for the calling Looper.
            clipboard = instrumentation.targetContext
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("reset", ""))
        }

        composeRule.setContent {
            MarkdownFullTextSelectionContent(
                snapshot = snapshot,
                initialSelection = MarkdownInitialSelection.All,
            )
        }
        composeRule.waitForIdle()

        UiDevice.getInstance(instrumentation).pressKeyCode(
            KeyEvent.KEYCODE_C,
            KeyEvent.META_CTRL_ON,
        )
        composeRule.waitUntil(timeoutMillis = 3_000) {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.coerceToText(instrumentation.targetContext)
                ?.toString() == expected
        }

        assertEquals(
            expected,
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.coerceToText(instrumentation.targetContext)
                ?.toString(),
        )
    }

    @Test
    fun fiftyKSnapshotIsFastAndDebugFullSelectionLayoutCompletes() {
        val text = buildString(50_000) {
            while (length < 50_000) append("Compose 流式选择 مرحبا 😀 selection. ")
            setLength(50_000)
        }
        val document = MarkdownDocument.of(
            listOf(
                ParagraphBlock(
                    BlockId("fifty-k"),
                    SourceRange(0, text.length),
                    InlineContent.plain(text),
                ),
            ),
            text.length,
        )
        repeat(3) { MarkdownPlainTextSerializer.serialize(document) }
        val samplesMillis = List(20) {
            measureNanoTime { MarkdownPlainTextSerializer.serialize(document) } / 1_000_000f
        }.sorted()
        val p95Index = (ceil(samplesMillis.size * 0.95).toInt() - 1)
            .coerceIn(0, samplesMillis.lastIndex)
        val p95Millis = samplesMillis[p95Index]
        assertTrue("50K snapshot P95 was $p95Millis ms", p95Millis <= 50f)

        val snapshot = MarkdownSelectionSnapshot(
            sessionId = "fifty-k",
            documentRevision = 1,
            phase = StreamingSessionPhase.Completed,
            plainText = text,
            markdownSource = text,
        )
        val showContent = mutableStateOf(false)
        val startedAtNanos = AtomicLong(0)
        val firstLayoutNanos = AtomicLong(0)
        composeRule.setContent {
            if (showContent.value) {
                MarkdownFullTextSelectionContent(
                    snapshot = snapshot,
                    modifier = Modifier.onGloballyPositioned {
                        firstLayoutNanos.compareAndSet(0, System.nanoTime())
                    },
                    initialSelection = MarkdownInitialSelection.None,
                )
            }
        }
        composeRule.runOnIdle {
            startedAtNanos.set(System.nanoTime())
            showContent.value = true
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { firstLayoutNanos.get() > 0 }
        val firstLayoutMillis =
            (firstLayoutNanos.get() - startedAtNanos.get()) / 1_000_000f
        // Debug instrumentation carries Compose test and profiling overhead. The production
        // <=250ms gate is enforced by the CompilationMode.Full Macrobenchmark; this test keeps a
        // generous watchdog so regressions that hang or accidentally multiply layout still fail.
        assertTrue(
            "50K debug full-selection first layout was $firstLayoutMillis ms",
            firstLayoutMillis <= 1_000f,
        )
    }

    private fun documentState(
        text: String,
        revision: Long,
        previous: MarkdownDocumentState? = null,
    ): MarkdownDocumentState {
        val parsed = MarkdownDocument.of(
            listOf(
                ParagraphBlock(
                    id = BlockId("paragraph"),
                    sourceRange = SourceRange(0, text.length),
                    content = InlineContent.plain(text),
                ),
            ),
            text.length,
        )
        val previousDocument = previous?.document ?: MarkdownDocument.Empty
        val diff = DocumentDiffer().diff(previousDocument, parsed)
        return MarkdownDocumentState(
            sessionId = "selection-test",
            revision = revision,
            documentRevision = revision,
            source = text,
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlan.empty(revision),
            phase = StreamingSessionPhase.Streaming,
        )
    }

    private fun adjacentTextDocumentState(): MarkdownDocumentState {
        val source = "FIRST\n\nSECOND\n\nTHIRD"
        return multiBlockDocumentState(
            source = source,
            blocks = listOf(
                ParagraphBlock(
                    id = BlockId("first-paragraph"),
                    sourceRange = SourceRange(0, 5),
                    content = InlineContent.plain("FIRST", sourceStart = 0),
                ),
                HeadingBlock(
                    id = BlockId("second-heading"),
                    sourceRange = SourceRange(7, 13),
                    level = 2,
                    content = InlineContent.plain("SECOND", sourceStart = 7),
                ),
                ParagraphBlock(
                    id = BlockId("third-paragraph"),
                    sourceRange = SourceRange(15, 20),
                    content = InlineContent.plain("THIRD", sourceStart = 15),
                ),
            ),
        )
    }

    private fun independentSelectionRegionsState(): MarkdownDocumentState {
        val source = "FIRST area\n\nSECOND code"
        return multiBlockDocumentState(
            source = source,
            blocks = listOf(
                ParagraphBlock(
                    id = BlockId("first-region"),
                    sourceRange = SourceRange(0, 10),
                    content = InlineContent.plain("FIRST area", sourceStart = 0),
                ),
                CodeBlock(
                    id = BlockId("second-region"),
                    sourceRange = SourceRange(12, 23),
                    codeSourceRange = SourceRange(12, 23),
                    code = "SECOND code",
                    isFenced = false,
                ),
            ),
        )
    }

    private fun multiBlockDocumentState(
        source: String,
        blocks: List<MarkdownBlock>,
    ): MarkdownDocumentState {
        val document = MarkdownDocument.of(blocks, source.length)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        return MarkdownDocumentState(
            sessionId = "multi-block-selection-test",
            revision = 1,
            documentRevision = 1,
            source = source,
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlan.empty(1),
            phase = StreamingSessionPhase.Completed,
        )
    }
}
