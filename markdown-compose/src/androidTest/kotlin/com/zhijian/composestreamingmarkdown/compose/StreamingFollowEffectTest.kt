package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@RunWith(AndroidJUnit4::class)
class StreamingFollowEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun userOwnershipFreezesAnchorAndManualReturnToBottomRestoresFollowing() {
        val itemCount = mutableIntStateOf(30)
        lateinit var listState: LazyListState
        lateinit var controller: StreamingFollowController
        lateinit var adapter: ScrollViewportAdapter

        composeRule.setContent {
            listState = rememberLazyListState()
            controller = androidx.compose.runtime.remember { StreamingFollowController() }
            val endAnchor = rememberScrollEndAnchorState()
            adapter = rememberScrollViewportAdapter(listState, endAnchor)
            StreamingFollowEffect(controller, adapter)
            LaunchedEffect(Unit) { listState.scrollToItem(itemCount.intValue - 1) }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .height(300.dp)
                    .fillMaxWidth()
                    .streamingScrollViewport(endAnchor)
                    .testTag(VIEWPORT_TAG),
            ) {
                items(
                    items = List(itemCount.intValue) { it },
                    key = { it },
                ) { index ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .then(
                                if (index == itemCount.intValue - 1) {
                                    Modifier.streamingScrollEndAnchor(endAnchor)
                                } else {
                                    Modifier
                                },
                            )
                            .background(if (index % 2 == 0) Color.LightGray else Color.White),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { itemCount.intValue += 1 }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            controller.onContentChanged(1)
            controller.onContentGeometryChanged(1)
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == itemCount.intValue - 1 &&
                adapter.snapshot().distanceToEndPx <= 1f
        }

        composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { swipeDown() }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            controller.state.value is StreamingFollowState.PausedByUser
        }
        val anchorBeforeGrowth = composeRule.runOnIdle {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }

        composeRule.runOnIdle {
            itemCount.intValue += 3
            controller.onContentChanged(2)
        }
        composeRule.waitForIdle()
        val anchorAfterGrowth = composeRule.runOnIdle {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
        assertEquals(anchorBeforeGrowth, anchorAfterGrowth)
        assertTrue(controller.hasUnseenContent)

        repeat(8) {
            if (controller.state.value is StreamingFollowState.Following) return@repeat
            composeRule.onNodeWithTag(VIEWPORT_TAG).performTouchInput { swipeUp() }
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            controller.state.value is StreamingFollowState.Following
        }

        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            itemCount.intValue += 1
            controller.onContentChanged(3)
            controller.onContentGeometryChanged(3)
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == itemCount.intValue - 1 &&
                adapter.snapshot().distanceToEndPx <= 1f
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            controller.setEnabled(false, isAtEnd = true)
        }
    }

    @Test
    fun passiveFollowUsesSwiftMidpointAndCompletesSmallGrowthAt160ms() {
        lateinit var controller: StreamingFollowController
        val viewport = FakeViewportAdapter(viewportExtentPx = 1_000f)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            controller = androidx.compose.runtime.remember { StreamingFollowController() }
            StreamingFollowEffect(
                controller = controller,
                viewport = viewport,
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            viewport.growBy(40f)
            controller.onContentGeometryChanged(1)
        }

        // One frame launches the runner; the next establishes its absolute 0ms origin.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { assertEquals(0f, viewport.positionPx, 0.01f) }

        composeRule.mainClock.advanceTimeBy(80)
        composeRule.runOnIdle {
            val progress = viewport.positionPx / 40f
            assertTrue("Expected approximately half progress, was $progress", progress in 0.45f..0.55f)
        }

        composeRule.mainClock.advanceTimeBy(80)
        composeRule.runOnIdle {
            assertEquals(40f, viewport.positionPx, 1f)
            assertEquals(0f, viewport.distanceToEndPx, 1f)
            controller.setEnabled(false, isAtEnd = true)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun exactAnchorMeasuresGiantItemAndInvalidatesAfterLazyDisposal() {
        val contentVersion = mutableIntStateOf(0)
        lateinit var adapter: ScrollViewportAdapter
        lateinit var listState: LazyListState

        composeRule.setContent {
            listState = rememberLazyListState()
            val anchor = rememberScrollEndAnchorState()
            adapter = rememberScrollViewportAdapter(listState, anchor)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .height(300.dp)
                    .fillMaxWidth()
                    .streamingScrollViewport(anchor),
            ) {
                if (contentVersion.intValue == 0) {
                    item(key = "giant") {
                        Spacer(
                            Modifier
                                .fillMaxWidth()
                                .height(1_000.dp)
                                .streamingScrollEndAnchor(anchor),
                        )
                    }
                } else {
                    items(40, key = { "replacement-$it" }) {
                        Spacer(Modifier.fillMaxWidth().height(40.dp))
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            val geometry = adapter.snapshot()
            assertTrue(geometry.isDistanceExact)
            assertTrue(geometry.distanceToEndPx > geometry.viewportExtentPx)
            contentVersion.intValue = 1
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.layoutInfo.totalItemsCount == 40
        }
        composeRule.runOnIdle { assertTrue(!adapter.snapshot().isDistanceExact) }
    }

    @Test
    fun oneDpSentinelTracksGiantAssistantWithoutLeavingAStaleExactDistance() {
        lateinit var adapter: ScrollViewportAdapter
        lateinit var listState: LazyListState
        lateinit var scope: CoroutineScope

        composeRule.setContent {
            listState = rememberLazyListState()
            scope = rememberCoroutineScope()
            val anchor = rememberScrollEndAnchorState()
            adapter = rememberScrollViewportAdapter(listState, anchor)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .height(300.dp)
                    .fillMaxWidth()
                    .streamingScrollViewport(anchor),
            ) {
                item(key = "giant-assistant") {
                    Spacer(Modifier.fillMaxWidth().height(1_600.dp))
                }
                item(key = "one-dp-sentinel") {
                    Spacer(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .streamingScrollEndAnchor(anchor),
                    )
                }
            }
            LaunchedEffect(Unit) { listState.scrollToItem(1) }
        }

        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == 1 &&
                adapter.snapshot().isDistanceExact
        }
        composeRule.runOnIdle {
            assertEquals(0f, adapter.snapshot().distanceToEndPx, 1f)
            scope.launch { listState.scrollToItem(0) }
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.firstVisibleItemIndex == 0 &&
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == 0
        }
        composeRule.runOnIdle {
            val geometry = adapter.snapshot()
            assertTrue(!geometry.isDistanceExact)
            assertTrue(geometry.distanceToEndPx <= geometry.viewportExtentPx)
        }
    }

    @Test
    fun disabledMotionSnapsToTheLatestContentOnTheFirstRequest() {
        lateinit var controller: StreamingFollowController
        val viewport = FakeViewportAdapter(viewportExtentPx = 1_000f)

        composeRule.setContent {
            controller = androidx.compose.runtime.remember { StreamingFollowController() }
            StreamingFollowEffect(
                controller = controller,
                viewport = viewport,
                motionSpec = FollowMotionSpec.None,
            )
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            viewport.growBy(120f)
            controller.onContentGeometryChanged(1)
        }
        composeRule.waitUntil(timeoutMillis = 1_000) {
            viewport.distanceToEndPx <= 0.01f
        }
        composeRule.runOnIdle {
            assertEquals(120f, viewport.positionPx, 0.01f)
            assertEquals(0f, viewport.distanceToEndPx, 0.01f)
            controller.setEnabled(false, isAtEnd = true)
        }
    }

    @Test
    fun finalFlushWaitsForAnExactEndAnchorBeforeSettling() {
        lateinit var controller: StreamingFollowController
        val viewport = FakeViewportAdapter(viewportExtentPx = 1_000f).apply {
            isDistanceExact = false
        }
        val telemetry = FollowMotionTelemetry()

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            controller = androidx.compose.runtime.remember { StreamingFollowController() }
            StreamingFollowEffect(
                controller = controller,
                viewport = viewport,
                telemetry = telemetry,
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            viewport.growBy(40f)
            controller.onContentGeometryChanged(1)
            controller.onGenerationComplete()
        }
        repeat(24) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle {
            assertEquals(0f, viewport.distanceToEndPx, 1f)
            assertEquals(0.0, telemetry.snapshot().settleLatencyP95Millis, 0.0)
            viewport.isDistanceExact = true
        }
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle {
            assertTrue(telemetry.snapshot().settleLatencyP95Millis > 0.0)
            controller.setEnabled(false, isAtEnd = true)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun activePassiveMotionStopsWithinOneFrameOfUserOwnership() {
        lateinit var controller: StreamingFollowController
        val viewport = FakeViewportAdapter(viewportExtentPx = 1_000f)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            controller = androidx.compose.runtime.remember { StreamingFollowController() }
            StreamingFollowEffect(controller = controller, viewport = viewport)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle {
            viewport.growBy(400f)
            controller.onContentGeometryChanged(1)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(80)
        composeRule.runOnIdle { assertTrue(viewport.positionPx > 0f) }

        composeRule.runOnIdle { controller.onUserScrollStart() }
        composeRule.mainClock.advanceTimeByFrame()
        val positionAfterCancellationFrame = composeRule.runOnIdle { viewport.positionPx }
        repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.runOnIdle {
            assertEquals(positionAfterCancellationFrame, viewport.positionPx, 0.01f)
            assertTrue(controller.state.value is StreamingFollowState.UserInteracting)
            controller.setEnabled(false, isAtEnd = false)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun farReturnToLatestPrepositionsBeforeTheFinalAnimation() {
        lateinit var controller: StreamingFollowController
        val viewport = FakeViewportAdapter(viewportExtentPx = 1_000f).apply {
            growBy(3_000f)
        }

        composeRule.setContent {
            controller = androidx.compose.runtime.remember {
                StreamingFollowController(initiallyAtEnd = false)
            }
            StreamingFollowEffect(controller = controller, viewport = viewport)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { controller.returnToLatest() }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            controller.state.value is StreamingFollowState.Following &&
                viewport.distanceToEndPx <= 0.01f
        }
        composeRule.runOnIdle {
            assertEquals(1, viewport.prepositionCount)
            assertEquals(3_000f, viewport.positionPx, 1f)
            controller.setEnabled(false, isAtEnd = true)
        }
    }

    @Test
    fun horizontalChildDragDoesNotTransferVerticalScrollOwnership() {
        lateinit var controller: StreamingFollowController
        lateinit var horizontalState: androidx.compose.foundation.ScrollState

        composeRule.setContent {
            val verticalState = rememberScrollState()
            horizontalState = rememberScrollState()
            controller = androidx.compose.runtime.remember { StreamingFollowController() }
            StreamingFollowEffect(
                controller = controller,
                viewport = rememberScrollViewportAdapter(verticalState),
            )
            Column(
                modifier = Modifier
                    .height(300.dp)
                    .verticalScroll(verticalState),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(horizontalState)
                        .testTag(HORIZONTAL_CHILD_TAG),
                ) {
                    Spacer(
                        Modifier
                            .width(1_200.dp)
                            .height(72.dp),
                    )
                }
                Spacer(Modifier.height(600.dp))
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(HORIZONTAL_CHILD_TAG).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            assertTrue(horizontalState.value > 0)
            assertEquals(StreamingFollowState.Following, controller.state.value)
        }
    }

    @Test
    fun pausedReaderKeepsAStableBlockAnchorWhenEarlierGeometryGrows() {
        val leadingHeight = mutableIntStateOf(180)
        lateinit var listState: LazyListState
        lateinit var controller: StreamingFollowController
        lateinit var geometryState: MarkdownGeometryState
        val leadingBlock = ParagraphBlock(
            id = BlockId("leading"),
            sourceRange = SourceRange(0, 7),
            content = InlineContent.plain("leading"),
        )
        val anchorBlock = ParagraphBlock(
            id = BlockId("anchor"),
            sourceRange = SourceRange(8, 14),
            content = InlineContent.plain("anchor"),
        )

        composeRule.setContent {
            listState = rememberLazyListState()
            controller = androidx.compose.runtime.remember {
                StreamingFollowController(initiallyAtEnd = false)
            }
            geometryState = rememberMarkdownGeometryState()
            val viewport = rememberScrollViewportAdapter(listState)
            StreamingGeometryEffect(geometryState, controller, viewport)
            SideEffect {
                geometryState.synchronizeDocument(
                    sessionId = "geometry-test",
                    documentRevision = 1,
                    phase = StreamingSessionPhase.Streaming,
                    blocks = listOf(leadingBlock, anchorBlock),
                    causes = emptyMap(),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .height(220.dp)
                    .fillMaxWidth()
                    .markdownGeometryViewport(geometryState),
            ) {
                item(key = "single-document") {
                    AnchorPreservingLayout(geometryState) {
                        Column {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(leadingHeight.intValue.dp)
                                    .markdownBlockGeometry(
                                        state = geometryState,
                                        block = leadingBlock,
                                        orderIndex = 0,
                                        defaultCause = GeometryMutationCause.TextGrowth,
                                        structureTranslationThresholdPx = 1f,
                                    ),
                            )
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .testTag(GEOMETRY_ANCHOR_TAG)
                                    .markdownBlockGeometry(
                                        state = geometryState,
                                        block = anchorBlock,
                                        orderIndex = 1,
                                        defaultCause = GeometryMutationCause.EnvironmentChange,
                                        structureTranslationThresholdPx = 1f,
                                    ),
                            )
                            Spacer(Modifier.height(300.dp))
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { listState.scrollToItem(0, 540) }
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            geometryState.readingAnchor() != null
        }
        assertEquals(anchorBlock.id, geometryState.readingAnchor()?.blockId)
        val beforeOffset = composeRule.runOnIdle { listState.firstVisibleItemScrollOffset }
        val beforeTop = composeRule.onNodeWithTag(GEOMETRY_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top

        composeRule.runOnIdle { leadingHeight.intValue += 40 }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.firstVisibleItemScrollOffset > beforeOffset
        }
        val afterOffset = composeRule.runOnIdle { listState.firstVisibleItemScrollOffset }
        val afterTop = composeRule.onNodeWithTag(GEOMETRY_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top

        assertTrue(
            "Expected positive anchor compensation; beforeOffset=$beforeOffset " +
                "afterOffset=$afterOffset pending=${geometryState.pendingCompensation()} " +
                "visual=${geometryState.visualCompensationPx} anchor=${geometryState.readingAnchor()} " +
                "beforeTop=$beforeTop afterTop=$afterTop",
            afterOffset > beforeOffset,
        )
        assertEquals(beforeTop.value, afterTop.value, 1f)
        assertTrue(controller.state.value is StreamingFollowState.PausedByUser)
    }

    @Test
    fun pausedReaderKeepsTheSurvivingAnchorWhenAnEarlierBlockIsRemoved() {
        val showLeading = mutableIntStateOf(1)
        lateinit var listState: LazyListState
        lateinit var controller: StreamingFollowController
        lateinit var geometryState: MarkdownGeometryState
        val leadingBlock = ParagraphBlock(
            id = BlockId("removed-leading"),
            sourceRange = SourceRange(0, 7),
            content = InlineContent.plain("leading"),
        )
        val anchorBlock = ParagraphBlock(
            id = BlockId("surviving-anchor"),
            sourceRange = SourceRange(8, 14),
            content = InlineContent.plain("anchor"),
        )

        composeRule.setContent {
            listState = rememberLazyListState()
            controller = androidx.compose.runtime.remember {
                StreamingFollowController(initiallyAtEnd = false)
            }
            geometryState = rememberMarkdownGeometryState()
            val viewport = rememberScrollViewportAdapter(listState)
            StreamingGeometryEffect(geometryState, controller, viewport)
            val blocks = if (showLeading.intValue == 1) {
                listOf(leadingBlock, anchorBlock)
            } else {
                listOf(anchorBlock)
            }
            SideEffect {
                geometryState.synchronizeDocument(
                    sessionId = "geometry-removal-test",
                    documentRevision = (2 - showLeading.intValue).toLong(),
                    phase = StreamingSessionPhase.Streaming,
                    blocks = blocks,
                    causes = if (showLeading.intValue == 1) {
                        emptyMap()
                    } else {
                        mapOf(leadingBlock.id to GeometryMutationCause.StructureRewrite)
                    },
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .height(220.dp)
                    .fillMaxWidth()
                    .markdownGeometryViewport(geometryState),
            ) {
                item(key = "removal-document") {
                    AnchorPreservingLayout(geometryState) {
                        Column {
                            if (showLeading.intValue == 1) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(180.dp)
                                        .markdownBlockGeometry(
                                            state = geometryState,
                                            block = leadingBlock,
                                            orderIndex = 0,
                                            defaultCause = GeometryMutationCause.StructureRewrite,
                                            structureTranslationThresholdPx = 1f,
                                        ),
                                )
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .testTag(GEOMETRY_REMOVAL_ANCHOR_TAG)
                                    .markdownBlockGeometry(
                                        state = geometryState,
                                        block = anchorBlock,
                                        orderIndex = if (showLeading.intValue == 1) 1 else 0,
                                        defaultCause = GeometryMutationCause.EnvironmentChange,
                                        structureTranslationThresholdPx = 1f,
                                    ),
                            )
                            Spacer(Modifier.height(300.dp))
                        }
                    }
                }
            }
            LaunchedEffect(Unit) {
                listState.scrollToItem(0, 540)
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            geometryState.updateViewportInteraction(true)
            geometryState.updateViewportInteraction(false)
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            geometryState.readingAnchor()?.blockId == anchorBlock.id
        }
        val beforeOffset = composeRule.runOnIdle { listState.firstVisibleItemScrollOffset }
        val beforeTop = composeRule.onNodeWithTag(GEOMETRY_REMOVAL_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top

        composeRule.runOnIdle { showLeading.intValue = 0 }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            listState.firstVisibleItemScrollOffset < beforeOffset &&
                geometryState.pendingCompensation() == 0f
        }
        val afterTop = composeRule.onNodeWithTag(GEOMETRY_REMOVAL_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top

        assertEquals(beforeTop.value, afterTop.value, 1f)
        assertEquals(anchorBlock.id, geometryState.readingAnchor()?.blockId)
        assertTrue(controller.state.value is StreamingFollowState.PausedByUser)
    }

    @Test
    fun userInteractionKeepsProgrammaticScrollAtZeroUntilGeometryCanSettle() {
        val leadingHeight = mutableIntStateOf(180)
        lateinit var listState: LazyListState
        lateinit var controller: StreamingFollowController
        lateinit var geometryState: MarkdownGeometryState
        val leadingBlock = ParagraphBlock(
            id = BlockId("drag-leading"),
            sourceRange = SourceRange(0, 7),
            content = InlineContent.plain("leading"),
        )
        val anchorBlock = ParagraphBlock(
            id = BlockId("drag-anchor"),
            sourceRange = SourceRange(8, 14),
            content = InlineContent.plain("anchor"),
        )

        composeRule.setContent {
            listState = rememberLazyListState()
            controller = androidx.compose.runtime.remember {
                StreamingFollowController(initiallyAtEnd = false)
            }
            geometryState = rememberMarkdownGeometryState()
            val viewport = rememberScrollViewportAdapter(listState)
            StreamingGeometryEffect(geometryState, controller, viewport)
            SideEffect {
                geometryState.synchronizeDocument(
                    sessionId = "drag-geometry-test",
                    documentRevision = 1,
                    phase = StreamingSessionPhase.Streaming,
                    blocks = listOf(leadingBlock, anchorBlock),
                    causes = emptyMap(),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .height(220.dp)
                    .fillMaxWidth()
                    .markdownGeometryViewport(geometryState),
            ) {
                item(key = "drag-document") {
                    AnchorPreservingLayout(geometryState) {
                        Column {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(leadingHeight.intValue.dp)
                                    .markdownBlockGeometry(
                                        state = geometryState,
                                        block = leadingBlock,
                                        orderIndex = 0,
                                        defaultCause = GeometryMutationCause.TextGrowth,
                                        structureTranslationThresholdPx = 1f,
                                    ),
                            )
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .testTag(GEOMETRY_DRAG_ANCHOR_TAG)
                                    .markdownBlockGeometry(
                                        state = geometryState,
                                        block = anchorBlock,
                                        orderIndex = 1,
                                        defaultCause = GeometryMutationCause.EnvironmentChange,
                                        structureTranslationThresholdPx = 1f,
                                    ),
                            )
                            Spacer(Modifier.height(300.dp))
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { listState.scrollToItem(0, 540) }
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            geometryState.readingAnchor()?.blockId == anchorBlock.id
        }
        composeRule.runOnIdle { controller.onUserScrollStart() }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            controller.state.value is StreamingFollowState.UserInteracting
        }
        val offsetUnderFinger = composeRule.runOnIdle { listState.firstVisibleItemScrollOffset }
        val topUnderFinger = composeRule.onNodeWithTag(GEOMETRY_DRAG_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top

        composeRule.runOnIdle { leadingHeight.intValue += 40 }
        composeRule.waitForIdle()

        val offsetAfterGrowth = composeRule.runOnIdle { listState.firstVisibleItemScrollOffset }
        val topAfterGrowth = composeRule.onNodeWithTag(GEOMETRY_DRAG_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top
        assertEquals(offsetUnderFinger, offsetAfterGrowth)
        assertEquals(topUnderFinger.value, topAfterGrowth.value, 1f)
        assertTrue(geometryState.pendingCompensation() > 0f)

        composeRule.runOnIdle {
            controller.onUserScrollEnd(
                distanceToEndPx = 100f,
                resumeThresholdPx = 24f,
                pauseThresholdPx = 48f,
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            geometryState.pendingCompensation() == 0f &&
                listState.firstVisibleItemScrollOffset > offsetUnderFinger
        }
        val settledTop = composeRule.onNodeWithTag(GEOMETRY_DRAG_ANCHOR_TAG)
            .getUnclippedBoundsInRoot().top
        assertEquals(topUnderFinger.value, settledTop.value, 1f)
    }

    @Test
    fun contentRevisionWithUnchangedBoundsDoesNotEmitGeometryEvent() {
        val contentVersion = mutableIntStateOf(0)
        val geometryEvents = AtomicInteger()

        composeRule.setContent {
            val geometryState = rememberMarkdownGeometryState()
            val block = ParagraphBlock(
                id = BlockId("same-geometry"),
                sourceRange = SourceRange(0, 5),
                content = InlineContent.plain(
                    if (contentVersion.intValue == 0) "alpha" else "bravo",
                ),
                contentVersion = contentVersion.intValue.toLong(),
            )
            LaunchedEffect(geometryState) {
                geometryState.events.collect { geometryEvents.incrementAndGet() }
            }
            SideEffect {
                geometryState.synchronizeDocument(
                    sessionId = "same-geometry-test",
                    documentRevision = contentVersion.intValue.toLong() + 1L,
                    phase = StreamingSessionPhase.Streaming,
                    blocks = listOf(block),
                    causes = mapOf(block.id to GeometryMutationCause.TextGrowth),
                )
            }
            Box(
                Modifier
                    .width(120.dp)
                    .height(80.dp)
                    .markdownBlockGeometry(
                        state = geometryState,
                        block = block,
                        orderIndex = 0,
                        defaultCause = GeometryMutationCause.TextGrowth,
                        structureTranslationThresholdPx = 1f,
                    ),
            )
        }
        composeRule.waitForIdle()
        geometryEvents.set(0)

        composeRule.runOnIdle { contentVersion.intValue += 1 }
        composeRule.waitForIdle()

        assertEquals(0, geometryEvents.get())
    }

    private companion object {
        const val VIEWPORT_TAG = "follow-test-viewport"
        const val HORIZONTAL_CHILD_TAG = "follow-test-horizontal-child"
        const val GEOMETRY_ANCHOR_TAG = "follow-test-geometry-anchor"
        const val GEOMETRY_DRAG_ANCHOR_TAG = "follow-test-geometry-drag-anchor"
        const val GEOMETRY_REMOVAL_ANCHOR_TAG = "follow-test-geometry-removal-anchor"
    }

    private class FakeViewportAdapter(
        private val viewportExtentPx: Float,
    ) : ScrollViewportAdapter {
        override val interactionSource: InteractionSource = MutableInteractionSource()
        var positionPx = 0f
            private set
        var distanceToEndPx = 0f
            private set
        var isDistanceExact = true
        var prepositionCount = 0
            private set

        fun growBy(distancePx: Float) {
            distanceToEndPx += distancePx
        }

        override fun snapshot(): ScrollViewportSnapshot = ScrollViewportSnapshot(
            distanceToEndPx = distanceToEndPx,
            viewportExtentPx = viewportExtentPx,
            isDistanceExact = isDistanceExact,
        )

        override suspend fun mutateScroll(
            priority: MutatePriority,
            block: suspend ScrollViewportMutationScope.() -> Unit,
        ) {
            block(
                object : ScrollViewportMutationScope {
                    override fun snapshot(): ScrollViewportSnapshot = this@FakeViewportAdapter.snapshot()

                    override fun scrollBy(pixels: Float): Float = consume(pixels)
                },
            )
        }

        override suspend fun prepositionNearEnd(priority: MutatePriority) {
            prepositionCount += 1
            consume((distanceToEndPx - viewportExtentPx).coerceAtLeast(0f))
        }

        override suspend fun snapToEnd(priority: MutatePriority) {
            consume(distanceToEndPx)
        }

        private fun consume(requestedPx: Float): Float {
            val consumed = requestedPx.coerceIn(0f, distanceToEndPx)
            distanceToEndPx -= consumed
            positionPx += consumed
            return consumed
        }
    }
}
