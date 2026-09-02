package com.zhijian.composestreamingmarkdown.compose

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.viewinterop.AndroidView
import com.zhijian.composestreamingmarkdown.core.BlockId
import kotlin.math.roundToInt

/**
 * Android fallback that keeps one platform text layout and one text draw per frame.
 *
 * Reveal alpha is held by non-metric [CharacterStyle] spans. Animation frames only mutate span
 * paint state and invalidate the View; they do not replace text or request layout. The
 * [RevealLedger] remains the source of truth, so detaching and recreating the View never replays a
 * completed animation.
 */
@Stable
object AndroidTextViewAlphaSpanBackend : TextRevealBackend {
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
        SideEffect {
            observer?.onComposition()
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.TextViewAlphaSpan,
                    event = TextRenderDiagnosticEvent.Composition,
                    textLength = text.length,
                ),
            )
        }

        AndroidView(
            factory = { context -> AlphaSpanRevealTextView(context) },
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
                    observer = observer,
                )
                view.onRevealActivityChanged(revealActivityVersion)
            },
        )
    }
}

private class AlphaSpanRevealTextView(context: Context) : TextView(context) {
    private val defaultTextSizePx = textSize
    private val defaultTextColors = textColors
    private val defaultTypeface = typeface
    private val defaultLineSpacingExtra = lineSpacingExtra
    private val defaultLineSpacingMultiplier = lineSpacingMultiplier
    private val revealSpans = LinkedHashMap<RangeKey, MutableAlphaSpan>()

    private var blockId: BlockId? = null
    private var contentVersion: Long = -1
    private var sourceText: String = ""
    private var fullLayoutRebuilds: Int = 0
    private var incrementalReflows: Int = 0
    private var heightChangeCount: Int = 0
    private lateinit var textBuffer: Editable
    private var ledger: RevealLedger? = null
    private var frameClock: RevealFrameClock? = null
    private var observer: TextRenderObserver? = null
    private var appliedStyleKey: AppliedStyleKey? = null
    private var lastRevealActivityVersion: Long = Long.MIN_VALUE

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        includeFontPadding = false
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        isFocusable = false
        isFocusableInTouchMode = false
        setText("", BufferType.EDITABLE)
        textBuffer = editableText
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
        observer: TextRenderObserver?,
    ) {
        this.blockId = blockId
        this.contentVersion = contentVersion
        this.ledger = ledger
        this.frameClock = frameClock
        this.observer = observer

        if (this.sourceText != sourceText) {
            val previousTextLength = this.sourceText.length
            val appendRange = (textUpdate as? TextContentUpdate.Append)?.range
            val isExplicitAppend = appendRange != null &&
                appendRange.start == previousTextLength &&
                appendRange.endExclusive == sourceText.length &&
                textBuffer.length == previousTextLength
            val startedAt = System.nanoTime()
            TextRenderTrace.section(TextRenderTrace.PlatformReflow) {
                if (isExplicitAppend) {
                    textBuffer.append(sourceText, appendRange.start, appendRange.endExclusive)
                    incrementalReflows += 1
                } else {
                    revealSpans.values.forEach(textBuffer::removeSpan)
                    revealSpans.clear()
                    textBuffer.replace(0, textBuffer.length, sourceText)
                    fullLayoutRebuilds += 1
                }
            }
            this.sourceText = sourceText
            observer?.onDiagnosticSample(
                TextRenderDiagnosticSample(
                    blockId = blockId,
                    contentVersion = contentVersion,
                    backend = TextRenderBackendId.TextViewAlphaSpan,
                    event = if (isExplicitAppend) {
                        TextRenderDiagnosticEvent.IncrementalReflow
                    } else {
                        TextRenderDiagnosticEvent.FullLayoutRebuild
                    },
                    textLength = sourceText.length,
                    fullLayoutRebuilds = fullLayoutRebuilds,
                    incrementalReflows = incrementalReflows,
                    heightChangeCount = heightChangeCount,
                    durationNanos = System.nanoTime() - startedAt,
                ),
            )
        }

        applyTextStyle(style, density)
        invalidate()
    }

    fun onRevealActivityChanged(version: Long) {
        if (version == lastRevealActivityVersion) return
        lastRevealActivityVersion = version
        postInvalidateOnAnimation()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) heightChangeCount += 1
        observer?.onLayout()
        val currentBlockId = blockId ?: return
        observer?.onDiagnosticSample(
            TextRenderDiagnosticSample(
                blockId = currentBlockId,
                contentVersion = contentVersion,
                backend = TextRenderBackendId.TextViewAlphaSpan,
                event = TextRenderDiagnosticEvent.Layout,
                textLength = sourceText.length,
                fullLayoutRebuilds = fullLayoutRebuilds,
                incrementalReflows = incrementalReflows,
                heightChangeCount = heightChangeCount,
            ),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val currentLedger = ledger
        val currentBlockId = blockId
        val clock = frameClock
        if (currentLedger == null || currentBlockId == null || clock == null) {
            TextRenderTrace.section(TextRenderTrace.TextDraw) { super.onDraw(canvas) }
            observer?.onDraw(1)
            return
        }

        val nowMillis = clock.nowMillis
        val frame = currentLedger.frame(currentBlockId, sourceText.length, nowMillis)
        synchronizeRevealSpans(frame.ranges)

        val originalPaintAlpha = paint.alpha
        paint.alpha = (originalPaintAlpha * frame.blockAlpha).roundToInt().coerceIn(0, 255)
        try {
            TextRenderTrace.section(TextRenderTrace.TextDraw) { super.onDraw(canvas) }
        } finally {
            paint.alpha = originalPaintAlpha
        }
        observer?.onDraw(1)
        observer?.onDiagnosticSample(
            TextRenderDiagnosticSample(
                blockId = currentBlockId,
                contentVersion = contentVersion,
                backend = TextRenderBackendId.TextViewAlphaSpan,
                event = TextRenderDiagnosticEvent.Draw,
                textLength = sourceText.length,
                activeRangeCount = frame.ranges.size,
                textDrawPasses = 1,
                fullLayoutRebuilds = fullLayoutRebuilds,
                incrementalReflows = incrementalReflows,
                heightChangeCount = heightChangeCount,
            ),
        )

        if (currentLedger.hasActiveAnimations(currentBlockId, nowMillis)) {
            postInvalidateOnAnimation()
        }
    }

    private fun synchronizeRevealSpans(activeRanges: List<RevealRangeAlpha>) {
        val activeKeys = activeRanges.mapTo(LinkedHashSet(activeRanges.size)) {
            RangeKey(it.range.start, it.range.endExclusive)
        }
        val iterator = revealSpans.iterator()
        while (iterator.hasNext()) {
            val (key, span) = iterator.next()
            if (key !in activeKeys) {
                textBuffer.removeSpan(span)
                iterator.remove()
            }
        }

        activeRanges.forEach { rangeAlpha ->
            val key = RangeKey(rangeAlpha.range.start, rangeAlpha.range.endExclusive)
            val span = revealSpans.getOrPut(key) {
                MutableAlphaSpan().also { newSpan ->
                    textBuffer.setSpan(
                        newSpan,
                        key.start,
                        key.endExclusive,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            }
            span.alpha = rangeAlpha.alpha
        }
    }

    private fun applyTextStyle(style: TextStyle, density: Density) {
        val styleKey = AppliedStyleKey(style, density.density, density.fontScale)
        if (styleKey == appliedStyleKey) return
        appliedStyleKey = styleKey

        val fontSizePx = style.fontSize.toPixelsOrNull(density)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSizePx ?: defaultTextSizePx)

        if (style.color != Color.Unspecified) {
            setTextColor(style.color.toArgb())
        } else {
            setTextColor(defaultTextColors)
        }

        typeface = createTypeface(style.fontWeight, style.fontStyle)

        val lineHeightPx = style.lineHeight.toPixelsOrNull(density)
        if (lineHeightPx == null) {
            setLineSpacing(defaultLineSpacingExtra, defaultLineSpacingMultiplier)
        } else {
            val naturalLineHeight = paint.fontMetricsInt.run { bottom - top }.toFloat()
            setLineSpacing((lineHeightPx - naturalLineHeight).coerceAtLeast(0f), 1f)
        }
    }

    private fun createTypeface(weight: FontWeight?, style: FontStyle?): Typeface {
        val resolvedWeight = weight ?: FontWeight.Normal
        val italic = style == FontStyle.Italic
        return if (Build.VERSION.SDK_INT >= 28) {
            Typeface.create(defaultTypeface, resolvedWeight.weight, italic)
        } else {
            val legacyStyle = when {
                resolvedWeight >= FontWeight.SemiBold && italic -> Typeface.BOLD_ITALIC
                resolvedWeight >= FontWeight.SemiBold -> Typeface.BOLD
                italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            Typeface.create(defaultTypeface, legacyStyle)
        }
    }
}

private class MutableAlphaSpan : CharacterStyle(), UpdateAppearance {
    var alpha: Float = 1f

    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.alpha = (textPaint.alpha * alpha).roundToInt().coerceIn(0, 255)
    }
}

private data class RangeKey(val start: Int, val endExclusive: Int)

private data class AppliedStyleKey(
    val style: TextStyle,
    val density: Float,
    val fontScale: Float,
)

private fun TextUnit.toPixelsOrNull(density: Density): Float? {
    if (this == TextUnit.Unspecified) return null
    return runCatching { with(density) { toPx() } }.getOrNull()
}
