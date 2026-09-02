package com.zhijian.composestreamingmarkdown.compose

import android.content.ClipData
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.zhijian.composestreamingmarkdown.core.BlockQuoteBlock
import com.zhijian.composestreamingmarkdown.core.CodeBlock
import com.zhijian.composestreamingmarkdown.core.HeadingBlock
import com.zhijian.composestreamingmarkdown.core.InlineContent
import com.zhijian.composestreamingmarkdown.core.InlineTextBlock
import com.zhijian.composestreamingmarkdown.core.ListBlock
import com.zhijian.composestreamingmarkdown.core.ListItemBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownListKind
import com.zhijian.composestreamingmarkdown.core.ParagraphBlock
import com.zhijian.composestreamingmarkdown.core.TaskListState
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

internal val DefaultParagraphRenderer: MarkdownBlockRenderer = { context ->
    val paragraph = context.block as ParagraphBlock
    RenderInlineTextBlock(context, paragraph.content, context.textStyle)
}

internal val DefaultHeadingRenderer: MarkdownBlockRenderer = { context ->
    val heading = context.block as HeadingBlock
    RenderInlineTextBlock(
        context = context,
        content = heading.content,
        style = context.theme.headingStyle(context.textStyle, heading.level),
        modifier = context.modifier.padding(
            top = context.theme.headingTopSpacing,
            bottom = context.theme.headingBottomSpacing,
        ),
    )
}

internal val DefaultListRenderer: MarkdownBlockRenderer = { context ->
    val list = context.block as ListBlock
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val markerStyle = remember(context.textStyle) { context.textStyle.asListMarkerStyle() }
    val taskStates = list.items.map(ListItemBlock::taskState)
    val itemPresentations = remember(
        list.listKind,
        list.startNumber,
        list.items.size,
        taskStates,
        context.listDepth,
        context.theme.listMarkerMinWidth,
        context.theme.unorderedListMarkers,
        context.theme.orderedListSuffix,
        context.theme.checkedTaskMarker,
        context.theme.uncheckedTaskMarker,
        markerStyle,
        density,
        textMeasurer,
    ) {
        val markerTexts = list.items.mapIndexed { itemIndex, item ->
            context.theme.listMarkerText(
                listKind = list.listKind,
                startNumber = list.startNumber,
                itemIndex = itemIndex,
                nestingDepth = context.listDepth,
                taskState = item.taskState,
            )
        }
        val measuredMarkerWidthPx = markerTexts.maxOfOrNull { markerText ->
            textMeasurer.measure(text = markerText, style = markerStyle).size.width
        } ?: 0
        val sharedGutterWidth = with(density) {
            maxOf(
                context.theme.listMarkerMinWidth.toPx(),
                measuredMarkerWidthPx.toFloat(),
            ).toDp()
        }
        list.items.mapIndexed { itemIndex, item ->
            MarkdownListItemPresentation(
                listKind = list.listKind,
                itemIndex = itemIndex,
                actualNumber = if (list.listKind == MarkdownListKind.Ordered) {
                    list.startNumber + itemIndex
                } else {
                    null
                },
                nestingDepth = context.listDepth,
                taskState = item.taskState,
                sourceMarker = item.sourceMarker,
                markerText = markerTexts[itemIndex],
                sharedMarkerGutterWidth = sharedGutterWidth,
            )
        }
    }
    Column(
        modifier = context.modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(context.theme.blockSpacing / 2),
    ) {
        list.items.forEachIndexed { itemIndex, item ->
            context.RenderChild(
                child = item,
                listItemPresentation = itemPresentations[itemIndex],
                listDepth = context.listDepth,
            )
        }
    }
}

internal val DefaultListItemRenderer: MarkdownBlockRenderer = { context ->
    val item = context.block as ListItemBlock
    val firstRevealLeaf = remember(item) { item.firstRevealLeaf() }
    val presentation = context.listItemPresentation ?: remember(
        item.sourceMarker,
        item.taskState,
        context.listDepth,
        context.theme,
    ) {
        MarkdownListItemPresentation(
            listKind = MarkdownListKind.Unordered,
            itemIndex = 0,
            actualNumber = null,
            nestingDepth = context.listDepth,
            taskState = item.taskState,
            sourceMarker = item.sourceMarker,
            markerText = context.theme.listMarkerText(
                listKind = MarkdownListKind.Unordered,
                startNumber = 1,
                itemIndex = 0,
                nestingDepth = context.listDepth,
                taskState = item.taskState,
            ),
            sharedMarkerGutterWidth = context.theme.listMarkerMinWidth,
        )
    }
    val markerStyle = remember(context.textStyle) { context.textStyle.asListMarkerStyle() }
    Row(modifier = context.modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .width(presentation.sharedMarkerGutterWidth)
                .revealChromeWith(firstRevealLeaf, context),
            contentAlignment = Alignment.CenterEnd,
        ) {
            DisableSelection {
                BasicText(
                    text = presentation.markerText,
                    style = markerStyle,
                )
            }
        }
        Spacer(modifier = Modifier.width(context.theme.listMarkerGap))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(context.theme.blockSpacing / 2),
        ) {
            item.childBlocks.forEach { child ->
                context.RenderChild(
                    child = child,
                    listDepth = if (child is ListBlock) {
                        presentation.nestingDepth + 1
                    } else {
                        presentation.nestingDepth
                    },
                )
            }
        }
    }
}

internal val DefaultBlockQuoteRenderer: MarkdownBlockRenderer = { context ->
    val quote = context.block as BlockQuoteBlock
    val firstRevealLeaf = remember(quote) { quote.firstRevealLeaf() }
    val quoteStyle = context.textStyle.withOptionalColor(context.theme.quoteContentColor)
    Layout(
        modifier = context.modifier.fillMaxWidth(),
        content = {
            Box(
                modifier = Modifier
                    .background(context.theme.quoteBarColor)
                    .revealChromeWith(firstRevealLeaf, context),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(context.theme.blockSpacing),
            ) {
                quote.childBlocks.forEach { child ->
                    context.RenderChild(child = child, textStyle = quoteStyle)
                }
            }
        },
    ) { measurables, constraints ->
        check(measurables.size == 2)
        val desiredBarWidth = context.theme.quoteBarWidth.roundToPx()
        val gap = context.theme.quoteContentSpacing.roundToPx()
        val barWidth = if (constraints.hasBoundedWidth) {
            desiredBarWidth.coerceAtMost(constraints.maxWidth)
        } else {
            desiredBarWidth
        }
        val horizontalChrome = barWidth + gap
        val contentMaxWidth = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - horizontalChrome).coerceAtLeast(0)
        } else {
            constraints.maxWidth
        }
        val contentMinWidth = (constraints.minWidth - horizontalChrome)
            .coerceIn(0, contentMaxWidth)
        val content = measurables[1].measure(
            constraints.copy(
                minWidth = contentMinWidth,
                maxWidth = contentMaxWidth,
                minHeight = 0,
            ),
        )
        val width = (horizontalChrome + content.width)
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = content.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        val bar = measurables[0].measure(
            androidx.compose.ui.unit.Constraints.fixed(barWidth, height),
        )
        layout(width, height) {
            bar.placeRelative(0, 0)
            content.placeRelative(horizontalChrome, 0)
        }
    }
}

internal val DefaultCodeBlockRenderer: MarkdownBlockRenderer = { context ->
    val block = context.block as CodeBlock
    val clipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    val latestVersion by rememberUpdatedState(block.contentVersion)
    val latestCode by rememberUpdatedState(block.code)
    val highlighter = remember(
        context.sessionId,
        block.id,
        block.language,
        context.theme.codeHighlightPalette,
        context.codeHighlighterFactory,
    ) {
        context.codeHighlighterFactory.create(
            language = block.language,
            palette = context.theme.codeHighlightPalette,
        )
    }
    val cacheKey = remember(
        context.sessionId,
        block.id,
        block.contentVersion,
        block.language,
        context.theme.codeHighlightPalette,
    ) {
        CodeHighlightCacheKey(
            sessionId = context.sessionId,
            blockId = block.id,
            contentVersion = block.contentVersion,
            language = block.language,
            palette = context.theme.codeHighlightPalette,
        )
    }
    val visibleHighlights = context.codeHighlightCache.visibleFor(
        key = cacheKey,
        code = block.code,
        update = context.presentation.textUpdate,
    )

    LaunchedEffect(
        highlighter,
        cacheKey,
        block.code,
        context.sessionPhase,
        context.motionSpec.codeHighlightSettle.idleDelayMillis,
    ) {
        if (context.codeHighlightCache.hasExact(cacheKey, block.code)) {
            return@LaunchedEffect
        }
        val requestedVersion = block.contentVersion
        val requestedCode = block.code
        context.motionRuntime.refreshSystemDurationScale()
        if (
            context.motionRuntime.isEnabled &&
            context.sessionPhase != StreamingSessionPhase.Completed
        ) {
            // This is a work debounce, not an animation duration: keep the 120 ms quiet window
            // deterministic at every non-zero system scale.
            delay(context.motionSpec.codeHighlightSettle.idleDelayMillis)
        }
        // Debounce before doing the expensive work. A newer revision cancels this effect, so
        // high-frequency code generation never builds a serial highlighting backlog.
        val spans = highlighter.highlight(requestedCode)
        if (
            isCurrentCodeHighlightRequest(
                requestedVersion = requestedVersion,
                requestedCode = requestedCode,
                currentVersion = latestVersion,
                currentCode = latestCode,
            )
        ) {
            context.codeHighlightCache.put(cacheKey, requestedCode, spans)
        }
    }

    val annotatedCode = remember(block.code, visibleHighlights, context.theme) {
        buildCodeAnnotatedString(block.code, visibleHighlights, context.theme)
    }
    val highlightTransition = remember(context.sessionId, block.id, block.code) {
        CodeHighlightTransitionState(annotatedCode)
    }
    val highlightMotion = context.motionSpec.codeHighlightSettle
    LaunchedEffect(
        annotatedCode,
        highlightMotion,
        context.motionRuntime.epoch,
    ) {
        context.motionRuntime.refreshSystemDurationScale()
        highlightTransition.transitionTo(
            value = annotatedCode,
            // Compose animation clocks apply MotionDurationScale themselves. RevealLedger is an
            // absolute timeline and scales manually; Animatable must keep the base duration.
            durationMillis = highlightMotion.durationMillis,
            easing = highlightMotion.easing,
            animated = context.motionRuntime.isEnabled,
        )
    }
    val codeStyle = context.textStyle.merge(
        TextStyle(
            color = context.theme.codeBlockContentColor,
            fontFamily = context.theme.codeFontFamily,
        ),
    )

    Box(modifier = context.modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .revealBlockEnterAlpha(block.id, context.revealLedger, context.frameClock)
                .background(
                    color = context.theme.codeBlockBackground,
                    shape = RoundedCornerShape(context.theme.codeBlockCornerRadius),
                ),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(context.theme.codeBlockPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .revealBlockEnterAlpha(block.id, context.revealLedger, context.frameClock),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        text = block.language?.takeIf(String::isNotBlank) ?: "代码",
                        style = context.theme.blockChromeTextStyle(context.textStyle),
                    )
                    MarkdownBlockAction(
                        label = "复制",
                        accessibilityLabel = "复制代码",
                        theme = context.theme,
                        textStyle = context.textStyle,
                        onClick = {
                            coroutineScope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText("Markdown code", block.code).toClipEntry(),
                                )
                                context.interactionHandler.onCodeCopied(block.id, block.code)
                            }
                        },
                    )
                }
            }
            val horizontalScrollState = rememberGeometryHorizontalScrollState(
                geometryState = context.geometryState,
                sessionId = context.sessionId,
                blockId = block.id,
            )
            Box(modifier = Modifier.horizontalScroll(horizontalScrollState)) {
                highlightTransition.previous?.let { previous ->
                    CompositionLocalProvider(LocalMarkdownSelectionHitTestRegistry provides null) {
                        DisableSelection {
                            context.revealBackend.Render(
                                input = TextRenderInput(
                                    blockId = block.id,
                                    contentVersion = block.contentVersion,
                                    text = block.code,
                                    update = context.presentation.textUpdate,
                                    annotatedText = previous,
                                ),
                                ledger = context.revealLedger,
                                frameClock = context.frameClock,
                                modifier = Modifier
                                    .clearAndSetSemantics { }
                                    .highlightLayerAlpha {
                                        context.motionRuntime.visualAlpha(
                                            animatedAlpha = 1f - highlightTransition.progress.value,
                                            settledAlpha = 0f,
                                        )
                                    },
                                style = codeStyle,
                                observer = context.observer,
                            )
                        }
                    }
                }
                context.revealBackend.Render(
                    input = TextRenderInput(
                        blockId = block.id,
                        contentVersion = block.contentVersion,
                        text = block.code,
                        update = context.presentation.textUpdate,
                        annotatedText = highlightTransition.foreground,
                    ),
                    ledger = context.revealLedger,
                    frameClock = context.frameClock,
                    modifier = Modifier.highlightLayerAlpha {
                        val animatedAlpha = if (highlightTransition.previous == null) {
                            1f
                        } else {
                            highlightTransition.progress.value
                        }
                        context.motionRuntime.visualAlpha(
                            animatedAlpha = animatedAlpha,
                            settledAlpha = 1f,
                        )
                    },
                    style = codeStyle,
                    observer = context.observer,
                )
            }
        }
    }
}

@Stable
internal class CodeHighlightTransitionState(initial: AnnotatedString) {
    private var committed by mutableStateOf(initial)
    private var target by mutableStateOf<AnnotatedString?>(null)
    val progress = Animatable(1f)

    val previous: AnnotatedString?
        get() = target?.let { committed }

    val foreground: AnnotatedString
        get() = target ?: committed

    suspend fun transitionTo(
        value: AnnotatedString,
        durationMillis: Int,
        easing: Easing,
        animated: Boolean,
    ) {
        target?.let { interruptedTarget ->
            committed = interruptedTarget
            target = null
            progress.snapTo(1f)
        }
        if (value == committed) return
        if (!animated) {
            committed = value
            progress.snapTo(1f)
            return
        }
        progress.snapTo(0f)
        // Install the second layout only after its layer is guaranteed transparent. This avoids
        // a one-frame fully-highlighted flash between composition and the first animation frame.
        target = value
        try {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = max(1, durationMillis), easing = easing),
            )
            committed = value
            target = null
            progress.snapTo(1f)
        } catch (cancelled: CancellationException) {
            // A policy epoch or a newer highlight result owns the next decision. Keep the current
            // target so that successor can settle it without flashing back to stale chrome.
            throw cancelled
        }
    }
}

private fun Modifier.highlightLayerAlpha(alpha: () -> Float): Modifier = graphicsLayer {
    this.alpha = alpha().coerceIn(0f, 1f)
}

internal fun isCurrentCodeHighlightRequest(
    requestedVersion: Long,
    requestedCode: String,
    currentVersion: Long,
    currentCode: String,
): Boolean = requestedVersion == currentVersion && requestedCode == currentCode

internal val DefaultThematicBreakRenderer: MarkdownBlockRenderer = { context ->
    Box(
        modifier = context.modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(context.theme.thematicBreakColor)
            .revealBlockEnterAlpha(
                blockId = context.block.id,
                ledger = context.revealLedger,
                frameClock = context.frameClock,
            ),
    )
}

internal val DefaultFallbackRenderer: MarkdownBlockRenderer = { context ->
    BasicText(
        text = context.block.renderedText,
        modifier = context.modifier.fillMaxWidth(),
        style = context.textStyle,
    )
}

@Composable
internal fun RenderInlineTextBlock(
    context: MarkdownBlockRenderContext,
    content: InlineContent,
    style: TextStyle,
    modifier: Modifier = context.modifier,
) {
    val block = context.block as InlineTextBlock
    val annotated = context.annotatedContent(block, content)
    val inlinePresentation = rememberMarkdownInlineContent(
        block = block,
        objects = annotated.inlineObjects,
        context = context,
        style = style,
    )
    val textLayoutObserver = remember(block.id, context.geometryState, inlinePresentation) {
        TextLayoutObserver { result ->
            context.geometryState.reportTextLayout(block.id, result)
        }
    }
    val input = TextRenderInput(
        blockId = block.id,
        contentVersion = block.contentVersion,
        text = content.renderedText,
        update = context.presentation.textUpdate,
        annotatedText = annotated.text,
        semanticText = content.semanticText,
        textLayoutObserver = textLayoutObserver,
    )
    if (inlinePresentation.placements.isEmpty()) {
        context.revealBackend.Render(
            input = input,
            ledger = context.revealLedger,
            frameClock = context.frameClock,
            modifier = modifier.fillMaxWidth(),
            style = style,
            observer = context.observer,
        )
    } else {
        RenderInlineObjectDrawPhaseText(
            input = input,
            placements = inlinePresentation.placements,
            ledger = context.revealLedger,
            frameClock = context.frameClock,
            modifier = modifier.fillMaxWidth(),
            style = style,
            observer = context.observer,
        )
    }
}

internal fun MarkdownTheme.listMarkerText(
    listKind: MarkdownListKind,
    startNumber: Int,
    itemIndex: Int,
    nestingDepth: Int,
    taskState: TaskListState,
): String = when (taskState) {
    TaskListState.Checked -> checkedTaskMarker
    TaskListState.Unchecked -> uncheckedTaskMarker
    TaskListState.NotTask -> when (listKind) {
        MarkdownListKind.Ordered -> "${startNumber + itemIndex}$orderedListSuffix"
        MarkdownListKind.Unordered -> unorderedListMarkers[
            nestingDepth.mod(unorderedListMarkers.size)
        ]
    }
}

internal fun TextStyle.asListMarkerStyle(): TextStyle = copy(textDirection = TextDirection.Ltr)

private fun MarkdownBlock.firstRevealLeaf(): MarkdownBlock? = when {
    supportsRangeReveal -> this
    else -> childBlocks.firstNotNullOfOrNull { child -> child.firstRevealLeaf() }
}

private fun Modifier.revealChromeWith(
    leaf: MarkdownBlock?,
    context: MarkdownBlockRenderContext,
): Modifier = if (leaf == null) {
    this
} else {
    revealBlockEnterAlpha(
        blockId = leaf.id,
        ledger = context.revealLedger,
        frameClock = context.frameClock,
    )
}

private fun TextStyle.withOptionalColor(color: Color): TextStyle = if (color == Color.Unspecified) {
    this
} else {
    merge(TextStyle(color = color))
}
