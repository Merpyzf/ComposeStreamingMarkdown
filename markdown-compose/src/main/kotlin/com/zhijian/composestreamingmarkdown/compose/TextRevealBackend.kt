package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

@Stable
interface TextRevealBackend {
    /** Whether this backend exposes Compose-native selectable text in its rendered surface. */
    val textSelectionCapability: TextSelectionCapability
        get() = TextSelectionCapability.Unsupported

    @Composable
    fun Render(
        input: TextRenderInput,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        modifier: Modifier = Modifier,
        style: TextStyle = TextStyle.Default,
        observer: TextRenderObserver? = null,
    )
}

enum class TextSelectionCapability {
    ComposeNative,
    Unsupported,
}

@Immutable
data class TextRenderInput(
    val blockId: BlockId,
    val contentVersion: Long,
    val text: String,
    val update: TextContentUpdate,
    val annotatedText: AnnotatedString = AnnotatedString(text),
    val semanticText: String = text,
    val inlineContent: Map<String, InlineTextContent> = emptyMap(),
    val textLayoutObserver: TextLayoutObserver? = null,
) {
    init {
        require(annotatedText.text == text) {
            "Annotated layout text must have the same UTF-16 content as text"
        }
    }
}

/** Receives real text layouts for geometry anchoring without owning rendering state. */
@Stable
fun interface TextLayoutObserver {
    fun onTextLayout(result: TextLayoutResult)
}

sealed interface TextContentUpdate {
    data object Initial : TextContentUpdate

    @Immutable
    data class Append(val range: RenderedRange) : TextContentUpdate

    data object Replace : TextContentUpdate
    data object Unchanged : TextContentUpdate
}

/**
 * Explicit DynamicLayout candidate for strict-prefix long-paragraph updates.
 *
 * Keep this thin adapter in the same source file as [TextRevealBackend]. With the current
 * Kotlin/Compose toolchain, incrementally recompiling a cross-file Composable override can produce
 * a different changed-mask ABI than a clean build and crash minified Release dispatch with
 * `AbstractMethodError`. The platform implementation remains isolated in its own file.
 */
@Stable
object AndroidDynamicLayoutTextRevealBackend : TextRevealBackend {
    @Composable
    override fun Render(
        input: TextRenderInput,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        modifier: Modifier,
        style: TextStyle,
        observer: TextRenderObserver?,
    ) {
        if (input.inlineContent.isNotEmpty()) {
            DrawPhaseTextRevealBackend.Render(input, ledger, frameClock, modifier, style, observer)
            return
        }
        val blockId = input.blockId
        val contentVersion = input.contentVersion
        val text = input.text
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val viewReference = remember(blockId) { AtomicReference<DynamicRevealTextView?>(null) }
        DisposableEffect(viewReference) {
            onDispose {
                viewReference.getAndSet(null)?.release()
            }
        }
        SideEffect {
            observer?.onComposition()
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.DynamicLayout,
                    event = TextRenderDiagnosticEvent.Composition,
                    textLength = text.length,
                ),
            )
        }

        AndroidView(
            factory = { context ->
                DynamicRevealTextView(context).also(viewReference::set)
            },
            modifier = modifier.clearAndSetSemantics {
                this.text = AnnotatedString(input.semanticText)
            },
            update = { view ->
                val revealActivityVersion = ledger.activityVersion
                view.bind(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    sourceText = text,
                    textUpdate = input.update,
                    ledger = ledger,
                    frameClock = frameClock,
                    style = style,
                    density = density,
                    layoutDirection = layoutDirection,
                    observer = observer,
                )
                view.onRevealActivityChanged(revealActivityVersion)
            },
        )
    }
}

/**
 * Pins one backend for a block's lifetime. Plain text uses DynamicLayout; styles whose visual
 * parity is not yet proven stay on the Compose reference backend without mid-stream switching.
 */
@Stable
object AdaptiveTextRevealBackend : TextRevealBackend {
    @Composable
    override fun Render(
        input: TextRenderInput,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        modifier: Modifier,
        style: TextStyle,
        observer: TextRenderObserver?,
    ) {
        val pinnedBackend = remember(input.blockId, input.inlineContent.isEmpty()) {
            if (input.inlineContent.isEmpty() && supportsDynamicLayoutTextStyle(style)) {
                AndroidDynamicLayoutTextRevealBackend
            } else {
                DrawPhaseTextRevealBackend
            }
        }
        pinnedBackend.Render(
            input = input,
            ledger = ledger,
            frameClock = frameClock,
            modifier = modifier,
            style = style,
            observer = observer,
        )
    }
}

data class TextRenderMetrics(
    val compositionCount: Int,
    val layoutCount: Int,
    val drawCount: Int,
    val lastDrawTextPasses: Int,
)

interface TextRenderObserver {
    fun onComposition() = Unit
    fun onLayout() = Unit
    fun onComposeTextLayout(result: TextLayoutResult) = onLayout()
    fun onDraw(drawTextPasses: Int) = Unit
    fun onDiagnosticSample(sample: TextRenderDiagnosticSample) = Unit
}

/** Visual reference backend retained until an exact candidate passes the release performance gate. */
object DrawPhaseTextRevealBackend : TextRevealBackend {
    override val textSelectionCapability: TextSelectionCapability =
        TextSelectionCapability.ComposeNative

    @Composable
    override fun Render(
        input: TextRenderInput,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        modifier: Modifier,
        style: TextStyle,
        observer: TextRenderObserver?,
    ) {
        val blockId = input.blockId
        val contentVersion = input.contentVersion
        val text = input.text
        val annotatedText = input.annotatedText
        val selectionHitTestRegistry = LocalMarkdownSelectionHitTestRegistry.current
        var layoutSnapshot by remember(blockId) { mutableStateOf<TextLayoutResult?>(null) }
        val pathCache = remember(blockId) { RevealPathCache() }
        val frameBuffer = remember(blockId) { MutableBlockRevealFrame() }
        if (selectionHitTestRegistry != null) {
            DisposableEffect(selectionHitTestRegistry, blockId) {
                onDispose { selectionHitTestRegistry.remove(blockId) }
            }
        }
        SideEffect {
            observer?.onComposition()
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.DrawPhase,
                    event = TextRenderDiagnosticEvent.Composition,
                    textLength = text.length,
                ),
            )
        }

        BasicText(
            text = annotatedText,
            modifier = modifier
                .then(
                    if (selectionHitTestRegistry != null) {
                        Modifier.onGloballyPositioned { coordinates ->
                            selectionHitTestRegistry.updateTextCoordinates(blockId, coordinates)
                        }
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (input.semanticText != text) {
                        Modifier.clearAndSetSemantics {
                            this.text = AnnotatedString(input.semanticText)
                        }
                    } else {
                        Modifier
                    },
                )
                .traceTextMeasure(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    textLength = text.length,
                    backend = TextRenderBackendId.DrawPhase,
                    observer = observer,
                )
                .drawWithCache {
                    val inlineLayerPaint = Paint()
                    val inlineLayerBounds = Rect(0f, 0f, size.width, size.height)
                    fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.drawInlineContent(
                        alpha: Float,
                    ) {
                        val safeAlpha = alpha.coerceIn(0f, 1f)
                        if (safeAlpha >= 1f) {
                            drawContent()
                        } else if (safeAlpha > 0f) {
                            inlineLayerPaint.alpha = safeAlpha
                            drawContext.canvas.saveLayer(inlineLayerBounds, inlineLayerPaint)
                            try {
                                drawContent()
                            } finally {
                                drawContext.canvas.restore()
                            }
                        }
                    }
                    onDrawWithContent {
                        val contentScope = this
                        val layout = layoutSnapshot
                        val frame = ledger.populateFrame(
                            blockId = blockId,
                            textLength = text.length,
                            nowMillis = frameClock.nowMillis,
                            destination = frameBuffer,
                        )
                        var passes = 0
                        TextRenderTrace.section(TextRenderTrace.TextDraw) {
                            when {
                                frame.isFullyVisible -> {
                                    passes = 1
                                    drawContent()
                                }

                                layout?.layoutInput?.text?.text != text -> Unit
                                frame.rangeCount == 0 -> {
                                    passes = 1
                                    if (input.inlineContent.isEmpty()) {
                                        drawText(requireNotNull(layout), alpha = frame.blockAlpha)
                                    } else {
                                        contentScope.drawInlineContent(frame.blockAlpha)
                                    }
                                }

                                else -> {
                                    val exactLayout = requireNotNull(layout)
                                    val snapshot = pathCache.snapshotFor(exactLayout, frame)
                                    clipPath(snapshot.combinedPath, clipOp = ClipOp.Difference) {
                                        if (input.inlineContent.isEmpty()) {
                                            drawText(exactLayout, alpha = frame.blockAlpha)
                                        } else {
                                            contentScope.drawInlineContent(frame.blockAlpha)
                                        }
                                    }
                                    passes = 1
                                    repeat(frame.rangeCount) { index ->
                                        val alpha = frame.alphaAt(index)
                                        if (alpha > 0f && frame.blockAlpha > 0f) {
                                            clipPath(snapshot.entries[index].path) {
                                                if (input.inlineContent.isEmpty()) {
                                                    drawText(
                                                        exactLayout,
                                                        alpha = alpha * frame.blockAlpha,
                                                    )
                                                } else {
                                                    contentScope.drawInlineContent(
                                                        alpha * frame.blockAlpha,
                                                    )
                                                }
                                            }
                                            passes += 1
                                        }
                                    }
                                }
                            }
                        }
                        observer?.onDraw(passes)
                        observer?.onDiagnosticSample(
                            TextRenderDiagnosticSample(
                                blockId = blockId,
                                contentVersion = contentVersion,
                                backend = TextRenderBackendId.DrawPhase,
                                event = TextRenderDiagnosticEvent.Draw,
                                textLength = text.length,
                                activeRangeCount = frame.rangeCount,
                                textDrawPasses = passes,
                            ),
                        )
                    }
                },
            style = style,
            inlineContent = input.inlineContent,
            onTextLayout = { result ->
                if (layoutSnapshot.representsSameTextLayout(result)) return@BasicText
                layoutSnapshot = result
                pathCache.invalidate()
                selectionHitTestRegistry?.updateTextLayout(blockId, result)
                input.textLayoutObserver?.onTextLayout(result)
                observer?.onComposeTextLayout(result)
            },
        )
    }
}

/**
 * Pixel-exact draw-phase candidate that records only the active reveal band per layout revision.
 *
 * Range alpha and clipping remain identical to [DrawPhaseTextRevealBackend]; animation frames only
 * replay the recorded commands. The stable region still uses the reference draw path. Keep this
 * explicit for diagnostics until pixel, integrated frame-time, and memory gates pass.
 */
object RecordedDrawPhaseTextRevealBackend : TextRevealBackend {
    override val textSelectionCapability: TextSelectionCapability =
        TextSelectionCapability.ComposeNative

    @Composable
    override fun Render(
        input: TextRenderInput,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        modifier: Modifier,
        style: TextStyle,
        observer: TextRenderObserver?,
    ) {
        if (input.inlineContent.isNotEmpty()) {
            DrawPhaseTextRevealBackend.Render(input, ledger, frameClock, modifier, style, observer)
            return
        }
        val blockId = input.blockId
        val contentVersion = input.contentVersion
        val text = input.text
        val annotatedText = input.annotatedText
        val selectionHitTestRegistry = LocalMarkdownSelectionHitTestRegistry.current
        var layoutSnapshot by remember(blockId) { mutableStateOf<TextLayoutResult?>(null) }
        val pathCache = remember(blockId) { RevealPathCache() }
        val frameBuffer = remember(blockId) { MutableBlockRevealFrame() }
        val recordedText = rememberGraphicsLayer()
        val recordedState = remember(blockId, recordedText) { RecordedDrawState() }
        val attributionMode = remember(blockId) { recordedAttributionMode() }
        val generationTelemetry = remember(blockId, observer) {
            recordedGenerationTelemetry(isObserverInstalled = observer != null)
        }
        DisposableEffect(recordedState, generationTelemetry) {
            onDispose {
                generationTelemetry?.recordGenerationRetired(
                    recordedState.clearReferences(),
                )
            }
        }
        if (selectionHitTestRegistry != null) {
            DisposableEffect(selectionHitTestRegistry, blockId) {
                onDispose { selectionHitTestRegistry.remove(blockId) }
            }
        }
        SideEffect {
            observer?.onComposition()
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.RecordedDrawPhase,
                    event = TextRenderDiagnosticEvent.Composition,
                    textLength = text.length,
                ),
            )
        }

        BasicText(
            text = annotatedText,
            modifier = modifier
                .then(
                    if (selectionHitTestRegistry != null) {
                        Modifier.onGloballyPositioned { coordinates ->
                            selectionHitTestRegistry.updateTextCoordinates(blockId, coordinates)
                        }
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (input.semanticText != text) {
                        Modifier.clearAndSetSemantics {
                            this.text = AnnotatedString(input.semanticText)
                        }
                    } else {
                        Modifier
                    },
                )
                .traceTextMeasure(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    textLength = text.length,
                    backend = TextRenderBackendId.RecordedDrawPhase,
                    observer = observer,
                )
                .drawWithCache {
                    val alphaPaint = Paint()
                    onDrawWithContent {
                        val layout = layoutSnapshot
                        val nowMillis = frameClock.nowMillis
                        val frameEpoch = frameClock.frameEpoch
                        val frame = ledger.populateFrame(
                            blockId = blockId,
                            textLength = text.length,
                            nowMillis = nowMillis,
                            destination = frameBuffer,
                        )
                        var freshTextPasses = 0
                        var recordPasses = 0
                        var replayPasses = 0
                        var clearPasses = 0
                        var bandAreaPx = recordedState.recordedBand?.areaPx ?: 0L

                        fun clearRecordedText() {
                            if (!recordedState.hasNonEmptyRecord) {
                                generationTelemetry?.recordGenerationRetired(
                                    recordedState.clearReferences(),
                                )
                                return
                            }
                            recordedText.alpha = 1f
                            recordedText.topLeft = IntOffset.Zero
                            TextRenderTrace.section(RECORDED_CLEAR_TRACE) {
                                recordedText.record(
                                    density = this,
                                    layoutDirection = layoutDirection,
                                    size = IntSize(1, 1),
                                ) {}
                            }
                            generationTelemetry?.recordGenerationRetired(
                                recordedState.clearReferences(),
                            )
                            clearPasses += 1
                            bandAreaPx = 0L
                        }

                        fun drawStableText(
                            exactLayout: TextLayoutResult,
                            snapshot: RevealPathSnapshot,
                        ) {
                            TextRenderTrace.section(RECORDED_STABLE_DRAW_TRACE) {
                                clipPath(snapshot.combinedPath, clipOp = ClipOp.Difference) {
                                    drawText(exactLayout, alpha = frame.blockAlpha)
                                }
                            }
                            freshTextPasses += 1
                        }

                        fun drawReference(
                            exactLayout: TextLayoutResult,
                            snapshot: RevealPathSnapshot,
                        ) {
                            drawStableText(exactLayout, snapshot)
                            repeat(frame.rangeCount) { index ->
                                val alpha = frame.alphaAt(index) * frame.blockAlpha
                                if (alpha <= 0f) return@repeat
                                clipPath(snapshot.entries[index].path) {
                                    drawText(exactLayout, alpha = alpha)
                                }
                                freshTextPasses += 1
                            }
                        }

                        TextRenderTrace.section(TextRenderTrace.TextDraw) {
                            when {
                                frame.isFullyVisible -> {
                                    clearRecordedText()
                                    freshTextPasses = 1
                                    drawContent()
                                }
                                layout?.layoutInput?.text?.text != text -> {
                                    // Never replay a display list captured from stale text. BasicText
                                    // may already own the new text while its matching public layout
                                    // callback is still pending. Drawing that content would ignore
                                    // per-range alpha, so match the reference backend's empty draw.
                                    generationTelemetry?.recordGenerationRetired(
                                        recordedState.invalidateGeneration(),
                                    )
                                }
                                else -> {
                                    val exactLayout = requireNotNull(layout)
                                    if (frame.rangeCount == 0) {
                                        clearRecordedText()
                                        freshTextPasses = 1
                                        drawText(exactLayout, alpha = frame.blockAlpha)
                                    } else {
                                        val snapshot = pathCache.snapshotFor(exactLayout, frame)
                                        val requestedBand = snapshot.recordedBand
                                        bandAreaPx = requestedBand?.areaPx ?: 0L
                                        if (requestedBand == null) {
                                            generationTelemetry?.recordGenerationRetired(
                                                recordedState.invalidateGeneration(),
                                            )
                                            drawReference(exactLayout, snapshot)
                                        } else if (attributionMode == RecordedAttributionMode.Direct) {
                                            // Benchmark-only attribution: preserve the exact reference
                                            // pixels while removing all GraphicsLayer record/replay work.
                                            // The path band is still needed to reproduce the reference
                                            // clipping order, but it is not an offscreen/recorded surface.
                                            bandAreaPx = 0L
                                            generationTelemetry?.recordDirectAttributionFrame()
                                            generationTelemetry?.recordGenerationRetired(
                                                recordedState.invalidateGeneration(),
                                            )
                                            drawReference(exactLayout, snapshot)
                                        } else {
                                            val retiredBefore = recordedState.promotion
                                                .completedSingleUseGenerationCount
                                            val promotionAction = recordedState.promotion.nextFrame(
                                                layoutIdentity = exactLayout,
                                                contentVersion = contentVersion,
                                                rangeBandGeneration = snapshot.generation,
                                                frameStamp = frameEpoch,
                                            )
                                            generationTelemetry?.recordPromotionFrame(
                                                action = promotionAction,
                                                generation =
                                                    recordedState.promotion.currentGeneration,
                                                retiredGenerationCount =
                                                    recordedState.promotion
                                                        .completedSingleUseGenerationCount -
                                                        retiredBefore,
                                            )
                                            when (promotionAction) {
                                                RecordedPromotionAction.DirectFirstFrame,
                                                RecordedPromotionAction.DirectSameFrame,
                                                -> {
                                                    // A layer from an older generation may remain
                                                    // retained until overwrite/release, but it is
                                                    // never replayed for this generation.
                                                    recordedState.recordedGeneration = null
                                                    drawReference(exactLayout, snapshot)
                                                }

                                                RecordedPromotionAction.Promote -> {
                                                    recordedText.alpha = 1f
                                                    TextRenderTrace.section(RECORDED_RECORD_TRACE) {
                                                        recordedText.record(
                                                            density = this,
                                                            layoutDirection = layoutDirection,
                                                            size = requestedBand.size,
                                                        ) {
                                                            clipRect(
                                                                left = 0f,
                                                                top = 0f,
                                                                right = size.width,
                                                                bottom = size.height,
                                                            ) {
                                                                translate(
                                                                    left = -requestedBand.left.toFloat(),
                                                                    top = -requestedBand.top.toFloat(),
                                                                ) {
                                                                    drawText(exactLayout)
                                                                }
                                                            }
                                                        }
                                                    }
                                                    generationTelemetry?.recordDisplayListRecord(
                                                        recordedState.promotion.currentGeneration,
                                                    )
                                                    recordedText.topLeft = requestedBand.topLeft
                                                    recordedState.hasNonEmptyRecord = true
                                                    recordedState.recordedGeneration =
                                                        recordedState.promotion.currentGeneration
                                                    recordedState.recordedBand = requestedBand
                                                    recordPasses += 1
                                                    freshTextPasses += 1
                                                }

                                                RecordedPromotionAction.Replay -> Unit
                                            }

                                            if (
                                                recordedState.recordedGeneration
                                                    ?.matches(
                                                        layoutIdentity = exactLayout,
                                                        contentVersion = contentVersion,
                                                        rangeBandGeneration = snapshot.generation,
                                                    ) == true
                                            ) {
                                                drawStableText(exactLayout, snapshot)
                                                TextRenderTrace.section(RECORDED_REPLAY_TRACE) {
                                                    repeat(frame.rangeCount) { index ->
                                                        val alpha = frame.alphaAt(index) *
                                                            frame.blockAlpha
                                                        if (alpha <= 0f) return@repeat
                                                        val bounds = snapshot.entries[index].bounds
                                                        clipPath(snapshot.entries[index].path) {
                                                            val safeAlpha = alpha.coerceIn(0f, 1f)
                                                            if (safeAlpha >= 1f) {
                                                                drawLayer(recordedText)
                                                            } else {
                                                                TextRenderTrace.section(
                                                                    RECORDED_ALPHA_LAYER_TRACE,
                                                                ) {
                                                                    alphaPaint.alpha = safeAlpha
                                                                    drawContext.canvas.saveLayer(
                                                                        bounds,
                                                                        alphaPaint,
                                                                    )
                                                                    try {
                                                                        drawLayer(recordedText)
                                                                    } finally {
                                                                        drawContext.canvas.restore()
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        replayPasses += 1
                                                    }
                                                }
                                                if (promotionAction == RecordedPromotionAction.Replay) {
                                                    generationTelemetry?.recordAttributedReplay()
                                                }
                                                bandAreaPx = recordedState.recordedBand?.areaPx ?: 0L
                                            } else if (
                                                promotionAction == RecordedPromotionAction.Replay
                                            ) {
                                                // Fail closed if draw-owned state and the promotion
                                                // tracker ever diverge: exact direct draw is safe;
                                                // replaying an older layer is not.
                                                generationTelemetry?.recordUnattributedReplay()
                                                drawReference(exactLayout, snapshot)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        observer?.onDraw(freshTextPasses)
                        observer?.onDiagnosticSample(
                            TextRenderDiagnosticSample(
                                blockId = blockId,
                                contentVersion = contentVersion,
                                backend = TextRenderBackendId.RecordedDrawPhase,
                                event = TextRenderDiagnosticEvent.Draw,
                                textLength = text.length,
                                activeRangeCount = frame.rangeCount,
                                textDrawPasses = freshTextPasses,
                                displayListRecordPasses = recordPasses,
                                displayListReplayPasses = replayPasses,
                                offscreenAreaPx = bandAreaPx,
                                layoutWidthPx = layout?.size?.width ?: 0,
                                layoutHeightPx = layout?.size?.height ?: 0,
                            ),
                        )
                        if (clearPasses > 0) {
                            observer?.onDiagnosticSample(
                                TextRenderDiagnosticSample(
                                    blockId = blockId,
                                    contentVersion = contentVersion,
                                    backend = TextRenderBackendId.RecordedDrawPhase,
                                    event = TextRenderDiagnosticEvent.Release,
                                    textLength = text.length,
                                    // A 1x1 empty re-record is the release operation. Reuse the
                                    // existing record counter to keep this diagnostic API stable.
                                    displayListRecordPasses = clearPasses,
                                ),
                            )
                        }
                    }
                },
            style = style,
            onTextLayout = { result ->
                if (layoutSnapshot.representsSameTextLayout(result)) return@BasicText
                layoutSnapshot = result
                pathCache.invalidate()
                selectionHitTestRegistry?.updateTextLayout(blockId, result)
                input.textLayoutObserver?.onTextLayout(result)
                observer?.onComposeTextLayout(result)
            },
        )
    }
}

/** Exact-alpha masking candidate. It remains opt-in until visual and performance gates pass. */
object ExactMaskDrawPhaseTextRevealBackend : TextRevealBackend {
    override val textSelectionCapability: TextSelectionCapability =
        TextSelectionCapability.ComposeNative

    @Composable
    override fun Render(
        input: TextRenderInput,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        modifier: Modifier,
        style: TextStyle,
        observer: TextRenderObserver?,
    ) {
        if (input.inlineContent.isNotEmpty()) {
            DrawPhaseTextRevealBackend.Render(input, ledger, frameClock, modifier, style, observer)
            return
        }
        val blockId = input.blockId
        val contentVersion = input.contentVersion
        val text = input.text
        val annotatedText = input.annotatedText
        val selectionHitTestRegistry = LocalMarkdownSelectionHitTestRegistry.current
        var layoutSnapshot by remember(blockId) { mutableStateOf<TextLayoutResult?>(null) }
        val pathCache = remember(blockId) { RevealPathCache() }
        if (selectionHitTestRegistry != null) {
            DisposableEffect(selectionHitTestRegistry, blockId) {
                onDispose { selectionHitTestRegistry.remove(blockId) }
            }
        }

        SideEffect {
            observer?.onComposition()
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.ExactMaskDrawPhase,
                    event = TextRenderDiagnosticEvent.Composition,
                    textLength = text.length,
                ),
            )
        }

        BasicText(
            text = annotatedText,
            modifier = modifier
                .then(
                    if (selectionHitTestRegistry != null) {
                        Modifier.onGloballyPositioned { coordinates ->
                            selectionHitTestRegistry.updateTextCoordinates(blockId, coordinates)
                        }
                    } else {
                        Modifier
                    },
                )
                .traceTextMeasure(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    textLength = text.length,
                    backend = TextRenderBackendId.ExactMaskDrawPhase,
                    observer = observer,
                )
                .drawWithCache {
                    val offscreenPaint = Paint()
                    val revealMaskPaint = Paint().apply {
                        color = Color.White
                        blendMode = BlendMode.DstIn
                        isAntiAlias = true
                    }
                    onDrawWithContent {
                        val layout = layoutSnapshot
                        val snapshotMatchesText = layout?.layoutInput?.text?.text == text
                        val frame = ledger.frame(blockId, text.length, frameClock.nowMillis)
                        var textDrawPasses = 0
                        var maskPathPasses = 0
                        var offscreenAreaPx = 0L

                        TextRenderTrace.section(TextRenderTrace.TextDraw) {
                            when {
                                frame.isFullyVisible -> {
                                    textDrawPasses = 1
                                    drawContent()
                                }

                                layout == null || !snapshotMatchesText -> {
                                    // Never flash final content before its matching layout exists.
                                }

                                frame.ranges.isEmpty() -> {
                                    textDrawPasses = 1
                                    drawText(layout, alpha = frame.blockAlpha)
                                }

                                else -> {
                                    val snapshot = pathCache.snapshotFor(layout, frame.ranges)
                                    clipPath(snapshot.combinedPath, clipOp = ClipOp.Difference) {
                                        drawText(layout, alpha = frame.blockAlpha)
                                    }
                                    textDrawPasses = 1

                                    TextRenderTrace.section(TextRenderTrace.RevealMask) {
                                        snapshot.tiles.forEach { tile ->
                                            if (tile.pathIndices.none { frame.ranges[it].alpha > 0f }) {
                                                return@forEach
                                            }
                                            drawContext.canvas.saveLayer(tile.bounds, offscreenPaint)
                                            try {
                                                clipRect(
                                                    left = tile.bounds.left,
                                                    top = tile.bounds.top,
                                                    right = tile.bounds.right,
                                                    bottom = tile.bounds.bottom,
                                                ) {
                                                    clipPath(snapshot.combinedPath) {
                                                        drawText(layout, alpha = frame.blockAlpha)
                                                    }
                                                    textDrawPasses += 1
                                                    tile.pathIndices.forEach { pathIndex ->
                                                        val rangeAlpha = frame.ranges[pathIndex]
                                                        revealMaskPaint.alpha = rangeAlpha.alpha
                                                        drawContext.canvas.drawPath(
                                                            snapshot.entries[pathIndex].path,
                                                            revealMaskPaint,
                                                        )
                                                        maskPathPasses += 1
                                                    }
                                                }
                                            } finally {
                                                drawContext.canvas.restore()
                                            }
                                            offscreenAreaPx += tile.areaPx
                                        }
                                    }
                                }
                            }
                        }

                        observer?.onDraw(textDrawPasses)
                        observer?.onDiagnosticSample(
                            TextRenderDiagnosticSample(
                                blockId = blockId,
                                contentVersion = contentVersion,
                                backend = TextRenderBackendId.ExactMaskDrawPhase,
                                event = TextRenderDiagnosticEvent.Draw,
                                textLength = text.length,
                                activeRangeCount = frame.ranges.size,
                                textDrawPasses = textDrawPasses,
                                maskPathPasses = maskPathPasses,
                                offscreenAreaPx = offscreenAreaPx,
                            ),
                        )
                    }
                },
            style = style,
            onTextLayout = { result ->
                if (layoutSnapshot.representsSameTextLayout(result)) return@BasicText
                layoutSnapshot = result
                pathCache.invalidate()
                selectionHitTestRegistry?.updateTextLayout(blockId, result)
                input.textLayoutObserver?.onTextLayout(result)
                observer?.onComposeTextLayout(result)
            },
        )
    }
}

private class RevealPathCache {
    private var layout: TextLayoutResult? = null
    private var rangeStarts = IntArray(0)
    private var rangeEnds = IntArray(0)
    private var rangeCount = 0
    private var generation = 0L
    private var snapshot: RevealPathSnapshot = RevealPathSnapshot.Empty

    fun snapshotFor(
        result: TextLayoutResult,
        requestedRanges: List<RevealRangeAlpha>,
    ): RevealPathSnapshot {
        if (matches(result, requestedRanges.size) { index -> requestedRanges[index].range }) {
            return snapshot
        }
        return rebuild(result, requestedRanges.size) { index -> requestedRanges[index].range }
    }

    fun snapshotFor(
        result: TextLayoutResult,
        frame: MutableBlockRevealFrame,
    ): RevealPathSnapshot {
        if (
            layout === result &&
            rangeCount == frame.rangeCount &&
            (0 until rangeCount).all { index ->
                rangeStarts[index] == frame.startAt(index) &&
                    rangeEnds[index] == frame.endAt(index)
            }
        ) {
            return snapshot
        }
        return rebuild(result, frame.rangeCount) { index ->
            RenderedRange(frame.startAt(index), frame.endAt(index))
        }
    }

    private inline fun matches(
        result: TextLayoutResult,
        requestedCount: Int,
        rangeAt: (Int) -> RenderedRange,
    ): Boolean = layout === result && rangeCount == requestedCount &&
        (0 until requestedCount).all { index ->
            val range = rangeAt(index)
            rangeStarts[index] == range.start && rangeEnds[index] == range.endExclusive
        }

    private inline fun rebuild(
        result: TextLayoutResult,
        requestedCount: Int,
        rangeAt: (Int) -> RenderedRange,
    ): RevealPathSnapshot {
        layout = result
        ensureRangeCapacity(requestedCount)
        rangeCount = requestedCount
        val entries = List(requestedCount) { index ->
            val range = rangeAt(index)
            rangeStarts[index] = range.start
            rangeEnds[index] = range.endExclusive
            val path = result.getPathForRange(range.start, range.endExclusive)
            RevealPathEntry(range, path, path.getBounds())
        }
        val combinedPath = Path().apply { entries.forEach { addPath(it.path) } }
        generation = if (generation == Long.MAX_VALUE) Long.MAX_VALUE else generation + 1L
        snapshot = RevealPathSnapshot(
            generation = generation,
            entries = entries,
            combinedPath = combinedPath,
            tiles = buildRevealTiles(entries, result.size.width.toFloat(), result.size.height.toFloat()),
            recordedBand = calculateRecordedTextBand(
                bounds = entries.map(RevealPathEntry::bounds),
                layoutSize = result.size,
            ),
        )
        return snapshot
    }

    private fun ensureRangeCapacity(required: Int) {
        if (required <= rangeStarts.size) return
        val nextSize = maxOf(required, (rangeStarts.size * 2).coerceAtLeast(8))
        rangeStarts = rangeStarts.copyOf(nextSize)
        rangeEnds = rangeEnds.copyOf(nextSize)
    }

    fun invalidate() {
        layout = null
        rangeCount = 0
        snapshot = RevealPathSnapshot.Empty
    }
}

private data class RevealPathSnapshot(
    val generation: Long,
    val entries: List<RevealPathEntry>,
    val combinedPath: Path,
    val tiles: List<RevealMaskTile>,
    val recordedBand: RecordedTextBand?,
) {
    companion object {
        val Empty = RevealPathSnapshot(0L, emptyList(), Path(), emptyList(), null)
    }
}

/** Draw-owned state must outlive drawWithCache rebuilds while the GraphicsLayer still exists. */
private class RecordedDrawState {
    var hasNonEmptyRecord: Boolean = false
    var recordedGeneration: RecordedPromotionGeneration? = null
    var recordedBand: RecordedTextBand? = null
    val promotion = RecordedPromotionTracker()

    fun invalidateGeneration(): Int {
        val retired = promotion.finishGeneration()
        recordedGeneration = null
        return retired
    }

    fun clearReferences(): Int {
        val retired = promotion.finishGeneration()
        hasNonEmptyRecord = false
        recordedGeneration = null
        recordedBand = null
        return retired
    }
}

/** Exact generation counters are installed only by the benchmark observer-on process. */
internal class RecordedGenerationTelemetry(
    private val counters: AtomicLongArray,
) {
    private var activeGeneration: RecordedPromotionGeneration? = null
    private var hasPromotionAction = false
    private var actualRecordsForGeneration = 0L

    fun recordDirectAttributionFrame() {
        counters.incrementAndGet(RecordedGenerationEligibleFrames)
        counters.incrementAndGet(RecordedGenerationDirectFrames)
    }

    fun recordPromotionFrame(
        action: RecordedPromotionAction,
        generation: RecordedPromotionGeneration?,
        retiredGenerationCount: Long,
    ) {
        counters.incrementAndGet(RecordedGenerationEligibleFrames)
        recordSingleUseRetired(retiredGenerationCount)
        when (action) {
            RecordedPromotionAction.DirectFirstFrame -> {
                activeGeneration = generation
                hasPromotionAction = false
                actualRecordsForGeneration = 0L
                counters.incrementAndGet(RecordedGenerationFirstDirectFrames)
            }

            RecordedPromotionAction.DirectSameFrame -> Unit
            RecordedPromotionAction.Promote -> {
                if (activeGeneration !== generation) {
                    activeGeneration = generation
                    actualRecordsForGeneration = 0L
                }
                hasPromotionAction = true
                counters.incrementAndGet(RecordedGenerationPromoted)
            }

            RecordedPromotionAction.Replay -> Unit
        }
    }

    /** Records a completed non-empty GraphicsLayer record, not merely a planned promotion. */
    fun recordDisplayListRecord(generation: RecordedPromotionGeneration?) {
        if (activeGeneration !== generation || generation == null) {
            activeGeneration = generation
            hasPromotionAction = false
            actualRecordsForGeneration = 0L
        }
        actualRecordsForGeneration += 1L
        if (hasPromotionAction && actualRecordsForGeneration == 1L) {
            counters.incrementAndGet(RecordedGenerationPromotionRecords)
        } else {
            counters.incrementAndGet(RecordedGenerationPostPromotionRecords)
        }
        counters.updateRecordedGenerationMaximum(
            RecordedGenerationMaximumPromotions,
            actualRecordsForGeneration,
        )
    }

    fun recordAttributedReplay() {
        counters.incrementAndGet(RecordedGenerationAttributedReplays)
    }

    fun recordUnattributedReplay() {
        counters.incrementAndGet(RecordedGenerationUnattributedReplays)
    }

    fun recordGenerationRetired(count: Int) {
        recordSingleUseRetired(count.toLong())
        activeGeneration = null
        hasPromotionAction = false
        actualRecordsForGeneration = 0L
    }

    private fun recordSingleUseRetired(count: Long) {
        if (count > 0L) counters.addAndGet(RecordedGenerationSingleUse, count)
    }

    internal fun snapshot(): RecordedGenerationTelemetrySnapshot =
        RecordedGenerationTelemetrySnapshot(
            promotedGenerations = counters.get(RecordedGenerationPromoted),
            promotionRecords = counters.get(RecordedGenerationPromotionRecords),
            postPromotionRecords = counters.get(RecordedGenerationPostPromotionRecords),
            maximumRecordsPerGeneration =
                counters.get(RecordedGenerationMaximumPromotions),
        )
}

internal data class RecordedGenerationTelemetrySnapshot(
    val promotedGenerations: Long,
    val promotionRecords: Long,
    val postPromotionRecords: Long,
    val maximumRecordsPerGeneration: Long,
)

private fun recordedGenerationTelemetry(
    isObserverInstalled: Boolean,
): RecordedGenerationTelemetry? {
    if (!isObserverInstalled) return null
    val counters = System.getProperties()[RECORDED_GENERATION_TELEMETRY_PROPERTY]
        as? AtomicLongArray ?: return null
    return counters.takeIf { it.length() >= RecordedGenerationTelemetryFieldCount }
        ?.let(::RecordedGenerationTelemetry)
}

private fun AtomicLongArray.updateRecordedGenerationMaximum(index: Int, value: Long) {
    while (true) {
        val previous = get(index)
        if (previous >= value || compareAndSet(index, previous, value)) return
    }
}

private enum class RecordedAttributionMode {
    Promotion,
    Direct,
}

private fun recordedAttributionMode(): RecordedAttributionMode =
    if (System.getProperty(RECORDED_ATTRIBUTION_PROPERTY) == RECORDED_ATTRIBUTION_DIRECT_WIRE) {
        RecordedAttributionMode.Direct
    } else {
        RecordedAttributionMode.Promotion
    }

internal enum class RecordedPromotionAction {
    DirectFirstFrame,
    DirectSameFrame,
    Promote,
    Replay,
}

internal class RecordedPromotionGeneration internal constructor(
    private val layoutIdentity: Any,
    val contentVersion: Long,
    val rangeBandGeneration: Long,
) {
    fun matches(
        layoutIdentity: Any,
        contentVersion: Long,
        rangeBandGeneration: Long,
    ): Boolean =
        this.layoutIdentity === layoutIdentity &&
            this.contentVersion == contentVersion &&
            this.rangeBandGeneration == rangeBandGeneration
}

/**
 * Promotes only after one generation survives into a strictly newer shared frame epoch.
 * Repeated draw callbacks in the same VSYNC therefore remain on the exact direct path.
 */
internal class RecordedPromotionTracker {
    var currentGeneration: RecordedPromotionGeneration? = null
        private set
    var completedSingleUseGenerationCount: Long = 0L
        private set
    private var firstSeenFrameStamp = Long.MIN_VALUE
    private var isPromoted = false

    fun nextFrame(
        layoutIdentity: Any,
        contentVersion: Long,
        rangeBandGeneration: Long,
        frameStamp: Long,
    ): RecordedPromotionAction {
        val current = currentGeneration
        if (
            current == null ||
            !current.matches(layoutIdentity, contentVersion, rangeBandGeneration)
        ) {
            if (current != null && !isPromoted) completedSingleUseGenerationCount += 1L
            val next = RecordedPromotionGeneration(
                layoutIdentity = layoutIdentity,
                contentVersion = contentVersion,
                rangeBandGeneration = rangeBandGeneration,
            )
            currentGeneration = next
            firstSeenFrameStamp = frameStamp
            isPromoted = false
            return RecordedPromotionAction.DirectFirstFrame
        }

        return when {
            isPromoted -> RecordedPromotionAction.Replay
            frameStamp > firstSeenFrameStamp -> {
                isPromoted = true
                RecordedPromotionAction.Promote
            }
            else -> RecordedPromotionAction.DirectSameFrame
        }
    }

    /** Returns one when an unpromoted generation is retired. */
    fun finishGeneration(): Int {
        val completedSingleUseGenerations = if (currentGeneration != null && !isPromoted) 1 else 0
        completedSingleUseGenerationCount += completedSingleUseGenerations
        currentGeneration = null
        firstSeenFrameStamp = Long.MIN_VALUE
        isPromoted = false
        return completedSingleUseGenerations
    }
}

internal data class RecordedTextBand(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    init {
        require(left < right && top < bottom)
    }

    val size: IntSize
        get() = IntSize(right - left, bottom - top)

    val topLeft: IntOffset
        get() = IntOffset(left, top)

    val areaPx: Long
        get() = size.width.toLong() * size.height.toLong()

    fun contains(other: RecordedTextBand): Boolean =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    fun union(other: RecordedTextBand): RecordedTextBand = RecordedTextBand(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )
}

internal fun calculateRecordedTextBand(
    bounds: List<Rect>,
    layoutSize: IntSize,
): RecordedTextBand? {
    if (layoutSize.width <= 0 || layoutSize.height <= 0) return null
    val visibleBounds = bounds.filter { bound ->
        bound.left.isFinite() && bound.top.isFinite() &&
            bound.right.isFinite() && bound.bottom.isFinite() &&
            bound.width > 0f && bound.height > 0f
    }
    if (visibleBounds.isEmpty()) return null

    val left = (floor(visibleBounds.minOf(Rect::left)).toInt() - 1)
        .coerceIn(0, layoutSize.width)
    val top = (floor(visibleBounds.minOf(Rect::top)).toInt() - 1)
        .coerceIn(0, layoutSize.height)
    val right = (ceil(visibleBounds.maxOf(Rect::right)).toInt() + 1)
        .coerceIn(0, layoutSize.width)
    val bottom = (ceil(visibleBounds.maxOf(Rect::bottom)).toInt() + 1)
        .coerceIn(0, layoutSize.height)
    if (left >= right || top >= bottom) return null
    return RecordedTextBand(left, top, right, bottom)
}

private data class RevealPathEntry(
    val range: RenderedRange,
    val path: Path,
    val bounds: Rect,
)

private data class RevealMaskTile(
    val bounds: Rect,
    val pathIndices: IntArray,
) {
    val areaPx: Long
        get() = ceil(bounds.width).toLong() * ceil(bounds.height).toLong()
}

private fun buildRevealTiles(
    entries: List<RevealPathEntry>,
    layoutWidth: Float,
    layoutHeight: Float,
): List<RevealMaskTile> {
    val visibleEntries = entries.withIndex().filter { indexed ->
        indexed.value.bounds.width > 0f && indexed.value.bounds.height > 0f
    }
    if (visibleEntries.isEmpty()) return emptyList()

    val left = floor(visibleEntries.minOf { it.value.bounds.left }).coerceAtLeast(0f)
    val right = ceil(visibleEntries.maxOf { it.value.bounds.right }).coerceAtMost(layoutWidth)
    val top = floor(visibleEntries.minOf { it.value.bounds.top }).coerceAtLeast(0f)
    val bottom = ceil(visibleEntries.maxOf { it.value.bounds.bottom }).coerceAtMost(layoutHeight)
    if (right <= left || bottom <= top) return emptyList()

    return buildList {
        var tileTop = top
        while (tileTop < bottom) {
            val tileBottom = min(tileTop + MAX_REVEAL_MASK_TILE_HEIGHT_PX, bottom)
            val tileBounds = Rect(left, tileTop, right, tileBottom)
            val indices = visibleEntries.asSequence()
                .filter { it.value.bounds.intersects(tileBounds) }
                .map { it.index }
                .toList()
                .toIntArray()
            if (indices.isNotEmpty()) add(RevealMaskTile(tileBounds, indices))
            tileTop = tileBottom
        }
    }
}

private fun TextLayoutResult?.representsSameTextLayout(candidate: TextLayoutResult): Boolean =
    this != null &&
        multiParagraph === candidate.multiParagraph &&
        layoutInput == candidate.layoutInput &&
        size == candidate.size

private fun Rect.intersects(other: Rect): Boolean =
    left < other.right && other.left < right && top < other.bottom && other.top < bottom

private fun Modifier.traceTextMeasure(
    blockId: BlockId,
    contentVersion: Long,
    textLength: Int,
    backend: TextRenderBackendId,
    observer: TextRenderObserver?,
): Modifier = layout { measurable, constraints ->
    val startedAt = System.nanoTime()
    val placeable = TextRenderTrace.section(TextRenderTrace.ComposeMeasure) {
        measurable.measure(constraints)
    }
    val durationNanos = System.nanoTime() - startedAt
    observer?.onDiagnosticSample(
        TextRenderDiagnosticSample(
            blockId = blockId,
            contentVersion = contentVersion,
            backend = backend,
            event = TextRenderDiagnosticEvent.Layout,
            textLength = textLength,
            layoutWidthPx = placeable.width,
            layoutHeightPx = placeable.height,
            durationNanos = durationNanos,
        ),
    )
    layout(placeable.width, placeable.height) {
        placeable.place(0, 0)
    }
}

private const val MAX_REVEAL_MASK_TILE_HEIGHT_PX = 2_048f
private const val RECORDED_ATTRIBUTION_PROPERTY =
    "com.zhijian.composestreamingmarkdown.recorded.attribution"
private const val RECORDED_GENERATION_TELEMETRY_PROPERTY =
    "com.zhijian.composestreamingmarkdown.recorded.generation-telemetry-v4"
private const val RECORDED_ATTRIBUTION_DIRECT_WIRE = "direct"
private const val RecordedGenerationEligibleFrames = 0
private const val RecordedGenerationFirstDirectFrames = 1
private const val RecordedGenerationDirectFrames = 2
private const val RecordedGenerationPromoted = 3
private const val RecordedGenerationPromotionRecords = 4
private const val RecordedGenerationPostPromotionRecords = 5
private const val RecordedGenerationSingleUse = 6
private const val RecordedGenerationAttributedReplays = 7
private const val RecordedGenerationUnattributedReplays = 8
private const val RecordedGenerationMaximumPromotions = 9
private const val RecordedGenerationTelemetryFieldCount = 10
private const val RECORDED_RECORD_TRACE = "CSM/RecordedRecord"
private const val RECORDED_STABLE_DRAW_TRACE = "CSM/RecordedStableDraw"
private const val RECORDED_REPLAY_TRACE = "CSM/RecordedReplay"
private const val RECORDED_ALPHA_LAYER_TRACE = "CSM/RecordedAlphaLayer"
private const val RECORDED_CLEAR_TRACE = "CSM/RecordedClear"
