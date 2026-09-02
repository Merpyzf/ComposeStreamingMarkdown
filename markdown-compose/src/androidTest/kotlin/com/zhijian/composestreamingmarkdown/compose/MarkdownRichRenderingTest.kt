package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineKind
import com.zhijian.composestreamingmarkdown.core.InlineStyleSet
import com.zhijian.composestreamingmarkdown.core.ImageBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownImage
import com.zhijian.composestreamingmarkdown.core.MarkdownInline
import com.zhijian.composestreamingmarkdown.core.MarkdownLink
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDelimiter
import com.zhijian.composestreamingmarkdown.core.MarkdownTableAlignment
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TaskListState
import com.zhijian.composestreamingmarkdown.core.ThematicBreakBlock
import com.zhijian.composestreamingmarkdown.core.TableBlock
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import com.zhijian.composestreamingmarkdown.core.TableRowBlock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownRichRenderingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recursiveBlocksLinksAndCodeCopyUseOneFormalRenderingPath() {
        val linkClicks = AtomicInteger()
        val copiedCode = AtomicReference<String?>(null)
        val link = MarkdownLink("https://example.com")
        val document = richDocument(link)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "rich-test",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(document.sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Completed,
        )
        val interactions = object : MarkdownInteractionHandler {
            override fun onLinkClick(link: MarkdownLink) {
                linkClicks.incrementAndGet()
            }

            override fun onCodeCopied(blockId: BlockId, code: String) {
                copiedCode.set(code)
            }
        }

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                interactionHandler = interactions,
                textStyle = TextStyle(fontSize = 16.sp),
            )
        }

        listOf("Heading", "example", "☑", "task body", "quoted", "val answer = 42")
            .forEach { expected -> composeRule.onNodeWithText(expected).assertExists() }

        composeRule.onNodeWithText("example").performFirstLinkClick()
        composeRule.runOnIdle { assertEquals(1, linkClicks.get()) }

        composeRule.onAllNodesWithText("复制").assertCountEquals(1)
        composeRule.onNodeWithContentDescription("复制代码").performClick()
        composeRule.waitUntil(timeoutMillis = 2_000) { copiedCode.get() != null }
        assertEquals("val answer = 42", copiedCode.get())
    }

    @Test
    fun longTailFallbacksKeepSemanticsAndTableInteractionAvailable() {
        val tableCopies = AtomicInteger()
        val document = longTailDocument()
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "long-tail-test",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(document.sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Completed,
        )
        val interactions = object : MarkdownInteractionHandler {
            override fun onTableCopyRequested(blockId: BlockId, payload: MarkdownTableCopyPayload) {
                assertEquals("A\tB\n1\t2", payload.tsv)
                tableCopies.incrementAndGet()
            }
        }

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                interactionHandler = interactions,
                textStyle = TextStyle(fontSize = 16.sp),
            )
        }

        composeRule.onNodeWithText("before x^2 after").assertExists()
        composeRule.onNodeWithText("A").assertExists()
        composeRule.onNodeWithText("diagram alt").assertExists()
        composeRule.onNodeWithText("y = mx + b").assertExists()
        composeRule.onAllNodesWithText("复制").assertCountEquals(1)
        composeRule.onNodeWithContentDescription("复制表格").performClick()
        composeRule.runOnIdle { assertEquals(1, tableCopies.get()) }
    }

    @Test
    fun streamingTableInsideQuoteDoesNotRequestUnsupportedIntrinsicMeasurements() {
        val header = TableCellBlock(
            id = BlockId("quote-table-header"),
            sourceRange = SourceRange(0, 1),
            content = InlineContent.plain("A", sourceStart = 0),
        )
        val value = TableCellBlock(
            id = BlockId("quote-table-value"),
            sourceRange = SourceRange(2, 3),
            content = InlineContent.plain("1", sourceStart = 2),
        )
        val table = TableBlock(
            id = BlockId("quote-table"),
            sourceRange = SourceRange(0, 4),
            alignments = persistentListOf(MarkdownTableAlignment.Left),
            rows = persistentListOf(
                TableRowBlock(
                    id = BlockId("quote-table-header-row"),
                    sourceRange = SourceRange(0, 1),
                    isHeader = true,
                    cells = persistentListOf(header),
                ),
                TableRowBlock(
                    id = BlockId("quote-table-value-row"),
                    sourceRange = SourceRange(2, 3),
                    isHeader = false,
                    cells = persistentListOf(value),
                ),
            ),
            sourceMarkdown = "| A |\n| - |\n| 1 |",
        )
        val quote = BlockQuoteBlock(
            id = BlockId("quote-with-table"),
            sourceRange = SourceRange(0, 4),
            childBlocks = persistentListOf(table),
        )
        val document = MarkdownDocument.of(listOf(quote), sourceLength = 4)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "quote-table-test",
            revision = 1,
            documentRevision = 1,
            source = "    ",
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Streaming,
        )

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textStyle = TextStyle(fontSize = 16.sp),
            )
        }

        composeRule.onNodeWithText("A").assertExists()
        composeRule.onNodeWithText("1").assertExists()
        composeRule.waitForIdle()
    }

    @Test
    fun imageResourceExposesAltTextExactlyOnceEvenIfLoaderAddsSemantics() {
        val image = ImageBlock(
            BlockId("image"),
            SourceRange(0, 42),
            MarkdownImage("https://images.example.com/a.png", "diagram alt"),
        )
        val document = MarkdownDocument.of(listOf(image), sourceLength = 42)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "image-semantics-test",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(document.sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Completed,
        )
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                BasicText("diagram alt", modifier)
            }
        }

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                ),
            )
        }

        composeRule.onAllNodesWithContentDescription("diagram alt").assertCountEquals(1)
        composeRule.onAllNodesWithText("diagram alt").assertCountEquals(0)
    }

    @Test
    fun imageClicksReportEveryStateAndRetryRemainsAnIndependentAction() {
        val image = ImageBlock(
            id = BlockId("interactive-image"),
            sourceRange = SourceRange(0, 42),
            image = MarkdownImage(
                destination = "https://images.example.com/interactive.png",
                altText = "interactive image",
                title = "Interaction fixture",
            ),
        )
        val state = completedState(
            sessionId = "image-interaction-test",
            document = MarkdownDocument.of(listOf(image), sourceLength = 42),
        )
        val renderedImage = state.document.blocks.single() as ImageBlock
        val resourceState = mutableStateOf<MarkdownImageLoadState>(
            MarkdownImageLoadState.Loading,
        )
        val renderRequests = AtomicInteger()
        val events = CopyOnWriteArrayList<MarkdownImageClickEvent>()
        val geometryEvents = CopyOnWriteArrayList<MarkdownGeometryEvent>()
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                val current = resourceState.value
                LaunchedEffect(Unit) { renderRequests.incrementAndGet() }
                LaunchedEffect(current) { onStateChanged(current) }
                Box(modifier)
            }
        }
        val interactions = object : MarkdownInteractionHandler {
            override fun onImageClick(event: MarkdownImageClickEvent) {
                events += event
            }
        }

        composeRule.setContent {
            val geometryState = rememberMarkdownGeometryState()
            LaunchedEffect(geometryState) {
                geometryState.events.collect(geometryEvents::add)
            }
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                geometryState = geometryState,
                interactionHandler = interactions,
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                ),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("interactive image").performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(MarkdownImageClickState.Loading), events.map { it.state })
        }

        composeRule.runOnIdle {
            resourceState.value = MarkdownImageLoadState.Success(aspectRatio = 16f / 9f)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(1, events.size) }
        composeRule.onNodeWithContentDescription("interactive image").performClick()

        composeRule.runOnIdle {
            resourceState.value = MarkdownImageLoadState.Error("expected")
        }
        val retryLabel = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.markdown_image_retry_action)
        composeRule.waitUntil(timeoutMillis = 2_000) {
            composeRule.onAllNodesWithText(retryLabel).fetchSemanticsNodes().size == 1
        }
        composeRule.runOnIdle { assertEquals(2, events.size) }
        composeRule.onNodeWithContentDescription("interactive image").performClick()

        composeRule.runOnIdle {
            assertEquals(
                listOf(
                    MarkdownImageClickState.Loading,
                    MarkdownImageClickState.Ready,
                    MarkdownImageClickState.Error,
                ),
                events.map { it.state },
            )
            events.forEach { event ->
                assertEquals(renderedImage.id, event.blockId)
                assertEquals(renderedImage.contentVersion, event.contentVersion)
                assertEquals(renderedImage.image, event.image)
            }
        }

        composeRule.onNodeWithText(retryLabel).performClick()
        composeRule.waitUntil(timeoutMillis = 2_000) { renderRequests.get() >= 2 }
        composeRule.runOnIdle {
            assertEquals(3, events.size)
            assertTrue(geometryEvents.isEmpty())
        }
    }

    @Test
    fun rejectedOrRemovedImagesCannotDispatchHostClicks() {
        val image = ImageBlock(
            id = BlockId("blocked-image"),
            sourceRange = SourceRange(0, 42),
            image = MarkdownImage(
                destination = "https://blocked.example.com/image.png",
                altText = "blocked image",
            ),
        )
        val events = CopyOnWriteArrayList<MarkdownImageClickEvent>()
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                Box(modifier)
            }
        }
        var state by mutableStateOf(
            completedState(
                sessionId = "blocked-image-test",
                document = MarkdownDocument.of(listOf(image), sourceLength = 42),
            ),
        )
        var resources by mutableStateOf(MarkdownResourceRenderers.None)

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                interactionHandler = object : MarkdownInteractionHandler {
                    override fun onImageClick(event: MarkdownImageClickEvent) {
                        events += event
                    }
                },
                resourceRenderers = resources,
            )
        }

        composeRule.onNodeWithText("blocked image").assertHasNoClickAction()
        composeRule.runOnIdle {
            resources = MarkdownResourceRenderers(
                imageLoader = loader,
                imagePolicy = MarkdownImagePolicy.Disabled,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("blocked image").assertHasNoClickAction()
        composeRule.runOnIdle {
            resources = MarkdownResourceRenderers(
                imageLoader = loader,
                imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                    setOf("images.example.com"),
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("blocked image").assertHasNoClickAction()
        composeRule.runOnIdle {
            resources = MarkdownResourceRenderers(
                imageLoader = loader,
                imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                    setOf("blocked.example.com"),
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("blocked image").performClick()
        composeRule.runOnIdle { assertEquals(1, events.size) }
        composeRule.runOnIdle {
            state = MarkdownDocumentState.initial("blocked-image-test-reset")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("blocked image").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1, events.size) }
    }

    @Test
    fun imageIntrinsicGeometryWaitsForUserInteractionAndCommitsOnlyOnce() {
        val image = ImageBlock(
            BlockId("image-geometry"),
            SourceRange(0, 42),
            MarkdownImage("https://images.example.com/a.png", "geometry image"),
        )
        val state = completedState(
            sessionId = "image-geometry-test",
            document = MarkdownDocument.of(listOf(image), sourceLength = 42),
        )
        val resourceState = mutableStateOf<MarkdownImageLoadState>(
            MarkdownImageLoadState.Loading,
        )
        val geometryEvents = CopyOnWriteArrayList<MarkdownGeometryEvent>()
        lateinit var geometryState: MarkdownGeometryState
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                val current = resourceState.value
                LaunchedEffect(current) { onStateChanged(current) }
                Box(modifier)
            }
        }

        composeRule.setContent {
            geometryState = rememberMarkdownGeometryState()
            LaunchedEffect(geometryState) {
                geometryState.events.collect(geometryEvents::add)
            }
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                geometryState = geometryState,
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                ),
            )
        }
        composeRule.waitForIdle()
        val initialHeight = composeRule.onNodeWithContentDescription("geometry image")
            .getUnclippedBoundsInRoot().let { it.bottom - it.top }

        composeRule.runOnIdle {
            geometryState.updateFollowState(
                StreamingFollowState.UserInteracting(
                    originWasFollowing = false,
                    hasUnseenContent = false,
                ),
            )
            resourceState.value = MarkdownImageLoadState.Success(aspectRatio = 2f)
        }
        composeRule.waitForIdle()
        val interactingHeight = composeRule.onNodeWithContentDescription("geometry image")
            .getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertEquals(initialHeight.value, interactingHeight.value, 0.5f)

        composeRule.runOnIdle {
            geometryState.updateFollowState(
                StreamingFollowState.PausedByUser(hasUnseenContent = false),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            composeRule.onNodeWithContentDescription("geometry image")
                .getUnclippedBoundsInRoot().let { it.bottom - it.top } < initialHeight
        }
        val committedHeight = composeRule.onNodeWithContentDescription("geometry image")
            .getUnclippedBoundsInRoot().let { it.bottom - it.top }

        composeRule.runOnIdle {
            resourceState.value = MarkdownImageLoadState.Error("expected")
        }
        composeRule.waitForIdle()
        val errorHeight = composeRule.onNodeWithContentDescription("geometry image")
            .getUnclippedBoundsInRoot().let { it.bottom - it.top }

        assertEquals(committedHeight.value, errorHeight.value, 0.5f)
        assertEquals(
            1,
            geometryEvents.count { it.cause == GeometryMutationCause.ImageIntrinsicSize },
        )
    }

    @Test
    fun imageDecodeUsesTheMeasuredFrameAndRetargetsAtMostOnce() {
        val image = ImageBlock(
            BlockId("image-target-size"),
            SourceRange(0, 42),
            MarkdownImage("https://images.example.com/portrait.png", "target-sized image"),
        )
        val state = completedState(
            sessionId = "image-target-size-test",
            document = MarkdownDocument.of(listOf(image), sourceLength = 42),
        )
        val attempts = CopyOnWriteArrayList<
            Pair<MarkdownImageRequest, (MarkdownImageLoadState) -> Unit>,
            >()
        lateinit var density: Density
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                LaunchedEffect(request.requestId) {
                    attempts += request to onStateChanged
                }
                Box(modifier)
            }
        }

        composeRule.setContent {
            density = LocalDensity.current
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                ),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) { attempts.size == 1 }
        val firstBounds = composeRule.onNodeWithContentDescription("target-sized image")
            .getUnclippedBoundsInRoot()
        val firstRequest = attempts.single().first
        assertTrue(
            kotlin.math.abs(
                ((firstBounds.right - firstBounds.left).value * density.density).roundToInt() -
                    firstRequest.targetWidthPx,
            ) <= 1,
        )
        assertTrue(
            kotlin.math.abs(
                ((firstBounds.bottom - firstBounds.top).value * density.density).roundToInt() -
                    firstRequest.targetHeightPx,
            ) <= 1,
        )

        composeRule.runOnIdle {
            attempts.single().second(
                MarkdownImageLoadState.Success(
                    aspectRatio = 0.5f,
                    decodedWidthPx = (firstRequest.targetWidthPx / 4).coerceAtLeast(1),
                    decodedHeightPx = (firstRequest.targetWidthPx / 2).coerceAtLeast(1),
                ),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) { attempts.size == 2 }
        val secondBounds = composeRule.onNodeWithContentDescription("target-sized image")
            .getUnclippedBoundsInRoot()
        val secondRequest = attempts.last().first
        assertTrue(secondRequest.requestId != firstRequest.requestId)
        assertTrue(secondRequest.targetHeightPx > firstRequest.targetHeightPx)
        assertTrue(
            kotlin.math.abs(
                ((secondBounds.right - secondBounds.left).value * density.density).roundToInt() -
                    secondRequest.targetWidthPx,
            ) <= 1,
        )
        assertTrue(
            kotlin.math.abs(
                ((secondBounds.bottom - secondBounds.top).value * density.density).roundToInt() -
                    secondRequest.targetHeightPx,
            ) <= 1,
        )

        composeRule.runOnIdle {
            attempts.last().second(
                MarkdownImageLoadState.Success(
                    aspectRatio = 0.5f,
                    decodedWidthPx = (secondRequest.targetHeightPx / 2).coerceAtLeast(1),
                    decodedHeightPx = secondRequest.targetHeightPx,
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.waitForIdle()
        assertEquals(2, attempts.size)
    }

    @Test
    fun mathArtifactWaitsForUserInteractionAndKeepsOneSemanticNode() {
        val math = MathBlock(
            BlockId("math-geometry"),
            SourceRange(0, 18),
            SourceRange(2, 16),
            "y = mx + b",
            MarkdownMathDelimiter.DollarBlock,
        )
        val state = completedState(
            sessionId = "math-geometry-test",
            document = MarkdownDocument.of(listOf(math), sourceLength = 18),
        )
        val result = CompletableDeferred<MathRenderResult>()
        val geometryEvents = CopyOnWriteArrayList<MarkdownGeometryEvent>()
        lateinit var geometryState: MarkdownGeometryState
        val renderer = object : MarkdownMathRenderer {
            override suspend fun render(request: MathRenderRequest): MathRenderResult = result.await()
        }

        composeRule.setContent {
            geometryState = rememberMarkdownGeometryState()
            LaunchedEffect(geometryState) {
                geometryState.events.collect(geometryEvents::add)
            }
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                geometryState = geometryState,
                resourceRenderers = MarkdownResourceRenderers(mathRenderer = renderer),
            )
        }
        composeRule.waitForIdle()
        val initialHeight = composeRule.onNodeWithText("y = mx + b")
            .getUnclippedBoundsInRoot().let { it.bottom - it.top }

        composeRule.runOnIdle {
            geometryState.updateFollowState(
                StreamingFollowState.UserInteracting(
                    originWasFollowing = false,
                    hasUnseenContent = false,
                ),
            )
            result.complete(
                MathRenderResult.Success(
                    MathRenderArtifact(
                        image = ImageBitmap(180, 72),
                        widthPx = 180,
                        heightPx = 72,
                        baselinePx = 54f,
                        accessibilityText = "y = mx + b",
                    ),
                ),
            )
        }
        composeRule.waitForIdle()
        val interactingHeight = composeRule.onNodeWithText("y = mx + b")
            .getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertEquals(initialHeight.value, interactingHeight.value, 0.5f)

        composeRule.runOnIdle {
            geometryState.updateFollowState(
                StreamingFollowState.PausedByUser(hasUnseenContent = false),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) {
            geometryEvents.any { it.cause == GeometryMutationCause.MathArtifact }
        }
        composeRule.onAllNodesWithText("y = mx + b").assertCountEquals(1)
        assertEquals(
            1,
            geometryEvents.count { it.cause == GeometryMutationCause.MathArtifact },
        )
    }

    @Test
    fun inlineMathArtifactsMeetTheOnePixelBaselineGateAcrossTheFormalMatrix() {
        val fixtures = listOf(
            InlineMathFixture("x^2", "Latin ", 1f, LayoutDirection.Ltr, false),
            InlineMathFixture("\\frac{a+b}{c}", "中文公式 ", 1.3f, LayoutDirection.Ltr, true),
            InlineMathFixture("\\int_0^1 x^2 dx", "RTL العربية ", 2f, LayoutDirection.Rtl, false),
            InlineMathFixture("\\sum_{i=0}^{n} i", "高公式 ", 1f, LayoutDirection.Rtl, true),
        )
        val renderer = RecordingMathRenderer()
        val observer = RecordingResourceObserver()
        var fixtureIndex by mutableIntStateOf(0)

        composeRule.setContent {
            val fixture = fixtures[fixtureIndex]
            val platformDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(platformDensity.density, fixture.fontScale),
                LocalLayoutDirection provides fixture.layoutDirection,
            ) {
                StreamingMarkdownDocument(
                    state = inlineMathState(
                        sessionId = "inline-baseline-$fixtureIndex",
                        latex = fixture.latex,
                        prefix = fixture.prefix,
                        suffix = " trailing text",
                        phase = StreamingSessionPhase.Completed,
                    ),
                    motionSpec = MarkdownMotionSpec.None,
                    textStyle = TextStyle(
                        fontSize = 17.sp,
                        lineHeight = 30.sp,
                        color = if (fixture.darkTheme) Color.White else Color.Black,
                    ),
                    resourceRenderers = MarkdownResourceRenderers(
                        mathRenderer = renderer,
                        observer = observer,
                    ),
                )
            }
        }

        fixtures.indices.forEach { index ->
            if (index > 0) {
                composeRule.runOnIdle {
                    observer.clear()
                    fixtureIndex = index
                }
            }
            try {
                composeRule.waitUntil(timeoutMillis = 3_000) {
                    observer.samples.any { sample ->
                        sample.isArtifact &&
                            sample.requestId.owner.sessionId == "inline-baseline-$index"
                    }
                }
            } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError(
                    "fixtureIndex=$index renderCount=${renderer.renderCount.get()} " +
                        "cancelled=${renderer.cancelled} samples=${observer.samples}",
                    timeout,
                )
            }
            val sample = observer.samples.last { sample ->
                sample.isArtifact && sample.requestId.owner.sessionId == "inline-baseline-$index"
            }
            assertTrue(
                "fixture=${fixtures[index]} baselineError=${sample.baselineErrorPx} sample=$sample",
                sample.baselineErrorPx <= 1f,
            )
            assertTrue("fixture=${fixtures[index]} sample=$sample", sample.isInsideLineBounds)
        }
    }

    @Test
    fun stableInlineMathDoesNotRestartWhenOnlyTrailingTextIsAppended() {
        val renderer = RecordingMathRenderer()
        val differ = DocumentDiffer()
        val firstDocument = inlineMathDocument("x^2", "result ", " tail")
        val firstDiff = differ.diff(MarkdownDocument.Empty, firstDocument)
        var state by mutableStateOf(
            MarkdownDocumentState(
                sessionId = "stable-inline-math",
                revision = 1,
                documentRevision = 1,
                source = " ".repeat(firstDocument.sourceLength),
                document = firstDiff.document,
                diff = firstDiff,
                motionPlan = MotionPlanner().plan(1, firstDiff),
                phase = StreamingSessionPhase.Streaming,
            ),
        )

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                textStyle = TextStyle(fontSize = 17.sp),
                resourceRenderers = MarkdownResourceRenderers(mathRenderer = renderer),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) { renderer.renderCount.get() == 1 }

        composeRule.runOnIdle {
            val next = inlineMathDocument("x^2", "result ", " tail keeps growing")
            val diff = differ.diff(state.document, next)
            state = state.copy(
                revision = 2,
                documentRevision = 2,
                source = " ".repeat(next.sourceLength),
                document = diff.document,
                diff = diff,
                motionPlan = MotionPlanner().plan(2, diff),
            )
        }
        composeRule.waitForIdle()

        assertEquals(1, renderer.renderCount.get())
        assertTrue(renderer.cancelled.isEmpty())
    }

    @Test
    fun staleImageCallbacksCannotOverrideAReplacementGeneration() {
        val firstImage = ImageBlock(
            id = BlockId("versioned-image"),
            sourceRange = SourceRange(0, 40),
            image = MarkdownImage("https://images.example.com/first.png", "first image"),
        )
        val differ = DocumentDiffer()
        val firstDocument = MarkdownDocument.of(listOf(firstImage), sourceLength = 40)
        val firstDiff = differ.diff(MarkdownDocument.Empty, firstDocument)
        var state by mutableStateOf(
            MarkdownDocumentState(
                sessionId = "image-generation",
                revision = 1,
                documentRevision = 1,
                source = " ".repeat(40),
                document = firstDiff.document,
                diff = firstDiff,
                motionPlan = MotionPlanner().plan(1, firstDiff),
                phase = StreamingSessionPhase.Streaming,
            ),
        )
        val callbacks = LinkedHashMap<
            MarkdownResourceRequestId,
            (MarkdownImageLoadState) -> Unit,
            >()
        val cancelled = CopyOnWriteArrayList<MarkdownResourceRequestId>()
        val events = CopyOnWriteArrayList<MarkdownImageClickEvent>()
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                LaunchedEffect(request.requestId) {
                    callbacks[request.requestId] = onStateChanged
                }
                Box(modifier)
            }

            override fun cancel(requestId: MarkdownResourceRequestId) {
                cancelled += requestId
            }
        }

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                interactionHandler = object : MarkdownInteractionHandler {
                    override fun onImageClick(event: MarkdownImageClickEvent) {
                        events += event
                    }
                },
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                ),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) { callbacks.size == 1 }
        val oldRequest = callbacks.keys.single()

        composeRule.runOnIdle {
            val replacement = firstImage.copy(
                image = MarkdownImage("https://images.example.com/second.png", "second image"),
            )
            val nextDocument = MarkdownDocument.of(listOf(replacement), sourceLength = 40)
            val diff = differ.diff(state.document, nextDocument)
            state = state.copy(
                revision = 2,
                documentRevision = 2,
                document = diff.document,
                diff = diff,
                motionPlan = MotionPlanner().plan(2, diff),
            )
        }
        composeRule.waitUntil(timeoutMillis = 2_000) { callbacks.size == 2 }
        val newRequest = callbacks.keys.last()
        assertTrue(oldRequest != newRequest)
        composeRule.waitUntil(timeoutMillis = 2_000) { oldRequest in cancelled }

        composeRule.runOnIdle {
            callbacks.getValue(oldRequest)(
                MarkdownImageLoadState.Success(
                    aspectRatio = 1f,
                    decodedWidthPx = 400,
                    decodedHeightPx = 400,
                ),
            )
        }
        composeRule.onNodeWithContentDescription("second image").performClick()
        composeRule.runOnIdle {
            assertEquals(MarkdownImageClickState.Loading, events.single().state)
            callbacks.getValue(newRequest)(
                MarkdownImageLoadState.Success(
                    aspectRatio = 2f,
                    decodedWidthPx = 4_000,
                    decodedHeightPx = 2_000,
                ),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("second image").performClick()
        composeRule.runOnIdle {
            assertEquals(
                listOf(MarkdownImageClickState.Loading, MarkdownImageClickState.Ready),
                events.map { it.state },
            )
        }
    }

    @Test
    fun cancelledTerminalResourcesStayAsFallbackAndDoNotStartBackends() {
        val renderer = RecordingMathRenderer()
        val imageRenderCount = AtomicInteger()
        val loader = object : MarkdownImageLoader {
            @Composable
            override fun Render(
                request: MarkdownImageRequest,
                modifier: Modifier,
                contentDescription: String?,
                onStateChanged: (MarkdownImageLoadState) -> Unit,
            ) {
                imageRenderCount.incrementAndGet()
                Box(modifier)
            }
        }
        val document = longTailDocument()
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        val state = MarkdownDocumentState(
            sessionId = "cancelled-resources",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(document.sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Cancelled,
        )

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                motionSpec = MarkdownMotionSpec.None,
                resourceRenderers = MarkdownResourceRenderers(
                    imageLoader = loader,
                    imagePolicy = MarkdownImagePolicy.HttpsAllowlist(
                        setOf("images.example.com"),
                    ),
                    mathRenderer = renderer,
                ),
            )
        }
        composeRule.waitForIdle()

        assertEquals(0, imageRenderCount.get())
        assertEquals(0, renderer.renderCount.get())
        composeRule.onNodeWithContentDescription("diagram alt").assertHasNoClickAction()
        composeRule.onNodeWithText("y = mx + b").assertExists()
    }

    @Test
    fun pausedReaderKeepsNestedTableCellAnchorWhenAnEarlierRowGrows() {
        val initialDocument = geometryTableDocument(expandedRow = false)
        val initialDiff = DocumentDiffer().diff(MarkdownDocument.Empty, initialDocument)
        val initialState = MarkdownDocumentState(
            sessionId = "nested-table-anchor",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(initialDocument.sourceLength),
            document = initialDiff.document,
            diff = initialDiff,
            motionPlan = MotionPlanner().plan(1, initialDiff),
            phase = StreamingSessionPhase.Streaming,
        )
        val targetCellId = BlockId("geometry-table-cell-3")
        val geometryEvents = CopyOnWriteArrayList<MarkdownGeometryEvent>()
        lateinit var geometryState: MarkdownGeometryState
        lateinit var scrollState: androidx.compose.foundation.ScrollState
        var state by mutableStateOf(initialState)

        composeRule.setContent {
            scrollState = rememberScrollState()
            geometryState = rememberMarkdownGeometryState()
            val targetScrollPx = with(LocalDensity.current) { 158.dp.roundToPx() }
            LaunchedEffect(geometryState) {
                geometryState.events.collect(geometryEvents::add)
            }
            val controller = remember { StreamingFollowController(initiallyAtEnd = false) }
            val viewport = rememberScrollViewportAdapter(scrollState)
            StreamingGeometryEffect(geometryState, controller, viewport)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .markdownGeometryViewport(geometryState)
                    .verticalScroll(scrollState),
            ) {
                StreamingMarkdownDocument(
                    state = state,
                    geometryState = geometryState,
                    motionSpec = MarkdownMotionSpec.None,
                    textStyle = TextStyle(fontSize = 16.sp),
                )
            }
            LaunchedEffect(targetScrollPx) {
                scrollState.scrollTo(targetScrollPx)
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            geometryState.updateViewportInteraction(true)
            geometryState.updateViewportInteraction(false)
        }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            geometryState.readingAnchor() != null
        }
        assertEquals(targetCellId, geometryState.readingAnchor()?.blockId)
        val beforeTop = composeRule.onNodeWithText("stable row 3")
            .getUnclippedBoundsInRoot().top
        val beforeScroll = composeRule.runOnIdle { scrollState.value }

        composeRule.runOnIdle {
            val nextDocument = geometryTableDocument(expandedRow = true)
            val diff = DocumentDiffer().diff(state.document, nextDocument)
            state = MarkdownDocumentState(
                sessionId = state.sessionId,
                revision = 2,
                documentRevision = 2,
                source = " ".repeat(nextDocument.sourceLength),
                document = diff.document,
                diff = diff,
                motionPlan = MotionPlanner().plan(2, diff),
                phase = StreamingSessionPhase.Streaming,
            )
        }
        composeRule.waitForIdle()
        val afterTop = composeRule.onNodeWithText("stable row 3")
            .getUnclippedBoundsInRoot().top

        assertTrue(
            "beforeScroll=$beforeScroll afterScroll=${scrollState.value} " +
                "pending=${geometryState.pendingCompensation()} events=$geometryEvents",
            scrollState.value > beforeScroll,
        )
        assertEquals(beforeTop.value, afterTop.value, 1f)
        assertEquals(targetCellId, geometryState.readingAnchor()?.blockId)
    }

    @Test
    fun appendingACommittedRowDoesNotRecomposeOrRelayoutHistoricalCells() {
        val initialDocument = stableStreamingTableDocument(bodyRowCount = 1)
        val nextDocument = stableStreamingTableDocument(bodyRowCount = 2)
        val allCells = nextDocument.allBlocks().filterIsInstance<TableCellBlock>().toList()
        val observers = allCells.associate { it.id to TableCellCountingObserver() }
        val backend = TableCellRoutingBackend(observers)
        val differ = DocumentDiffer()
        val firstDiff = differ.diff(MarkdownDocument.Empty, initialDocument)
        var state by mutableStateOf(
            MarkdownDocumentState(
                sessionId = "stable-table-cell-rendering",
                revision = 1,
                documentRevision = 1,
                source = " ".repeat(initialDocument.sourceLength),
                document = firstDiff.document,
                diff = firstDiff,
                motionPlan = MotionPlanner().plan(1, firstDiff),
                phase = StreamingSessionPhase.Streaming,
            ),
        )

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                revealBackend = backend,
                motionSpec = MarkdownMotionSpec.None,
                textStyle = TextStyle(fontSize = 16.sp),
            )
        }
        composeRule.waitForIdle()
        val historicalIds = initialDocument.allBlocks()
            .filterIsInstance<TableCellBlock>()
            .map(TableCellBlock::id)
            .toList()
        val before = historicalIds.associateWith { observers.getValue(it).snapshot() }

        composeRule.runOnIdle {
            val diff = differ.diff(state.document, nextDocument)
            state = state.copy(
                revision = 2,
                documentRevision = 2,
                source = " ".repeat(nextDocument.sourceLength),
                document = diff.document,
                diff = diff,
                motionPlan = MotionPlanner().plan(2, diff),
            )
        }
        composeRule.waitForIdle()

        historicalIds.forEach { id ->
            assertEquals("Stable cell $id recomposed", before.getValue(id), observers.getValue(id).snapshot())
        }
        val insertedIds = allCells.map(TableCellBlock::id).toSet() - historicalIds.toSet()
        assertTrue(insertedIds.isNotEmpty())
        insertedIds.forEach { id ->
            assertTrue(observers.getValue(id).snapshot().layouts > 0)
        }
    }

    @Test
    fun tableRowMaterializationStrategyMatchesAllRowsPixelsAndSemanticsAtViewportBoundaries() {
        val rowCount = 50
        val columnCount = 10
        val document = rowWindowTableDocument(rowCount, columnCount)
        val table = document.blocks.single() as TableBlock
        val documentState = completedState(
            sessionId = "table-row-window-pair",
            document = document,
        )
        var strategy by mutableStateOf(TableRowMaterializationStrategy.AllRows)
        lateinit var geometryState: MarkdownGeometryState
        lateinit var verticalState: ScrollState

        composeRule.setContent {
            geometryState = rememberMarkdownGeometryState()
            verticalState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .background(Color.White)
                    .clipToBounds()
                    .testTag(TableRowWindowViewportTag)
                    .markdownGeometryViewport(geometryState)
                    .verticalScroll(verticalState),
            ) {
                CompositionLocalProvider(
                    LocalTableRowMaterializationStrategy provides strategy,
                    LocalTableRowMaterializationSessionStrategyResolver provides
                        ImmediateTableRowMaterializationSessionStrategyResolver,
                ) {
                    StreamingMarkdownDocument(
                        state = documentState,
                        geometryState = geometryState,
                        motionSpec = MarkdownMotionSpec.None,
                        theme = MarkdownTheme(tableCellVerticalPadding = 0.dp),
                        textStyle = TextStyle(fontSize = 16.sp),
                    )
                }
            }
        }

        val collectionMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo)
        val cellMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionItemInfo)

        fun tableCellNodes() = composeRule.onAllNodes(
            matcher = cellMatcher,
            useUnmergedTree = true,
        ).fetchSemanticsNodes()

        fun assertFullCollectionAndRowMajorVisibleCells() {
            val collectionNodes = composeRule.onAllNodes(
                matcher = collectionMatcher,
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            val tableCollection = collectionNodes.single { node ->
                node.config[SemanticsProperties.CollectionInfo].let { info ->
                    info.rowCount == rowCount && info.columnCount == columnCount
                }
            }
            assertEquals(
                CollectionInfo(rowCount = rowCount, columnCount = columnCount),
                tableCollection.config[SemanticsProperties.CollectionInfo],
            )

            val cells = tableCellNodes()
            assertTrue("Expected materialized table cells", cells.isNotEmpty())
            val rowMajor = cells.sortedBy { node ->
                node.config[SemanticsProperties.TraversalIndex]
            }.map { node ->
                val info = node.config[SemanticsProperties.CollectionItemInfo]
                assertTrue(info.rowIndex in 0 until rowCount)
                assertTrue(info.columnIndex in 0 until columnCount)
                assertEquals(1, info.rowSpan)
                assertEquals(1, info.columnSpan)
                assertEquals(
                    (info.rowIndex * columnCount + info.columnIndex).toFloat(),
                    node.config[SemanticsProperties.TraversalIndex],
                    0f,
                )
                info.rowIndex to info.columnIndex
            }
            assertEquals(
                rowMajor.sortedWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second }),
                rowMajor,
            )
            assertEquals(rowMajor.size, rowMajor.toSet().size)
        }

        composeRule.waitUntil(timeoutMillis = 3_000) {
            tableCellNodes().size >= rowCount
        }
        assertFullCollectionAndRowMajorVisibleCells()

        composeRule.onNodeWithTag(TableRowWindowViewportTag).performTouchInput { swipeLeft() }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            geometryState.lazyScrollPosition(table.id).let { position ->
                position.index > 0 || position.offset > 0
            }
        }
        composeRule.waitForIdle()
        val horizontalPosition = composeRule.runOnIdle {
            geometryState.lazyScrollPosition(table.id)
        }

        val viewportTopPx = composeRule.onNodeWithTag(TableRowWindowViewportTag)
            .fetchSemanticsNode().boundsInRoot.top
        val boundaryNode = tableCellNodes().first { node ->
            node.config[SemanticsProperties.CollectionItemInfo].rowIndex == rowCount / 2
        }
        val boundaryPx = (
            boundaryNode.boundsInRoot.top - viewportTopPx +
                composeRule.runOnIdle { verticalState.value }
            ).roundToInt()
        val maxScroll = composeRule.runOnIdle { verticalState.maxValue }
        val checkpoints = linkedMapOf(
            "top" to 0,
            "middle" to maxScroll / 2,
            "bottom" to maxScroll,
            "row-boundary-minus-1" to (boundaryPx - 1).coerceIn(0, maxScroll),
            "row-boundary-plus-1" to (boundaryPx + 1).coerceIn(0, maxScroll),
        )

        checkpoints.forEach { (label, scrollPx) ->
            composeRule.runOnIdle { strategy = TableRowMaterializationStrategy.AllRows }
            runBlocking { verticalState.scrollTo(scrollPx) }
            composeRule.waitForIdle()
            val allRowsCellCount = tableCellNodes().size
            assertTrue("$label must materialize full rows for visible columns", allRowsCellCount >= rowCount)
            assertFullCollectionAndRowMajorVisibleCells()
            val reference = composeRule.onNodeWithTag(TableRowWindowViewportTag).captureToImage()
            assertEquals(horizontalPosition, geometryState.lazyScrollPosition(table.id))

            composeRule.runOnIdle { strategy = TableRowMaterializationStrategy.VisibleRows }
            composeRule.waitUntil(timeoutMillis = 3_000) {
                tableCellNodes().size in 1 until allRowsCellCount
            }
            composeRule.waitForIdle()
            assertFullCollectionAndRowMajorVisibleCells()
            assertEquals(horizontalPosition, geometryState.lazyScrollPosition(table.id))
            val visibleRows = composeRule.onNodeWithTag(TableRowWindowViewportTag).captureToImage()

            assertZeroPixelDifference(label, reference, visibleRows)
        }

        assertTrue(checkpoints["row-boundary-minus-1"] != checkpoints["row-boundary-plus-1"])
    }

    @Test
    fun tableVisibleRowsMatchesAllRowsAcrossLayoutMatrix() {
        val specs = listOf(
            TableLayoutMatrixSpec(
                name = "wide-ltr-light",
                rowCount = 10,
                columnCount = 50,
                fontScale = 1f,
                layoutDirection = LayoutDirection.Ltr,
                isDark = false,
                hasMixedRowHeights = false,
            ),
            TableLayoutMatrixSpec(
                name = "tall-rtl-dark",
                rowCount = 100,
                columnCount = 5,
                fontScale = 1.3f,
                layoutDirection = LayoutDirection.Rtl,
                isDark = true,
                hasMixedRowHeights = false,
            ),
            TableLayoutMatrixSpec(
                name = "mixed-ltr-light",
                rowCount = 50,
                columnCount = 10,
                fontScale = 2f,
                layoutDirection = LayoutDirection.Ltr,
                isDark = false,
                hasMixedRowHeights = true,
            ),
        )
        val fixtures = specs.map { spec ->
            val document = rowWindowTableDocument(
                rowCount = spec.rowCount,
                columnCount = spec.columnCount,
                fixtureId = "matrix-${spec.name}",
                hasMixedRowHeights = spec.hasMixedRowHeights,
            )
            TableLayoutMatrixFixture(
                spec = spec,
                state = completedState(
                    sessionId = "table-layout-matrix-${spec.name}",
                    document = document,
                ),
            )
        }
        var fixtureIndex by mutableIntStateOf(0)
        var strategy by mutableStateOf(TableRowMaterializationStrategy.AllRows)
        lateinit var verticalState: ScrollState

        composeRule.setContent {
            val fixture = fixtures[fixtureIndex]
            val platformDensity = LocalDensity.current
            val geometryState = rememberMarkdownGeometryState()
            verticalState = rememberScrollState()
            CompositionLocalProvider(
                LocalDensity provides Density(platformDensity.density, fixture.spec.fontScale),
                LocalLayoutDirection provides fixture.spec.layoutDirection,
                LocalTableRowMaterializationStrategy provides strategy,
                LocalTableRowMaterializationSessionStrategyResolver provides
                    ImmediateTableRowMaterializationSessionStrategyResolver,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .background(fixture.spec.backgroundColor)
                        .clipToBounds()
                        .testTag(TableLayoutMatrixViewportTag)
                        .markdownGeometryViewport(geometryState)
                        .verticalScroll(verticalState),
                ) {
                    StreamingMarkdownDocument(
                        state = fixture.state,
                        geometryState = geometryState,
                        motionSpec = MarkdownMotionSpec.None,
                        theme = fixture.spec.theme,
                        textStyle = TextStyle(
                            color = fixture.spec.contentColor,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                        ),
                    )
                }
            }
        }

        val cellMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionItemInfo)
        fun materializedCellCount(): Int = composeRule.onAllNodes(
            matcher = cellMatcher,
            useUnmergedTree = true,
        ).fetchSemanticsNodes().size

        fixtures.forEachIndexed { index, fixture ->
            composeRule.runOnIdle {
                strategy = TableRowMaterializationStrategy.AllRows
                fixtureIndex = index
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodes(
                    matcher = SemanticsMatcher.expectValue(
                        SemanticsProperties.CollectionInfo,
                        CollectionInfo(
                            rowCount = fixture.spec.rowCount,
                            columnCount = fixture.spec.columnCount,
                        ),
                    ),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking { verticalState.scrollTo(0) }
            composeRule.waitForIdle()
            val maxScroll = composeRule.runOnIdle { verticalState.maxValue }
            assertTrue("${fixture.spec.name} must scroll vertically", maxScroll > 0)

            linkedMapOf(
                "top" to 0,
                "middle" to maxScroll / 2,
                "bottom" to maxScroll,
            ).forEach { (checkpoint, scrollPx) ->
                composeRule.runOnIdle { strategy = TableRowMaterializationStrategy.AllRows }
                runBlocking { verticalState.scrollTo(scrollPx) }
                composeRule.waitForIdle()
                val allRowsCellCount = materializedCellCount()
                assertTrue(
                    "${fixture.spec.name}/$checkpoint must materialize every row per visible column",
                    allRowsCellCount >= fixture.spec.rowCount,
                )
                val reference = composeRule.onNodeWithTag(TableLayoutMatrixViewportTag)
                    .captureToImage()

                composeRule.runOnIdle { strategy = TableRowMaterializationStrategy.VisibleRows }
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    materializedCellCount() in 1 until allRowsCellCount
                }
                composeRule.waitForIdle()
                val visibleRows = composeRule.onNodeWithTag(TableLayoutMatrixViewportTag)
                    .captureToImage()

                assertZeroPixelDifference(
                    "${fixture.spec.name}/$checkpoint",
                    reference,
                    visibleRows,
                )
            }
        }
    }

    @Test
    fun tableRowStrategyAndTelemetryAreFrozenUntilTheSessionChanges() {
        val rowCount = 50
        val document = rowWindowTableDocument(rowCount = rowCount, columnCount = 10)
        var requestedStrategy by mutableStateOf(TableRowMaterializationStrategy.AllRows)
        var documentState by mutableStateOf(
            completedState(sessionId = "table-freeze-all", document = document),
        )
        val strategyResolver = FreezingTableRowMaterializationSessionStrategyResolver()
        val telemetry = TableRowMaterializationTelemetry()

        composeRule.setContent {
            val geometryState = rememberMarkdownGeometryState()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clipToBounds()
                    .markdownGeometryViewport(geometryState)
                    .verticalScroll(rememberScrollState()),
            ) {
                CompositionLocalProvider(
                    LocalTableRowMaterializationStrategy provides requestedStrategy,
                    LocalTableRowMaterializationSessionStrategyResolver provides
                        strategyResolver,
                    LocalTableRowMaterializationTelemetry provides telemetry,
                ) {
                    StreamingMarkdownDocument(
                        state = documentState,
                        geometryState = geometryState,
                        motionSpec = MarkdownMotionSpec.None,
                        textStyle = TextStyle(fontSize = 16.sp),
                    )
                }
            }
        }

        val cellMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionItemInfo)
        fun materializedCellCount(): Int = composeRule.onAllNodes(
            matcher = cellMatcher,
            useUnmergedTree = true,
        ).fetchSemanticsNodes().size

        composeRule.waitUntil(timeoutMillis = 5_000) {
            materializedCellCount() >= rowCount
        }
        val allRowsCellCount = materializedCellCount()
        assertEquals(
            TableRowMaterializationStrategy.AllRows,
            telemetry.snapshot().effectiveStrategy,
        )

        composeRule.runOnIdle {
            requestedStrategy = TableRowMaterializationStrategy.VisibleRows
        }
        composeRule.waitForIdle()
        assertTrue(materializedCellCount() >= rowCount)
        assertEquals(
            TableRowMaterializationStrategy.VisibleRows,
            telemetry.snapshot().requestedStrategy,
        )
        assertEquals(
            TableRowMaterializationStrategy.AllRows,
            telemetry.snapshot().effectiveStrategy,
        )

        composeRule.runOnIdle {
            documentState = completedState(
                sessionId = "table-freeze-visible",
                document = document,
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            materializedCellCount() in 1 until allRowsCellCount
        }
        val snapshot = telemetry.snapshot()
        assertEquals(TableRowMaterializationStrategy.VisibleRows, snapshot.requestedStrategy)
        assertEquals(TableRowMaterializationStrategy.VisibleRows, snapshot.effectiveStrategy)
        assertTrue(snapshot.fallbackFrameCount >= 1)
        assertTrue(snapshot.fallbackCount >= 1)
        assertEquals(rowCount, snapshot.peakWindowRows)
        assertTrue(snapshot.cellCompositionCount > 0)
        assertTrue(snapshot.cellLayoutCount > 0)
        assertEquals(0, snapshot.firstAccessedRow)
        assertEquals(rowCount - 1, snapshot.lastAccessedRow)
        assertTrue(snapshot.firstAccessedColumn >= 0)
        assertTrue(snapshot.lastAccessedColumn >= snapshot.firstAccessedColumn)
    }

    private fun richDocument(link: MarkdownLink): MarkdownDocument {
        val heading = HeadingBlock(
            id = BlockId("b/0:0"),
            sourceRange = SourceRange(0, 9),
            level = 2,
            content = InlineContent.plain("Heading", sourceStart = 2),
        )
        val linkedParagraph = ParagraphBlock(
            id = BlockId("b/10:0"),
            sourceRange = SourceRange(10, 17),
            content = InlineContent.plain(
                text = "example",
                sourceStart = 10,
                styles = InlineStyleSet(link = link),
            ),
        )
        val taskParagraph = ParagraphBlock(
            id = BlockId("b/18:0/18:0/24:0"),
            sourceRange = SourceRange(24, 33),
            content = InlineContent.plain("task body", sourceStart = 24),
        )
        val taskItem = ListItemBlock(
            id = BlockId("b/18:0/18:0"),
            sourceRange = SourceRange(18, 33),
            sourceMarker = "-",
            taskState = TaskListState.Checked,
            childBlocks = persistentListOf(taskParagraph),
        )
        val list = ListBlock(
            id = BlockId("b/18:0"),
            sourceRange = SourceRange(18, 33),
            listKind = MarkdownListKind.Unordered,
            items = persistentListOf(taskItem),
        )
        val quoteParagraph = ParagraphBlock(
            id = BlockId("b/34:0/36:0"),
            sourceRange = SourceRange(36, 42),
            content = InlineContent.plain("quoted", sourceStart = 36),
        )
        val quote = BlockQuoteBlock(
            id = BlockId("b/34:0"),
            sourceRange = SourceRange(34, 42),
            childBlocks = persistentListOf(quoteParagraph),
        )
        val divider = ThematicBreakBlock(
            id = BlockId("b/43:0"),
            sourceRange = SourceRange(43, 46),
        )
        val code = CodeBlock(
            id = BlockId("b/47:0"),
            sourceRange = SourceRange(47, 80),
            codeSourceRange = SourceRange(57, 72),
            code = "val answer = 42",
            language = "kotlin",
        )
        return MarkdownDocument.of(
            blocks = listOf(heading, linkedParagraph, list, quote, divider, code),
            sourceLength = 80,
        )
    }

    private fun geometryTableDocument(expandedRow: Boolean): MarkdownDocument {
        val rows = (0..8).map { index ->
            val text = when {
                index == 0 -> "Header"
                index == 1 && expandedRow ->
                    "row 1 now contains enough appended text to wrap across several stable lines " +
                        "without changing the locked streaming column width"

                else -> "stable row $index"
            }
            val sourceStart = index * 100
            val cell = TableCellBlock(
                id = BlockId("geometry-table-cell-$index"),
                sourceRange = SourceRange(sourceStart, sourceStart + text.length),
                content = InlineContent.plain(text, sourceStart = sourceStart),
            )
            TableRowBlock(
                id = BlockId("geometry-table-row-$index"),
                sourceRange = cell.sourceRange,
                isHeader = index == 0,
                cells = persistentListOf(cell),
            )
        }
        val table = TableBlock(
            id = BlockId("geometry-table"),
            sourceRange = SourceRange(0, 1_000),
            alignments = persistentListOf(MarkdownTableAlignment.Left),
            rows = rows.toPersistentList(),
            sourceMarkdown = rows.joinToString("\n") { row -> row.renderedText },
        )
        return MarkdownDocument.of(listOf(table), sourceLength = 1_000)
    }

    private fun stableStreamingTableDocument(bodyRowCount: Int): MarkdownDocument {
        val rows = (0..bodyRowCount).map { rowIndex ->
            val rowStart = rowIndex * 100
            val cells = (0..1).map { columnIndex ->
                val text = if (rowIndex == 0) {
                    "Header $columnIndex"
                } else {
                    "Row $rowIndex cell $columnIndex"
                }
                val cellStart = rowStart + columnIndex * 40
                TableCellBlock(
                    id = BlockId("stable-table/$rowStart:$rowIndex/column:$columnIndex"),
                    sourceRange = SourceRange(cellStart, cellStart + text.length),
                    content = InlineContent.plain(text, cellStart),
                )
            }.toPersistentList()
            TableRowBlock(
                id = BlockId("stable-table/$rowStart:$rowIndex"),
                sourceRange = SourceRange(rowStart, rowStart + 80),
                isHeader = rowIndex == 0,
                cells = cells,
            )
        }.toPersistentList()
        return MarkdownDocument.of(
            blocks = listOf(
                TableBlock(
                    id = BlockId("stable-table"),
                    sourceRange = SourceRange(0, 500),
                    alignments = persistentListOf(
                        MarkdownTableAlignment.Left,
                        MarkdownTableAlignment.Left,
                    ),
                    rows = rows,
                    sourceMarkdown = "stable table fixture",
                ),
            ),
            sourceLength = 500,
        )
    }

    private fun rowWindowTableDocument(
        rowCount: Int,
        columnCount: Int,
        fixtureId: String = "row-window",
        hasMixedRowHeights: Boolean = false,
    ): MarkdownDocument {
        val sourceStride = 256
        val rowStride = columnCount * sourceStride
        val rows = (0 until rowCount).map { rowIndex ->
            val rowStart = rowIndex * rowStride
            val cells = (0 until columnCount).map { columnIndex ->
                val baseText = "$fixtureId r$rowIndex c$columnIndex"
                val text = if (
                    hasMixedRowHeights &&
                    columnIndex == 0 &&
                    rowIndex % 4 == 2
                ) {
                    "$baseText ${"wrapped content with several words ".repeat(4).trim()}"
                } else {
                    baseText
                }
                val sourceStart = rowStart + columnIndex * sourceStride
                TableCellBlock(
                    id = BlockId("$fixtureId/cell/$rowIndex/$columnIndex"),
                    sourceRange = SourceRange(sourceStart, sourceStart + text.length),
                    content = InlineContent.plain(text, sourceStart),
                )
            }.toPersistentList()
            TableRowBlock(
                id = BlockId("$fixtureId/row/$rowIndex"),
                sourceRange = SourceRange(rowStart, rowStart + rowStride),
                isHeader = rowIndex == 0,
                cells = cells,
            )
        }.toPersistentList()
        val sourceLength = rowCount * rowStride
        return MarkdownDocument.of(
            blocks = listOf(
                TableBlock(
                    id = BlockId("$fixtureId/table"),
                    sourceRange = SourceRange(0, sourceLength),
                    alignments = List(columnCount) {
                        MarkdownTableAlignment.Left
                    }.toPersistentList(),
                    rows = rows,
                    sourceMarkdown = rows.joinToString("\n", transform = TableRowBlock::renderedText),
                ),
            ),
            sourceLength = sourceLength,
        )
    }

    private fun assertZeroPixelDifference(
        label: String,
        reference: ImageBitmap,
        candidate: ImageBitmap,
    ) {
        assertEquals("$label width", reference.width, candidate.width)
        assertEquals("$label height", reference.height, candidate.height)
        val referencePixels = IntArray(reference.width * reference.height)
        val candidatePixels = IntArray(candidate.width * candidate.height)
        reference.asAndroidBitmap().getPixels(
            referencePixels,
            0,
            reference.width,
            0,
            0,
            reference.width,
            reference.height,
        )
        candidate.asAndroidBitmap().getPixels(
            candidatePixels,
            0,
            candidate.width,
            0,
            0,
            candidate.width,
            candidate.height,
        )
        var changedPixels = 0
        referencePixels.indices.forEach { index ->
            if (referencePixels[index] != candidatePixels[index]) changedPixels += 1
        }
        assertEquals("$label changedPixels=$changedPixels", 0, changedPixels)
    }

    private fun completedState(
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
            phase = StreamingSessionPhase.Completed,
        )
    }

    private fun longTailDocument(): MarkdownDocument {
        val inline = InlineContent.of(
            listOf(
                MarkdownInline(SourceRange(0, 7), RenderedRange(0, 7), "before "),
                MarkdownInline(
                    sourceRange = SourceRange(7, 12),
                    renderedRange = RenderedRange(7, 8),
                    text = "\uFFFC",
                    kind = InlineKind.Math,
                    semanticRange = RenderedRange(7, 10),
                    semanticText = "x^2",
                    embeddedContent = InlineEmbeddedContent.Math(
                        latex = "x^2",
                        expressionSourceRange = SourceRange(8, 11),
                        delimiter = MarkdownMathDelimiter.DollarInline,
                    ),
                ),
                MarkdownInline(
                    sourceRange = SourceRange(12, 18),
                    renderedRange = RenderedRange(8, 14),
                    text = " after",
                    semanticRange = RenderedRange(10, 16),
                    semanticText = " after",
                ),
            ),
        )
        fun cell(id: String, start: Int, value: String) = TableCellBlock(
            BlockId(id),
            SourceRange(start, start + value.length),
            InlineContent.plain(value, start),
        )
        val header = TableRowBlock(
            BlockId("table/header"),
            SourceRange(20, 24),
            true,
            persistentListOf(cell("table/header/a", 20, "A"), cell("table/header/b", 22, "B")),
        )
        val body = TableRowBlock(
            BlockId("table/body"),
            SourceRange(30, 34),
            false,
            persistentListOf(cell("table/body/a", 30, "1"), cell("table/body/b", 32, "2")),
        )
        val table = TableBlock(
            BlockId("table"),
            SourceRange(20, 34),
            persistentListOf(MarkdownTableAlignment.Left, MarkdownTableAlignment.Right),
            persistentListOf(header, body),
            "| A | B |\n|---|---|\n| 1 | 2 |",
        )
        return MarkdownDocument.of(
            blocks = listOf(
                ParagraphBlock(BlockId("inline"), SourceRange(0, 18), inline),
                table,
                ImageBlock(
                    BlockId("image"),
                    SourceRange(40, 60),
                    MarkdownImage("https://images.example.com/a.png", "diagram alt"),
                ),
                MathBlock(
                    BlockId("math"),
                    SourceRange(70, 84),
                    SourceRange(72, 82),
                    "y = mx + b",
                    MarkdownMathDelimiter.DollarBlock,
                ),
            ),
            sourceLength = 100,
        )
    }

    private fun inlineMathState(
        sessionId: String,
        latex: String,
        prefix: String,
        suffix: String,
        phase: StreamingSessionPhase,
    ): MarkdownDocumentState {
        val document = inlineMathDocument(latex, prefix, suffix)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, document)
        return MarkdownDocumentState(
            sessionId = sessionId,
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(document.sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = phase,
        )
    }

    private fun inlineMathDocument(
        latex: String,
        prefix: String,
        suffix: String,
    ): MarkdownDocument {
        val mathSourceStart = prefix.length
        val mathSourceEnd = mathSourceStart + latex.length + 2
        val sourceLength = mathSourceEnd + suffix.length
        val renderedMathStart = prefix.length
        val semanticMathStart = prefix.length
        val nodes = buildList {
            if (prefix.isNotEmpty()) {
                add(
                    MarkdownInline(
                        sourceRange = SourceRange(0, prefix.length),
                        renderedRange = RenderedRange(0, prefix.length),
                        text = prefix,
                    ),
                )
            }
            add(
                MarkdownInline(
                    sourceRange = SourceRange(mathSourceStart, mathSourceEnd),
                    renderedRange = RenderedRange(renderedMathStart, renderedMathStart + 1),
                    text = "\uFFFC",
                    kind = InlineKind.Math,
                    semanticRange = RenderedRange(
                        semanticMathStart,
                        semanticMathStart + latex.length,
                    ),
                    semanticText = latex,
                    embeddedContent = InlineEmbeddedContent.Math(
                        latex = latex,
                        expressionSourceRange = SourceRange(
                            mathSourceStart + 1,
                            mathSourceEnd - 1,
                        ),
                        delimiter = MarkdownMathDelimiter.DollarInline,
                    ),
                ),
            )
            if (suffix.isNotEmpty()) {
                add(
                    MarkdownInline(
                        sourceRange = SourceRange(mathSourceEnd, sourceLength),
                        renderedRange = RenderedRange(
                            renderedMathStart + 1,
                            renderedMathStart + 1 + suffix.length,
                        ),
                        text = suffix,
                        semanticRange = RenderedRange(
                            semanticMathStart + latex.length,
                            semanticMathStart + latex.length + suffix.length,
                        ),
                        semanticText = suffix,
                    ),
                )
            }
        }
        return MarkdownDocument.of(
            blocks = listOf(
                ParagraphBlock(
                    id = BlockId("inline-math-paragraph"),
                    sourceRange = SourceRange(0, sourceLength),
                    content = InlineContent.of(nodes),
                ),
            ),
            sourceLength = sourceLength,
        )
    }

    private data class InlineMathFixture(
        val latex: String,
        val prefix: String,
        val fontScale: Float,
        val layoutDirection: LayoutDirection,
        val darkTheme: Boolean,
    )

    private class RecordingResourceObserver : MarkdownResourceObserver {
        val samples = CopyOnWriteArrayList<InlineMathBaselineDiagnosticSample>()

        override fun onInlineMathBaseline(sample: InlineMathBaselineDiagnosticSample) {
            samples += sample
        }

        fun clear() {
            samples.clear()
        }
    }

    private class RecordingMathRenderer : MarkdownMathRenderer {
        val renderCount = AtomicInteger()
        val cancelled = CopyOnWriteArrayList<MarkdownResourceRequestId>()

        override suspend fun render(request: MathRenderRequest): MathRenderResult {
            renderCount.incrementAndGet()
            val heightFactor = when {
                "\\sum" in request.latex -> 2.1f
                "\\frac" in request.latex -> 1.9f
                "\\int" in request.latex -> 1.7f
                else -> 1.35f
            }
            val baselineFactor = when {
                "\\sum" in request.latex -> 0.7f
                "\\frac" in request.latex -> 0.72f
                "\\int" in request.latex -> 0.76f
                else -> 0.78f
            }
            val height = (request.textSizePx * heightFactor).roundToInt().coerceAtLeast(1)
            val width = (request.textSizePx * request.latex.length * 0.42f)
                .roundToInt()
                .coerceIn(1, request.maxWidthPx)
            return MathRenderResult.Success(
                MathRenderArtifact(
                    image = ImageBitmap(width, height),
                    widthPx = width,
                    heightPx = height,
                    baselinePx = height * baselineFactor,
                    accessibilityText = request.latex,
                ),
            )
        }

        override fun cancel(requestId: MarkdownResourceRequestId) {
            cancelled += requestId
        }
    }

    private class TableCellRoutingBackend(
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

    private class TableCellCountingObserver : TextRenderObserver {
        private val compositions = AtomicInteger()
        private val layouts = AtomicInteger()

        override fun onComposition() {
            compositions.incrementAndGet()
        }

        override fun onComposeTextLayout(result: TextLayoutResult) {
            layouts.incrementAndGet()
        }

        fun snapshot() = TableCellRenderCounts(compositions.get(), layouts.get())
    }

    private data class TableCellRenderCounts(val compositions: Int, val layouts: Int)

    private data class TableLayoutMatrixFixture(
        val spec: TableLayoutMatrixSpec,
        val state: MarkdownDocumentState,
    )

    private data class TableLayoutMatrixSpec(
        val name: String,
        val rowCount: Int,
        val columnCount: Int,
        val fontScale: Float,
        val layoutDirection: LayoutDirection,
        val isDark: Boolean,
        val hasMixedRowHeights: Boolean,
    ) {
        val backgroundColor = if (isDark) Color(0xFF111827) else Color.White
        val contentColor = if (isDark) Color(0xFFF8FAFC) else Color(0xFF111827)
        val theme = if (isDark) {
            MarkdownTheme(
                tableBorderColor = Color(0xFF64748B),
                tableHeaderBackground = Color(0xFF334155),
                tableCellBackground = Color(0xFF111827),
            )
        } else {
            MarkdownTheme(tableCellBackground = Color.White)
        }
    }

    private companion object {
        const val TableRowWindowViewportTag = "table-row-window-viewport"
        const val TableLayoutMatrixViewportTag = "table-layout-matrix-viewport"
    }
}
