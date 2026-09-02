package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.DocumentDiffer
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlockType
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.MotionPlanner
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TaskListState
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownTypographyLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun headingAvoidsSingleCharacterOrphansAndClippingAcrossWidthsAndFontScales() {
        val title = "流式 Markdown 渲染基础"
        val width = mutableStateOf(320.dp)
        val fontScale = mutableFloatStateOf(1f)
        val observer = LayoutCaptureObserver()
        val state = stateFor(
            HeadingBlock(
                id = BlockId("heading"),
                sourceRange = SourceRange(0, title.length),
                level = 1,
                content = InlineContent.plain(title),
            ),
            sourceLength = title.length,
        )

        composeRule.setContent {
            val physicalDensity = LocalDensity.current.density
            CompositionLocalProvider(
                LocalDensity provides Density(physicalDensity, fontScale.floatValue),
            ) {
                Box(Modifier.width(width.value)) {
                    StreamingMarkdownDocument(
                        state = state,
                        motionSpec = MarkdownMotionSpec.None,
                        textStyle = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
                        observer = observer,
                    )
                }
            }
        }

        val scenarios = listOf(
            320.dp to 1f,
            393.dp to 1f,
            600.dp to 1f,
            320.dp to 1.3f,
            393.dp to 1.3f,
            600.dp to 1.3f,
            320.dp to 2f,
            393.dp to 2f,
            600.dp to 2f,
        )
        composeRule.waitUntil(timeoutMillis = 3_000) { observer.latest.get() != null }
        assertHeadingLayoutIsReadable(title, requireNotNull(observer.latest.get()))
        scenarios.drop(1).forEach { (scenarioWidth, scenarioScale) ->
            composeRule.runOnIdle {
                width.value = scenarioWidth
                fontScale.floatValue = scenarioScale
            }
            composeRule.waitForIdle()
            val layout = requireNotNull(observer.latest.get())
            assertHeadingLayoutIsReadable(title, layout)
        }
    }

    @Test
    fun orderedListsShareGuttersAndKeepMarkersLtrInBothLayoutDirections() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val density = AtomicReference(1f)
        val state = stateFor(
            blocks = listOf(
                orderedList(id = "one-digit", start = 1, bodies = listOf("body-1", "body-2")),
                orderedList(id = "two-digit", start = 9, bodies = listOf("body-9", "body-10")),
                orderedList(
                    id = "three-digit",
                    start = 99,
                    bodies = listOf("body-99", "body-100"),
                ),
            ),
            sourceLength = 128,
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                val currentDensity = LocalDensity.current.density
                SideEffect { density.set(currentDensity) }
                Box(Modifier.width(393.dp)) {
                    StreamingMarkdownDocument(
                        state = state,
                        motionSpec = MarkdownMotionSpec.None,
                        textStyle = TextStyle(
                            fontSize = 17.sp,
                            lineHeight = 26.sp,
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                    )
                }
            }
        }

        listOf("1.", "2.", "9.", "10.", "99.", "100.").forEach {
            composeRule.onNodeWithText(it).assertExists()
        }
        assertBodyStartsAlign("body-1", "body-2", density.get())
        assertBodyStartsAlign("body-9", "body-10", density.get())
        assertBodyStartsAlign("body-99", "body-100", density.get())
        val ltrMarker = composeRule.onNodeWithText("99.").fetchSemanticsNode().boundsInRoot
        val ltrBody = composeRule.onNodeWithText("body-99").fetchSemanticsNode().boundsInRoot
        assertTrue(ltrMarker.right <= ltrBody.left + density.get())

        composeRule.runOnIdle { direction.value = LayoutDirection.Rtl }
        composeRule.waitForIdle()

        listOf("1.", "2.", "9.", "10.", "99.", "100.").forEach {
            composeRule.onNodeWithText(it).assertExists()
        }
        assertBodyStartsAlign("body-1", "body-2", density.get())
        assertBodyStartsAlign("body-9", "body-10", density.get())
        assertBodyStartsAlign("body-99", "body-100", density.get())
        val rtlMarker = composeRule.onNodeWithText("99.").fetchSemanticsNode().boundsInRoot
        val rtlBody = composeRule.onNodeWithText("body-99").fetchSemanticsNode().boundsInRoot
        assertTrue(rtlMarker.left >= rtlBody.right - density.get())
    }

    @Test
    fun nestedAndTaskListsUseSemanticMarkersAndOneThirtyTwoDpStepPerLevel() {
        val density = AtomicReference(1f)
        val nested = nestedList(depth = 0, maxDepth = 2)
        val task = listWithTaskItems()
        val state = stateFor(listOf(nested, task), sourceLength = 128)

        composeRule.setContent {
            val currentDensity = LocalDensity.current.density
            SideEffect { density.set(currentDensity) }
            Box(Modifier.width(393.dp)) {
                StreamingMarkdownDocument(
                    state = state,
                    motionSpec = MarkdownMotionSpec.None,
                    textStyle = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
                )
            }
        }

        listOf("•", "◦", "▪", "☑", "☐").forEach {
            composeRule.onNodeWithText(it).assertExists()
        }
        val starts = (0..2).map { depth ->
            composeRule.onNodeWithText("depth-$depth").fetchSemanticsNode().boundsInRoot.left
        }
        starts.zipWithNext().forEach { (previous, next) ->
            val deltaDp = (next - previous) / density.get()
            assertEquals(32f, deltaDp, 1f)
        }
    }

    @Test
    fun customListItemRendererReceivesResolvedSemanticPresentation() {
        val captured = AtomicReference<MarkdownListItemPresentation?>(null)
        val list = orderedList(
            id = "custom",
            start = 42,
            bodies = listOf("custom-body"),
        )
        val state = stateFor(list, sourceLength = 128)
        val registry = BlockRendererRegistry.Builder()
            .register(MarkdownBlockType.List, DefaultListRenderer)
            .register(MarkdownBlockType.ListItem) { context ->
                SideEffect { captured.set(context.listItemPresentation) }
                (context.block as ListItemBlock).childBlocks.forEach { child ->
                    context.RenderChild(child)
                }
            }
            .register(MarkdownBlockType.Paragraph, DefaultParagraphRenderer)
            .build()

        composeRule.setContent {
            StreamingMarkdownDocument(
                state = state,
                rendererRegistry = registry,
                motionSpec = MarkdownMotionSpec.None,
                textStyle = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
            )
        }

        composeRule.onNodeWithText("custom-body").assertExists()
        val presentation = requireNotNull(captured.get())
        assertEquals(MarkdownListKind.Ordered, presentation.listKind)
        assertEquals(0, presentation.itemIndex)
        assertEquals(42, presentation.actualNumber)
        assertEquals(0, presentation.nestingDepth)
        assertEquals("1.", presentation.sourceMarker)
        assertEquals("42.", presentation.markerText)
        assertTrue(presentation.sharedMarkerGutterWidth >= 24.dp)
    }

    private fun assertHeadingLayoutIsReadable(title: String, layout: TextLayoutResult) {
        assertTrue(layout.lineCount >= 1)
        val lastLine = layout.lineCount - 1
        val visibleEnd = layout.getLineEnd(lastLine, visibleEnd = true)
        val lastLineText = title.substring(layout.getLineStart(lastLine), visibleEnd).trim()
        if (layout.lineCount > 1) {
            assertTrue(
                "Heading must not leave a single-character final line: $lastLineText",
                lastLineText.codePointCount(0, lastLineText.length) > 1,
            )
        }
        assertTrue(ceil(layout.getLineBottom(lastLine)).toInt() <= layout.size.height)
        (0 until lastLine).forEach { line ->
            assertTrue(layout.getLineBottom(line) <= layout.getLineTop(line + 1) + 0.5f)
        }
    }

    private fun assertBodyStartsAlign(first: String, second: String, density: Float) {
        val firstBounds = composeRule.onNodeWithText(first).fetchSemanticsNode().boundsInRoot
        val secondBounds = composeRule.onNodeWithText(second).fetchSemanticsNode().boundsInRoot
        assertTrue(abs(firstBounds.left - secondBounds.left) <= density)
        assertTrue(abs(firstBounds.right - secondBounds.right) <= density)
    }

    private fun orderedList(id: String, start: Int, bodies: List<String>): ListBlock = ListBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, 128),
        listKind = MarkdownListKind.Ordered,
        startNumber = start,
        items = bodies.mapIndexed { index, body ->
            listItem("$id/item-$index", sourceMarker = "1.", body = body)
        }.let(::persistentListOfFrom),
    )

    private fun nestedList(depth: Int, maxDepth: Int): ListBlock {
        val id = "nested-$depth"
        val children = buildList<MarkdownBlock> {
            add(paragraph("$id/body", "depth-$depth"))
            if (depth < maxDepth) add(nestedList(depth + 1, maxDepth))
        }
        return ListBlock(
            id = BlockId(id),
            sourceRange = SourceRange(0, 128),
            listKind = MarkdownListKind.Unordered,
            items = persistentListOf(
                ListItemBlock(
                    id = BlockId("$id/item"),
                    sourceRange = SourceRange(0, 128),
                    sourceMarker = "-",
                    childBlocks = persistentListOfFrom(children),
                ),
            ),
        )
    }

    private fun listWithTaskItems(): ListBlock = ListBlock(
        id = BlockId("tasks"),
        sourceRange = SourceRange(0, 128),
        listKind = MarkdownListKind.Unordered,
        items = persistentListOf(
            listItem("tasks/checked", "-", "checked", TaskListState.Checked),
            listItem("tasks/unchecked", "-", "unchecked", TaskListState.Unchecked),
        ),
    )

    private fun listItem(
        id: String,
        sourceMarker: String,
        body: String,
        taskState: TaskListState = TaskListState.NotTask,
    ): ListItemBlock = ListItemBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, 128),
        sourceMarker = sourceMarker,
        taskState = taskState,
        childBlocks = persistentListOf(paragraph("$id/body", body)),
    )

    private fun paragraph(id: String, text: String): ParagraphBlock = ParagraphBlock(
        id = BlockId(id),
        sourceRange = SourceRange(0, text.length),
        content = InlineContent.plain(text),
    )

    private fun stateFor(block: MarkdownBlock, sourceLength: Int): MarkdownDocumentState =
        stateFor(listOf(block), sourceLength)

    private fun stateFor(
        blocks: List<MarkdownBlock>,
        sourceLength: Int,
    ): MarkdownDocumentState {
        val parsed = MarkdownDocument.of(blocks, sourceLength)
        val diff = DocumentDiffer().diff(MarkdownDocument.Empty, parsed)
        return MarkdownDocumentState(
            sessionId = "typography",
            revision = 1,
            documentRevision = 1,
            source = " ".repeat(sourceLength),
            document = diff.document,
            diff = diff,
            motionPlan = MotionPlanner().plan(1, diff),
            phase = StreamingSessionPhase.Completed,
        )
    }

    private class LayoutCaptureObserver : TextRenderObserver {
        val latest = AtomicReference<TextLayoutResult?>(null)
        val layoutCount = AtomicInteger()

        override fun onComposeTextLayout(result: TextLayoutResult) {
            latest.set(result)
            layoutCount.incrementAndGet()
        }
    }
}

private fun <T> persistentListOfFrom(values: List<T>) =
    values.fold(persistentListOf<T>()) { result, value -> result.add(value) }
