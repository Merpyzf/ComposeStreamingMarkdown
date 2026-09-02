package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.zhijian.composestreamingmarkdown.core.InlineEmbeddedContent
import com.zhijian.composestreamingmarkdown.core.InlineTextBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownMathDisplayMode
import com.zhijian.composestreamingmarkdown.core.MathBlock
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import kotlin.math.max
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

@Stable
internal class MarkdownInlineContentPresentation(
    internal val placements: List<InlineMathPlacement>,
)

@Stable
internal class InlineMathPlacement(
    val requestId: MarkdownResourceRequestId,
    val renderedRange: com.zhijian.composestreamingmarkdown.core.RenderedRange,
    val fallbackLayout: TextLayoutResult,
    val widthPx: () -> Float,
    val baselinePx: () -> Float,
    val heightPx: () -> Float,
    val artifact: () -> MathRenderArtifact?,
    val fallbackAlpha: () -> Float,
    val artifactAlpha: () -> Float,
    val isArtifact: () -> Boolean,
    val observer: () -> MarkdownResourceObserver?,
) {
    fun reservedHeightPx(): Float {
        val fallbackHeight = fallbackLayout.size.height.toFloat()
        val fallbackBaseline = fallbackLayout.firstBaseline
        val centerBaselineOffset = fallbackBaseline - fallbackHeight / 2f
        val visualHeight = heightPx()
        val visualBaseline = baselinePx()
        val requiredAbove = 2f * (visualBaseline - centerBaselineOffset)
        val requiredBelow = 2f * (visualHeight - visualBaseline + centerBaselineOffset)
        return maxOf(
            fallbackHeight,
            visualHeight,
            requiredAbove,
            requiredBelow,
        ).coerceAtLeast(1f) + InlineObjectVerticalGuardPx * 2f
    }
}

@Stable
private class MathArtifactPresentation {
    var result by mutableStateOf<MathRenderResult?>(null)
    val progress = Animatable(0f)
    var targetGeneration by mutableLongStateOf(0L)
    var presentedGeneration: Long = 0L

    val artifact: MathRenderArtifact?
        get() = (result as? MathRenderResult.Success)?.artifact

    val fallbackAlpha: Float
        get() = mathFadeThroughAlphas(progress.value).fallback

    val artifactAlpha: Float
        get() = mathFadeThroughAlphas(progress.value).artifact
}

internal data class MathFadeThroughAlphas(val fallback: Float, val artifact: Float)

internal fun mathFadeThroughAlphas(progress: Float): MathFadeThroughAlphas {
    val safeProgress = progress.coerceIn(0f, 1f)
    return MathFadeThroughAlphas(
        fallback = ((FadeThroughSwitch - safeProgress) / FadeThroughSwitch).coerceIn(0f, 1f),
        artifact = ((safeProgress - FadeThroughSwitch) / (1f - FadeThroughSwitch))
            .coerceIn(0f, 1f),
    )
}

@Composable
internal fun rememberMarkdownInlineContent(
    block: InlineTextBlock,
    objects: List<MarkdownInlineObject>,
    context: MarkdownBlockRenderContext,
    style: TextStyle,
): MarkdownInlineContentPresentation {
    val renderer = context.resourceRenderers.mathRenderer
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val textSize = if (style.fontSize.isSpecified) style.fontSize else 16.sp
    val color = style.color.takeIf { it != Color.Unspecified } ?: Color.Black
    val entries = objects.mapNotNull { objectValue ->
        val math = objectValue.content as? InlineEmbeddedContent.Math ?: return@mapNotNull null
        key(objectValue.id) {
            val owner = remember(
                context.resourceLifecycleState.scopeId,
                context.sessionId,
                block.id,
                objectValue.id,
            ) {
                context.resourceLifecycleState.owner(
                    sessionId = context.sessionId,
                    blockId = block.id,
                    localId = "$InlineMathResourcePrefix${objectValue.id}",
                )
            }
            val requestId = remember(owner, math, textSize, color, density) {
                context.resourceLifecycleState.nextRequestId(owner)
            }
            val request = remember(
                requestId,
                block.contentVersion,
                math,
                textSize,
                color,
                density,
            ) {
                MathRenderRequest(
                    requestId = requestId,
                    contentVersion = block.contentVersion,
                    latex = math.latex,
                    displayMode = MarkdownMathDisplayMode.Inline,
                    maxWidthPx = 2048,
                    textSizePx = with(density) { textSize.toPx() },
                    foreground = color,
                    darkTheme = color.luminance() > 0.5f,
                )
            }
            val presentation = rememberMathArtifactPresentation(
                request = request,
                renderer = renderer,
                motionRuntime = context.motionRuntime,
                geometryState = context.geometryState,
                lifecycleState = context.resourceLifecycleState,
                sessionPhase = context.sessionPhase,
                selectionState = context.textSelectionState,
            )
            val fallbackMeasure = remember(math.latex, style, textMeasurer) {
                textMeasurer.measure(
                    text = math.latex,
                    style = style,
                    maxLines = 1,
                )
            }
            val artifact = presentation.artifact
            val widthPx = artifact?.widthPx ?: fallbackMeasure.size.width.coerceAtLeast(1)
            val heightPx = artifact?.heightPx ?: fallbackMeasure.size.height.coerceAtLeast(1)
            val baseline = artifact?.baselinePx ?: fallbackMeasure.firstBaseline
            val latestBaseline = rememberUpdatedState(baseline)
            val latestWidth = rememberUpdatedState(widthPx.toFloat())
            val latestHeight = rememberUpdatedState(heightPx.toFloat())
            val latestArtifact = rememberUpdatedState(artifact)
            val latestIsArtifact = rememberUpdatedState(artifact != null)
            val latestObserver = rememberUpdatedState(context.resourceRenderers.observer)
            val placement = remember(requestId, objectValue.range.start) {
                InlineMathPlacement(
                    requestId = requestId,
                    renderedRange = objectValue.range,
                    fallbackLayout = fallbackMeasure,
                    widthPx = { latestWidth.value },
                    baselinePx = { latestBaseline.value },
                    heightPx = { latestHeight.value },
                    artifact = { latestArtifact.value },
                    fallbackAlpha = {
                        if (latestArtifact.value == null) {
                            1f
                        } else {
                            context.motionRuntime.visualAlpha(
                                animatedAlpha = presentation.fallbackAlpha,
                                settledAlpha = 0f,
                            )
                        }
                    },
                    artifactAlpha = {
                        context.motionRuntime.visualAlpha(
                            animatedAlpha = presentation.artifactAlpha,
                            settledAlpha = if (latestArtifact.value == null) 0f else 1f,
                        )
                    },
                    isArtifact = { latestIsArtifact.value },
                    observer = { latestObserver.value },
                )
            }
            placement
        }
    }
    return remember(entries) {
        MarkdownInlineContentPresentation(placements = entries)
    }
}

@Composable
internal fun RenderMathBlock(block: MathBlock, context: MarkdownBlockRenderContext) {
    val scrollState = rememberGeometryHorizontalScrollState(
        geometryState = context.geometryState,
        sessionId = context.sessionId,
        blockId = block.id,
    )
    BoxWithConstraints(
        modifier = context.modifier
            .fillMaxWidth()
            .streamingHeightEnvelope(context.sessionId, block.id, context.sessionPhase)
            .horizontalScroll(scrollState)
            .revealBlockEnterAlpha(block.id, context.revealLedger, context.frameClock)
            .clearAndSetSemantics {
                text = AnnotatedString(block.semanticText)
            },
    ) {
        val density = LocalDensity.current
        val textSize = if (context.textStyle.fontSize.isSpecified) {
            context.textStyle.fontSize
        } else {
            16.sp
        }
        val color = context.textStyle.color.takeIf { it != Color.Unspecified } ?: Color.Black
        val owner = remember(
            context.resourceLifecycleState.scopeId,
            context.sessionId,
            block.id,
        ) {
            context.resourceLifecycleState.owner(
                sessionId = context.sessionId,
                blockId = block.id,
                localId = BlockMathResourceLocalId,
            )
        }
        val requestId = remember(
            owner,
            block.contentVersion,
            block.latex,
            constraints.maxWidth,
            textSize,
            color,
            density,
        ) {
            context.resourceLifecycleState.nextRequestId(owner)
        }
        val request = remember(
            requestId,
            block.contentVersion,
            block.latex,
            constraints.maxWidth,
            textSize,
            color,
            density,
        ) {
            MathRenderRequest(
                requestId = requestId,
                contentVersion = block.contentVersion,
                latex = block.latex,
                displayMode = MarkdownMathDisplayMode.Block,
                maxWidthPx = constraints.maxWidth.coerceAtLeast(1),
                textSizePx = with(density) { textSize.toPx() },
                foreground = color,
                darkTheme = color.luminance() > 0.5f,
            )
        }
        val presentation = rememberMathArtifactPresentation(
            request = request,
            renderer = context.resourceRenderers.mathRenderer,
            motionRuntime = context.motionRuntime,
            geometryState = context.geometryState,
            lifecycleState = context.resourceLifecycleState,
            sessionPhase = context.sessionPhase,
            selectionState = context.textSelectionState,
        )
        val fallbackTextMeasurer = rememberTextMeasurer()
        val fallbackMeasure = remember(request.latex, context.textStyle, fallbackTextMeasurer) {
            fallbackTextMeasurer.measure(
                text = request.latex,
                style = context.textStyle,
                maxLines = 1,
            )
        }
        MathArtifactVisual(
            request = request,
            presentation = presentation,
            fallbackStyle = context.textStyle,
            fallbackMeasure = fallbackMeasure,
            motionRuntime = context.motionRuntime,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@Composable
private fun rememberMathArtifactPresentation(
    request: MathRenderRequest,
    renderer: MarkdownMathRenderer?,
    motionRuntime: MarkdownMotionRuntime,
    geometryState: MarkdownGeometryState,
    lifecycleState: MarkdownResourceLifecycleState,
    sessionPhase: StreamingSessionPhase,
    selectionState: MarkdownTextSelectionState,
): MathArtifactPresentation {
    val state = remember(request.requestId) { MathArtifactPresentation() }
    val canLoadResources = !sessionPhase.stopsPendingResources()
    if (renderer != null && canLoadResources) {
        RegisterMarkdownResourceRequest(
            state = lifecycleState,
            requestId = request.requestId,
            backend = renderer,
            cancel = renderer::cancel,
        )
    }
    LaunchedEffect(renderer, request.requestId, geometryState, canLoadResources) {
        if (!canLoadResources) return@LaunchedEffect
        state.result = null
        val received = renderer?.render(request)
        if (!lifecycleState.isCurrent(request.requestId)) {
            if (received != null) lifecycleState.recordDiscardedResult(request.requestId)
            return@LaunchedEffect
        }
        if (received is MathRenderResult.Success) {
            // Commit only while both owners are idle. The combined wait avoids selecting again
            // during the previous sequential selection/interaction suspension window.
            snapshotFlow { selectionState.isSelectionActive }
                .combine(geometryState.isUserInteracting) { selected, interacting ->
                    !selected && !interacting
                }
                .first { isSafeToCommit -> isSafeToCommit }
            if (!lifecycleState.isCurrent(request.requestId)) {
                lifecycleState.recordDiscardedResult(request.requestId)
                return@LaunchedEffect
            }
            geometryState.expectMutation(request.blockId, GeometryMutationCause.MathArtifact)
            state.result = received
            state.targetGeneration += 1L
        } else {
            if (received != null) {
                snapshotFlow { selectionState.isSelectionActive }.first { active -> !active }
                if (!lifecycleState.isCurrent(request.requestId)) {
                    lifecycleState.recordDiscardedResult(request.requestId)
                    return@LaunchedEffect
                }
            }
            state.result = received
        }
    }
    LaunchedEffect(
        state.targetGeneration,
        motionRuntime.epoch,
        canLoadResources,
    ) {
        val generation = state.targetGeneration
        if (generation == 0L || state.artifact == null) return@LaunchedEffect
        motionRuntime.refreshSystemDurationScale()
        if (
            !canLoadResources ||
            !motionRuntime.isEnabled ||
            state.presentedGeneration == generation
        ) {
            state.presentedGeneration = generation
            state.progress.snapTo(1f)
            return@LaunchedEffect
        }
        state.presentedGeneration = generation
        state.progress.snapTo(0f)
        // Geometry is committed first. The visual fade starts on the following frame so fallback
        // and artifact always share one final coordinate system.
        withFrameNanos { }
        withFrameNanos { }
        state.progress.animateTo(
            1f,
            tween(
                durationMillis = max(
                    1,
                    MathFadeThroughMillis,
                ),
                easing = ProductEaseOut,
            ),
        )
    }
    return state
}

@Composable
private fun MathArtifactVisual(
    request: MathRenderRequest,
    presentation: MathArtifactPresentation,
    fallbackStyle: TextStyle,
    fallbackMeasure: TextLayoutResult,
    motionRuntime: MarkdownMotionRuntime,
    modifier: Modifier,
) {
    val artifact = presentation.artifact
    val density = LocalDensity.current
    val artifactModifier = if (artifact == null) {
        Modifier
    } else {
        Modifier
            .width(with(density) { artifact.widthPx.toDp() })
            .height(with(density) { artifact.heightPx.toDp() })
    }
    Box(
        modifier = modifier.then(artifactModifier),
        contentAlignment = Alignment.TopStart,
    ) {
        BasicText(
            text = request.latex,
            modifier = Modifier.graphicsLayer {
                alpha = if (artifact == null) {
                    1f
                } else {
                    motionRuntime.visualAlpha(
                        animatedAlpha = presentation.fallbackAlpha,
                        settledAlpha = 0f,
                    )
                }
                translationY =
                    (artifact?.baselinePx ?: fallbackMeasure.firstBaseline) -
                    fallbackMeasure.firstBaseline
            },
            style = fallbackStyle,
            maxLines = 1,
        )
        if (artifact != null) {
            Image(
                bitmap = artifact.image,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = motionRuntime.visualAlpha(
                            animatedAlpha = presentation.artifactAlpha,
                            settledAlpha = 1f,
                        )
                    },
                contentScale = ContentScale.FillBounds,
            )
        }
    }
}

private const val MathFadeThroughMillis = 120
private const val FadeThroughSwitch = 0.35f
private const val InlineMathResourcePrefix = "inline-math:"
private const val BlockMathResourceLocalId = "block-math"
private const val InlineObjectVerticalGuardPx = 1f
