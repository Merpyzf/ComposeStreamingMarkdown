package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import com.zhijian.composestreamingmarkdown.core.RenderedRange

/**
 * Draw-phase text backend used only by blocks containing atomic inline resources.
 *
 * It owns one TextLayoutResult with explicit placeholder ranges, then draws text and resource
 * artifacts against the same line baselines. No child BasicText or visible WebView participates in
 * layout, semantics, or animation frames.
 */
@Composable
internal fun RenderInlineObjectDrawPhaseText(
    input: TextRenderInput,
    placements: List<InlineMathPlacement>,
    ledger: RevealLedger,
    frameClock: RevealFrameClock,
    modifier: Modifier,
    style: TextStyle,
    observer: TextRenderObserver?,
) {
    require(placements.isNotEmpty()) { "Inline object backend requires at least one object" }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val layoutState = remember(input.blockId) { InlineObjectLayoutState() }
    val pathCache = remember(input.blockId) { InlineObjectRevealPathCache() }
    val frameBuffer = remember(input.blockId) { MutableBlockRevealFrame() }

    SideEffect {
        observer?.onComposition()
        observer?.onDiagnosticSample(
            TextRenderDiagnosticSample(
                blockId = input.blockId,
                contentVersion = input.contentVersion,
                backend = TextRenderBackendId.InlineObjectDrawPhase,
                event = TextRenderDiagnosticEvent.Composition,
                textLength = input.text.length,
            ),
        )
    }

    Layout(
        content = {},
        modifier = modifier
            .clearAndSetSemantics { text = AnnotatedString(input.semanticText) }
            .drawWithCache {
                onDrawBehind {
                    val layout = layoutState.result ?: return@onDrawBehind
                    if (layout.layoutInput.text.text != input.text) return@onDrawBehind
                    val frame = ledger.populateFrame(
                        blockId = input.blockId,
                        textLength = input.text.length,
                        nowMillis = frameClock.nowMillis,
                        destination = frameBuffer,
                    )
                    var textPasses = 0
                    TextRenderTrace.section(TextRenderTrace.TextDraw) {
                        when {
                            frame.isFullyVisible -> {
                                drawText(layout)
                                textPasses = 1
                            }

                            frame.rangeCount == 0 -> {
                                if (frame.blockAlpha > 0f) {
                                    drawText(layout, alpha = frame.blockAlpha)
                                    textPasses = 1
                                }
                            }

                            else -> {
                                val paths = pathCache.snapshotFor(layout, frame)
                                clipPath(paths.combinedPath, clipOp = ClipOp.Difference) {
                                    if (frame.blockAlpha > 0f) {
                                        drawText(layout, alpha = frame.blockAlpha)
                                        textPasses = 1
                                    }
                                }
                                repeat(frame.rangeCount) { index ->
                                    val alpha = frame.alphaAt(index) * frame.blockAlpha
                                    if (alpha > 0f) {
                                        clipPath(paths.paths[index]) {
                                            drawText(layout, alpha = alpha)
                                        }
                                        textPasses += 1
                                    }
                                }
                            }
                        }

                        placements.forEachIndexed { index, placement ->
                            val placeholder = layout.placeholderRects.getOrNull(index)
                                ?: return@forEachIndexed
                            val safeOffset = placement.renderedRange.start.coerceIn(
                                0,
                                (input.text.length - 1).coerceAtLeast(0),
                            )
                            val line = layout.getLineForOffset(safeOffset)
                            val lineBaseline = layout.getLineBaseline(line)
                            val revealAlpha = frame.inlineObjectAlpha(placement.renderedRange)
                            val fallbackAlpha = placement.fallbackAlpha() * revealAlpha
                            if (fallbackAlpha > 0f) {
                                translate(
                                    left = placeholder.left,
                                    top = lineBaseline - placement.fallbackLayout.firstBaseline,
                                ) {
                                    drawText(placement.fallbackLayout, alpha = fallbackAlpha)
                                }
                            }
                            placement.artifact()?.let { artifact ->
                                val artifactAlpha = placement.artifactAlpha() * revealAlpha
                                if (artifactAlpha > 0f) {
                                    translate(
                                        left = placeholder.left,
                                        top = lineBaseline - artifact.baselinePx,
                                    ) {
                                        drawImage(artifact.image, alpha = artifactAlpha)
                                    }
                                }
                            }
                        }
                    }
                    observer?.onDraw(textPasses)
                    observer?.onDiagnosticSample(
                        TextRenderDiagnosticSample(
                            blockId = input.blockId,
                            contentVersion = input.contentVersion,
                            backend = TextRenderBackendId.InlineObjectDrawPhase,
                            event = TextRenderDiagnosticEvent.Draw,
                            textLength = input.text.length,
                            activeRangeCount = frame.rangeCount,
                            textDrawPasses = textPasses,
                        ),
                    )
                }
            },
    ) { _, constraints ->
        val startedAt = System.nanoTime()
        val placeholders = placements.map { placement ->
            AnnotatedString.Range(
                item = Placeholder(
                    width = with(density) { placement.widthPx().toSp() },
                    height = with(density) { placement.reservedHeightPx().toSp() },
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                ),
                start = placement.renderedRange.start,
                end = placement.renderedRange.endExclusive,
            )
        }
        val result = TextRenderTrace.section(TextRenderTrace.ComposeMeasure) {
            textMeasurer.measure(
                text = input.annotatedText,
                style = style,
                placeholders = placeholders,
                constraints = constraints,
            )
        }
        val changed = !layoutState.represents(result)
        layoutState.result = result
        if (changed) {
            pathCache.invalidate()
            input.textLayoutObserver?.onTextLayout(result)
            observer?.onComposeTextLayout(result)
            reportInlineBaselineEvidence(result, placements)
        }
        observer?.onDiagnosticSample(
            TextRenderDiagnosticSample(
                blockId = input.blockId,
                contentVersion = input.contentVersion,
                backend = TextRenderBackendId.InlineObjectDrawPhase,
                event = TextRenderDiagnosticEvent.Layout,
                textLength = input.text.length,
                layoutWidthPx = result.size.width,
                layoutHeightPx = result.size.height,
                lineCount = result.lineCount,
                firstBaselinePx = result.firstBaseline,
                lastBaselinePx = result.lastBaseline,
                durationNanos = System.nanoTime() - startedAt,
            ),
        )
        layout(result.size.width, result.size.height) {}
    }
}

private fun reportInlineBaselineEvidence(
    result: TextLayoutResult,
    placements: List<InlineMathPlacement>,
) {
    placements.forEachIndexed { index, placement ->
        val placeholder = result.placeholderRects.getOrNull(index) ?: return@forEachIndexed
        val safeOffset = placement.renderedRange.start.coerceIn(
            0,
            (result.layoutInput.text.length - 1).coerceAtLeast(0),
        )
        val line = result.getLineForOffset(safeOffset)
        val lineBaseline = result.getLineBaseline(line)
        val visualTop = lineBaseline - placement.baselinePx()
        placement.observer()?.onInlineMathBaseline(
            InlineMathBaselineDiagnosticSample(
                requestId = placement.requestId,
                isArtifact = placement.isArtifact(),
                parentLineBaselinePx = lineBaseline,
                placeholderTopPx = placeholder.top,
                visualTranslationYPx = visualTop - placeholder.top,
                artifactBaselinePx = placement.baselinePx(),
                visualTopPx = visualTop,
                visualBottomPx = visualTop + placement.heightPx(),
                lineTopPx = result.getLineTop(line),
                lineBottomPx = result.getLineBottom(line),
            ),
        )
    }
}

private class InlineObjectLayoutState {
    var result: TextLayoutResult? = null

    fun represents(candidate: TextLayoutResult): Boolean = result?.let { current ->
        current.multiParagraph === candidate.multiParagraph &&
            current.layoutInput == candidate.layoutInput &&
            current.size == candidate.size
    } == true
}

private class InlineObjectRevealPathCache {
    private var layout: TextLayoutResult? = null
    private var rangeStarts = IntArray(0)
    private var rangeEnds = IntArray(0)
    private var rangeCount = 0
    private var snapshot = InlineObjectRevealPathSnapshot(emptyList(), Path())

    fun snapshotFor(
        result: TextLayoutResult,
        frame: MutableBlockRevealFrame,
    ): InlineObjectRevealPathSnapshot {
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
        layout = result
        ensureCapacity(frame.rangeCount)
        rangeCount = frame.rangeCount
        val paths = List(frame.rangeCount) { index ->
            val start = frame.startAt(index)
            val end = frame.endAt(index)
            rangeStarts[index] = start
            rangeEnds[index] = end
            result.getPathForRange(start, end)
        }
        snapshot = InlineObjectRevealPathSnapshot(
            paths = paths,
            combinedPath = Path().apply { paths.forEach(::addPath) },
        )
        return snapshot
    }

    fun invalidate() {
        layout = null
        rangeCount = 0
        snapshot = InlineObjectRevealPathSnapshot(emptyList(), Path())
    }

    private fun ensureCapacity(required: Int) {
        if (required <= rangeStarts.size) return
        val nextSize = maxOf(required, (rangeStarts.size * 2).coerceAtLeast(8))
        rangeStarts = rangeStarts.copyOf(nextSize)
        rangeEnds = rangeEnds.copyOf(nextSize)
    }
}

private data class InlineObjectRevealPathSnapshot(
    val paths: List<Path>,
    val combinedPath: Path,
)

private fun MutableBlockRevealFrame.inlineObjectAlpha(range: RenderedRange): Float {
    repeat(rangeCount) { index ->
        if (startAt(index) < range.endExclusive && range.start < endAt(index)) {
            return blockAlpha * alphaAt(index)
        }
    }
    return blockAlpha
}
