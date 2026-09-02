package com.zhijian.composestreamingmarkdown.compose

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Paint.FontMetricsInt
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.DynamicLayout
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import com.zhijian.composestreamingmarkdown.core.BlockId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Exact Android long-tail backend backed by one mutable [DynamicLayout].
 *
 * Strict appends edit the same buffer and let DynamicLayout reflow only the affected tail. Reveal
 * alpha uses non-metric spans, so animation frames invalidate drawing without rebuilding layout.
 * Incremental compilation must not alter the adapter ABI.
 */
internal class DynamicRevealTextView(context: Context) : View(context) {
    private val defaultPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        density = resources.displayMetrics.density
        hinting = Paint.HINTING_ON
    }
    private val defaultTypeface = Typeface.DEFAULT
    private val textPaint = TextPaint(defaultPaint)
    private val textBuffer = SpannableStringBuilder()
    private val revealSpans = mutableListOf<DynamicRevealSpanEntry>()
    private val clipBounds = Rect()
    private var lineHeightSpan: DynamicComposeLineHeightSpan? = null

    private var dynamicLayout: DynamicLayout? = null
    private var layoutWidthPx: Int = -1
    private var requiresFullRebuild: Boolean = true
    private var blockId: BlockId? = null
    private var contentVersion: Long = -1
    private var sourceText: String = ""
    private var ledger: RevealLedger? = null
    private var frameClock: RevealFrameClock? = null
    private var observer: TextRenderObserver? = null
    private var styleKey: DynamicStyleKey? = null
    private var resolvedStyle: ResolvedDynamicStyle = ResolvedDynamicStyle.Default
    private var fullLayoutRebuilds: Int = 0
    private var incrementalReflows: Int = 0
    private var heightChangeCount: Int = 0
    private var revealSpanStructureChanges: Int = 0
    private var lastRevealActivityVersion: Long = Long.MIN_VALUE
    private var spanGeneration: Int = 0
    private var visibleStartOffset: Int = 0
    private var visibleEndOffset: Int = Int.MAX_VALUE
    private var structureRefreshRequested: Boolean = true
    private var visitedActiveRangeCount: Int = 0
    private val revealRangeVisitor = RevealRangeVisitor { start, endExclusive, alpha ->
        visitedActiveRangeCount += 1
        if (start < visibleEndOffset && visibleStartOffset < endExclusive) {
            var index = 0
            var existing: DynamicRevealSpanEntry? = null
            while (index < revealSpans.size) {
                val candidate = revealSpans[index]
                if (candidate.start == start && candidate.endExclusive == endExclusive) {
                    existing = candidate
                    break
                }
                index += 1
            }
            val entry = existing ?: DynamicRevealSpanEntry(
                start = start,
                endExclusive = endExclusive,
                span = DynamicMutableAlphaSpan(),
            ).also { created ->
                textBuffer.setSpan(
                    created.span,
                    start,
                    endExclusive,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                revealSpans += created
                revealSpanStructureChanges += 1
            }
            entry.span.alpha = alpha
            entry.seenGeneration = spanGeneration
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isFocusableInTouchMode = false
        setWillNotDraw(false)
    }

    fun bind(
        blockId: BlockId,
        contentVersion: Long,
        sourceText: String,
        textUpdate: TextContentUpdate,
        ledger: RevealLedger,
        frameClock: RevealFrameClock,
        style: TextStyle,
        density: Density,
        layoutDirection: LayoutDirection,
        observer: TextRenderObserver?,
    ) {
        val blockChanged = this.blockId != null && this.blockId != blockId
        if (blockChanged) resetMutableContent()
        val contentChanged = this.contentVersion != contentVersion

        this.blockId = blockId
        this.contentVersion = contentVersion
        this.ledger = ledger
        this.frameClock = frameClock
        this.observer = observer
        if (contentChanged) structureRefreshRequested = true

        val nextStyleKey = DynamicStyleKey(style, density.density, density.fontScale, layoutDirection)
        if (styleKey != nextStyleKey) {
            styleKey = nextStyleKey
            resolvedStyle = resolveDynamicStyle(style, density, layoutDirection)
            applyResolvedTextPaint(resolvedStyle)
            installLineHeightSpan()
            requiresFullRebuild = true
        }

        if (this.sourceText == sourceText) {
            if (requiresFullRebuild) requestLayout() else invalidate()
            return
        }

        val previousTextLength = this.sourceText.length
        val appendRange = (textUpdate as? TextContentUpdate.Append)?.range
        val canIncrementallyAppend = !requiresFullRebuild &&
            dynamicLayout != null &&
            appendRange != null &&
            appendRange.start == previousTextLength &&
            appendRange.endExclusive == sourceText.length &&
            textBuffer.length == previousTextLength
        if (canIncrementallyAppend) {
            val previousHeight = dynamicLayout?.height ?: 0
            val startedAt = System.nanoTime()
            TextRenderTrace.section(TextRenderTrace.PlatformReflow) {
                textBuffer.append(sourceText, appendRange.start, appendRange.endExclusive)
            }
            incrementalReflows += 1
            this.sourceText = sourceText
            val heightChanged = dynamicLayout?.height != previousHeight
            if (heightChanged) {
                heightChangeCount += 1
                requestLayout()
            } else {
                invalidate()
            }
            emitReflowSample(
                event = TextRenderDiagnosticEvent.IncrementalReflow,
                durationNanos = System.nanoTime() - startedAt,
            )
        } else {
            revealSpanStructureChanges += revealSpans.size
            revealSpans.forEach { textBuffer.removeSpan(it.span) }
            revealSpans.clear()
            lineHeightSpan?.let(textBuffer::removeSpan)
            lineHeightSpan = null
            textBuffer.replace(0, textBuffer.length, sourceText)
            installLineHeightSpan()
            this.sourceText = sourceText
            requiresFullRebuild = true
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val measuredWidth = when (widthMode) {
            MeasureSpec.EXACTLY -> widthSize
            MeasureSpec.AT_MOST -> desiredWidth().coerceAtMost(widthSize)
            else -> desiredWidth()
        }.coerceAtLeast(suggestedMinimumWidth)
        val contentWidth = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(1)

        ensureLayout(contentWidth)
        val desiredHeight = (dynamicLayout?.height ?: 0) + paddingTop + paddingBottom
        val measuredHeight = resolveSize(desiredHeight.coerceAtLeast(suggestedMinimumHeight), heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    private fun desiredWidth(): Int = if (textBuffer.isEmpty()) {
        suggestedMinimumWidth
    } else {
        ceil(Layout.getDesiredWidth(textBuffer, textPaint).toDouble()).toInt() +
            paddingLeft + paddingRight
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        observer?.onLayout()
        val currentBlockId = blockId ?: return
        val layout = dynamicLayout
        observer?.onDiagnosticSample(
            TextRenderDiagnosticSample(
                blockId = currentBlockId,
                contentVersion = contentVersion,
                backend = TextRenderBackendId.DynamicLayout,
                event = TextRenderDiagnosticEvent.Layout,
                textLength = sourceText.length,
                fullLayoutRebuilds = fullLayoutRebuilds,
                incrementalReflows = incrementalReflows,
                heightChangeCount = heightChangeCount,
                revealSpanStructureChanges = revealSpanStructureChanges,
                layoutWidthPx = layout?.width ?: 0,
                layoutHeightPx = layout?.height ?: 0,
                lineCount = layout?.lineCount ?: 0,
                firstBaselinePx = if (layout != null && layout.lineCount > 0) {
                    layout.getLineBaseline(0).toFloat()
                } else {
                    0f
                },
                lastBaselinePx = if (layout != null && layout.lineCount > 0) {
                    layout.getLineBaseline(layout.lineCount - 1).toFloat()
                } else {
                    0f
                },
                lastLineBottomPx = if (layout != null && layout.lineCount > 0) {
                    layout.getLineBottom(layout.lineCount - 1).toFloat()
                } else {
                    0f
                },
                lastLineAscentPx = if (layout != null && layout.lineCount > 0) {
                    layout.getLineAscent(layout.lineCount - 1).toFloat()
                } else {
                    0f
                },
                lastLineDescentPx = if (layout != null && layout.lineCount > 0) {
                    layout.getLineDescent(layout.lineCount - 1).toFloat()
                } else {
                    0f
                },
            ),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val currentLayout = dynamicLayout ?: return
        val currentLedger = ledger
        val currentBlockId = blockId
        val clock = frameClock
        val nowMillis = clock?.nowMillis ?: 0L
        updateVisibleOffsets(canvas, currentLayout)
        visitedActiveRangeCount = 0
        spanGeneration = if (spanGeneration == Int.MAX_VALUE) 1 else spanGeneration + 1
        val blockAlpha = if (currentLedger == null || currentBlockId == null || clock == null) {
            1f
        } else {
            currentLedger.visitActiveRanges(
                blockId = currentBlockId,
                textLength = sourceText.length,
                nowMillis = nowMillis,
                visitor = revealRangeVisitor,
            )
        }
        reconcileUnvisitedSpans()

        val originalAlpha = textPaint.alpha
        textPaint.alpha = (originalAlpha * blockAlpha).roundToInt().coerceIn(0, 255)
        try {
            TextRenderTrace.section(TextRenderTrace.TextDraw) {
                canvas.save()
                canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
                currentLayout.draw(canvas)
                canvas.restore()
            }
        } finally {
            textPaint.alpha = originalAlpha
        }
        observer?.onDraw(1)
        if (currentBlockId != null) {
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = currentBlockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.DynamicLayout,
                    event = TextRenderDiagnosticEvent.Draw,
                    textLength = sourceText.length,
                    activeRangeCount = visitedActiveRangeCount,
                    textDrawPasses = 1,
                    fullLayoutRebuilds = fullLayoutRebuilds,
                    incrementalReflows = incrementalReflows,
                    heightChangeCount = heightChangeCount,
                    revealSpanStructureChanges = revealSpanStructureChanges,
                ),
            )
        }

        if (
            currentBlockId != null &&
            currentLedger?.hasActiveAnimations(currentBlockId, nowMillis) == true
        ) {
            postInvalidateOnAnimation()
        }
    }

    fun release() {
        val releasedBlockId = blockId
        if (releasedBlockId != null) {
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = releasedBlockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.DynamicLayout,
                    event = TextRenderDiagnosticEvent.Release,
                    textLength = sourceText.length,
                    fullLayoutRebuilds = fullLayoutRebuilds,
                    incrementalReflows = incrementalReflows,
                    heightChangeCount = heightChangeCount,
                    revealSpanStructureChanges = revealSpanStructureChanges,
                ),
            )
        }
        resetMutableContent()
        ledger = null
        frameClock = null
        observer = null
        blockId = null
        contentVersion = -1
        lastRevealActivityVersion = Long.MIN_VALUE
    }

    fun onRevealActivityChanged(version: Long) {
        if (version == lastRevealActivityVersion) return
        lastRevealActivityVersion = version
        postInvalidateOnAnimation()
    }

    private fun ensureLayout(widthPx: Int) {
        if (!requiresFullRebuild && dynamicLayout != null && layoutWidthPx == widthPx) return
        val previousHeight = dynamicLayout?.height
        val startedAt = System.nanoTime()
        dynamicLayout = TextRenderTrace.section(TextRenderTrace.PlatformReflow) {
            createDynamicLayout(textBuffer, textPaint, widthPx, resolvedStyle)
        }
        layoutWidthPx = widthPx
        requiresFullRebuild = false
        fullLayoutRebuilds += 1
        if (previousHeight != null && previousHeight != dynamicLayout?.height) heightChangeCount += 1
        emitReflowSample(
            event = TextRenderDiagnosticEvent.FullLayoutRebuild,
            durationNanos = System.nanoTime() - startedAt,
        )
    }

    private fun emitReflowSample(event: TextRenderDiagnosticEvent, durationNanos: Long) {
        val currentBlockId = blockId ?: return
        observer?.onDiagnosticSample(
            TextRenderDiagnosticSample(
                blockId = currentBlockId,
                contentVersion = contentVersion,
                backend = TextRenderBackendId.DynamicLayout,
                event = event,
                textLength = sourceText.length,
                fullLayoutRebuilds = fullLayoutRebuilds,
                incrementalReflows = incrementalReflows,
                heightChangeCount = heightChangeCount,
                revealSpanStructureChanges = revealSpanStructureChanges,
                durationNanos = durationNanos,
            ),
        )
    }

    private fun updateVisibleOffsets(canvas: Canvas, layout: Layout) {
        val previousStart = visibleStartOffset
        val previousEnd = visibleEndOffset
        if (!canvas.getClipBounds(clipBounds) || layout.lineCount == 0) {
            visibleStartOffset = 0
            visibleEndOffset = sourceText.length
        } else {
            val contentTop = (clipBounds.top - paddingTop).coerceIn(0, layout.height)
            val contentBottom = (clipBounds.bottom - paddingTop).coerceIn(0, layout.height)
            val firstLine = layout.getLineForVertical(contentTop)
            val lastLine = layout.getLineForVertical(contentBottom)
            visibleStartOffset = layout.getLineStart(firstLine)
            visibleEndOffset = layout.getLineEnd(lastLine).coerceAtMost(sourceText.length)
        }
        if (previousStart != visibleStartOffset || previousEnd != visibleEndOffset) {
            structureRefreshRequested = true
        }
    }

    private fun reconcileUnvisitedSpans() {
        var index = revealSpans.lastIndex
        while (index >= 0) {
            val entry = revealSpans[index]
            if (entry.seenGeneration != spanGeneration) {
                entry.span.alpha = 1f
                val outsideVisible = entry.endExclusive <= visibleStartOffset ||
                    entry.start >= visibleEndOffset
                if (structureRefreshRequested || outsideVisible) {
                    textBuffer.removeSpan(entry.span)
                    revealSpans.removeAt(index)
                    revealSpanStructureChanges += 1
                }
            }
            index -= 1
        }
        structureRefreshRequested = false
    }

    private fun resetMutableContent() {
        revealSpans.forEach { textBuffer.removeSpan(it.span) }
        revealSpans.clear()
        lineHeightSpan?.let(textBuffer::removeSpan)
        lineHeightSpan = null
        textBuffer.clear()
        dynamicLayout = null
        layoutWidthPx = -1
        sourceText = ""
        requiresFullRebuild = true
        fullLayoutRebuilds = 0
        incrementalReflows = 0
        heightChangeCount = 0
        revealSpanStructureChanges = 0
        spanGeneration = 0
        visibleStartOffset = 0
        visibleEndOffset = Int.MAX_VALUE
        structureRefreshRequested = true
    }

    private fun applyResolvedTextPaint(style: ResolvedDynamicStyle) {
        textPaint.set(defaultPaint)
        textPaint.textSize = style.textSizePx
        textPaint.color = style.colorArgb
        textPaint.typeface = style.typeface
    }

    private fun installLineHeightSpan() {
        lineHeightSpan?.let(textBuffer::removeSpan)
        lineHeightSpan = null
        val lineHeightPx = resolvedStyle.lineHeightPx ?: return
        if (textBuffer.isEmpty()) return
        lineHeightSpan = DynamicComposeLineHeightSpan(lineHeightPx).also { span ->
            textBuffer.setSpan(
                span,
                0,
                textBuffer.length,
                Spannable.SPAN_INCLUSIVE_INCLUSIVE,
            )
        }
    }

    private fun resolveDynamicStyle(
        style: TextStyle,
        density: Density,
        layoutDirection: LayoutDirection,
    ): ResolvedDynamicStyle {
        validateDynamicLayoutTextStyle(style)
        require(style.lineBreak.isUnspecifiedOrSimple()) {
            "DynamicLayout backend currently supports only simple line breaking"
        }
        require(style.hyphens.isUnspecifiedOrNone()) {
            "DynamicLayout backend currently supports only disabled hyphenation"
        }
        require(style.textAlign != TextAlign.Justify) {
            "DynamicLayout backend does not silently downgrade justified text"
        }

        val textSizePx = style.fontSize.toPixelsOrNull(density) ?: defaultPaint.textSize
        val colorArgb = if (style.color != Color.Unspecified) style.color.toArgb() else defaultPaint.color
        val lineHeightPx = style.lineHeight.toPixelsOrNull(density)
        return ResolvedDynamicStyle(
            textSizePx = textSizePx,
            colorArgb = colorArgb,
            typeface = defaultTypeface,
            lineHeightPx = lineHeightPx,
            alignment = style.textAlign.toPlatformAlignment(),
            textDirection = style.textDirection.toPlatformDirection(layoutDirection),
        )
    }

}

/**
 * Fails explicitly for Compose text features that have not passed pixel-equivalence testing.
 *
 * This backend is a long-paragraph candidate, not a best-effort TextStyle adapter. Extending the
 * supported set requires adding the corresponding Compose-reference screenshot coverage first.
 */
internal fun validateDynamicLayoutTextStyle(style: TextStyle) {
    require(style.brush == null) { "DynamicLayout backend does not support brush text fills" }
    require(style.fontWeight == null) { "DynamicLayout backend has not verified fontWeight parity" }
    require(style.fontStyle == null) { "DynamicLayout backend has not verified fontStyle parity" }
    require(style.fontSynthesis == null) {
        "DynamicLayout backend has not verified fontSynthesis parity"
    }
    require(style.fontFamily == null) { "DynamicLayout backend has not verified custom fontFamily parity" }
    require(style.fontFeatureSettings == null) {
        "DynamicLayout backend has not verified fontFeatureSettings parity"
    }
    require(style.letterSpacing == TextUnit.Unspecified) {
        "DynamicLayout backend has not verified letterSpacing parity"
    }
    require(style.baselineShift == null) { "DynamicLayout backend does not support baselineShift" }
    require(style.textGeometricTransform == null) {
        "DynamicLayout backend does not support textGeometricTransform"
    }
    require(style.localeList == null) { "DynamicLayout backend has not verified localeList parity" }
    require(style.background == Color.Unspecified) {
        "DynamicLayout backend does not support text background"
    }
    require(style.textDecoration == null) { "DynamicLayout backend does not support textDecoration" }
    require(style.shadow == null) { "DynamicLayout backend does not support text shadow" }
    require(style.drawStyle == null) { "DynamicLayout backend does not support custom drawStyle" }
    require(style.textAlign == TextAlign.Unspecified) {
        "DynamicLayout backend has not verified non-default textAlign parity"
    }
    require(style.textIndent == null) { "DynamicLayout backend does not support textIndent" }
    require(style.platformStyle == null) {
        "DynamicLayout backend has not verified platformStyle parity"
    }
    require(style.lineHeightStyle == null) {
        "DynamicLayout backend currently supports only Compose's default lineHeightStyle"
    }
    require(style.textMotion == null) { "DynamicLayout backend has not verified textMotion parity" }
}

internal fun supportsDynamicLayoutTextStyle(style: TextStyle): Boolean = runCatching {
    validateDynamicLayoutTextStyle(style)
    require(style.lineBreak.isUnspecifiedOrSimple())
    require(style.hyphens.isUnspecifiedOrNone())
    require(style.textAlign != TextAlign.Justify)
}.isSuccess

// LineBreaker constants are compile-time integers. Using the API 29 declaration here is safe for
// DynamicLayout.Builder on API 28 and avoids the SDK annotation mismatch on its setter.
@SuppressLint("InlinedApi")
private fun createDynamicLayout(
    text: SpannableStringBuilder,
    paint: TextPaint,
    widthPx: Int,
    style: ResolvedDynamicStyle,
): DynamicLayout = if (Build.VERSION.SDK_INT >= 28) {
    DynamicLayout.Builder.obtain(text, paint, widthPx)
        .setAlignment(style.alignment)
        .setIncludePad(false)
        .setLineSpacing(0f, 1f)
        .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .setTextDirection(style.textDirection)
        .setUseLineSpacingFromFallbacks(true)
        .build()
} else {
    @Suppress("DEPRECATION")
    DynamicLayout(
        text,
        paint,
        widthPx,
        style.alignment,
        1f,
        0f,
        false,
    )
}

private data class DynamicRevealSpanEntry(
    val start: Int,
    val endExclusive: Int,
    val span: DynamicMutableAlphaSpan,
    var seenGeneration: Int = 0,
)

private class DynamicMutableAlphaSpan : CharacterStyle(), UpdateAppearance {
    var alpha: Float = 1f

    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.alpha = (textPaint.alpha * alpha).roundToInt().coerceIn(0, 255)
    }
}

/** Matches Compose's proportional ascent/descent line-height implementation used by the baseline. */
private class DynamicComposeLineHeightSpan(
    private val requestedLineHeightPx: Float,
) : android.text.style.LineHeightSpan {
    private var firstAscent = Int.MIN_VALUE
    private var ascent = Int.MIN_VALUE
    private var descent = Int.MIN_VALUE
    private var lastDescent = Int.MIN_VALUE

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: FontMetricsInt,
    ) {
        val currentHeight = fm.descent - fm.ascent
        if (currentHeight <= 0) return
        val isFirstLine = start == 0
        val effectiveEnd = if (text.isEmpty() || text.last() == '\n') text.length + 1 else text.length
        val isLastLine = end == effectiveEnd

        // Compose's default LineHeightStyle trims both edges. A one-line paragraph therefore keeps
        // the platform's natural fallback-font metrics.
        if (isFirstLine && isLastLine) return
        if (firstAscent == Int.MIN_VALUE) {
            val targetHeight = ceil(requestedLineHeightPx).toInt()
            val difference = targetHeight - currentHeight
            val ascentRatio = abs(fm.ascent.toFloat()) / currentHeight
            val descentDifference = if (difference <= 0) {
                ceil(difference * ascentRatio).toInt()
            } else {
                ceil(difference * (1f - ascentRatio)).toInt()
            }
            descent = fm.descent + descentDifference
            ascent = descent - targetHeight
            firstAscent = fm.ascent
            lastDescent = fm.descent
        }

        fm.ascent = if (isFirstLine) firstAscent else ascent
        fm.descent = if (isLastLine) lastDescent else descent
    }
}

private data class DynamicStyleKey(
    val style: TextStyle,
    val density: Float,
    val fontScale: Float,
    val layoutDirection: LayoutDirection,
)

private data class ResolvedDynamicStyle(
    val textSizePx: Float,
    val colorArgb: Int,
    val typeface: Typeface,
    val lineHeightPx: Float?,
    val alignment: Layout.Alignment,
    val textDirection: TextDirectionHeuristic,
) {
    companion object {
        val Default = ResolvedDynamicStyle(
            textSizePx = 16f,
            colorArgb = android.graphics.Color.BLACK,
            typeface = Typeface.DEFAULT,
            lineHeightPx = null,
            alignment = Layout.Alignment.ALIGN_NORMAL,
            textDirection = TextDirectionHeuristics.FIRSTSTRONG_LTR,
        )
    }
}

private fun TextAlign?.toPlatformAlignment(): Layout.Alignment = when (this) {
    TextAlign.Center -> Layout.Alignment.ALIGN_CENTER
    TextAlign.End, TextAlign.Right -> Layout.Alignment.ALIGN_OPPOSITE
    else -> Layout.Alignment.ALIGN_NORMAL
}

private fun TextDirection?.toPlatformDirection(layoutDirection: LayoutDirection): TextDirectionHeuristic =
    when (this) {
        TextDirection.Ltr -> TextDirectionHeuristics.LTR
        TextDirection.Rtl -> TextDirectionHeuristics.RTL
        TextDirection.ContentOrRtl -> TextDirectionHeuristics.FIRSTSTRONG_RTL
        TextDirection.ContentOrLtr -> TextDirectionHeuristics.FIRSTSTRONG_LTR
        else -> if (layoutDirection == LayoutDirection.Rtl) {
            TextDirectionHeuristics.FIRSTSTRONG_RTL
        } else {
            TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
    }

private fun androidx.compose.ui.text.style.LineBreak.isUnspecifiedOrSimple(): Boolean =
    this == androidx.compose.ui.text.style.LineBreak.Unspecified ||
        this == androidx.compose.ui.text.style.LineBreak.Simple

private fun androidx.compose.ui.text.style.Hyphens.isUnspecifiedOrNone(): Boolean =
    this == androidx.compose.ui.text.style.Hyphens.Unspecified ||
        this == androidx.compose.ui.text.style.Hyphens.None

private fun TextUnit.toPixelsOrNull(density: Density): Float? {
    if (this == TextUnit.Unspecified) return null
    return runCatching { with(density) { toPx() } }.getOrNull()
}
