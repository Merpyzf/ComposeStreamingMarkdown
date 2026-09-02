package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class MarkdownMotionSpec(
    val enabled: Boolean = true,
    val blockEnter: RevealMotion = RevealMotion(
        durationMillis = 500,
        startWindowMillis = 0,
        easing = SwiftUIKitEaseInOut,
    ),
    val textAppend: RevealMotion = RevealMotion(
        durationMillis = 500,
        startWindowMillis = 100,
        easing = SwiftParagraphEasing,
    ),
    val structureSettle: StructureSettleMotionSpec = StructureSettleMotionSpec(),
    val codeHighlightSettle: CodeHighlightSettleMotionSpec = CodeHighlightSettleMotionSpec(),
    val performancePolicy: RevealPerformancePolicy = RevealPerformancePolicy(),
) {
    companion object {
        val None = MarkdownMotionSpec(enabled = false)
    }
}

enum class RevealPerformanceMode {
    /** Always preserves Swift's localized word grouping and stagger window. */
    FullFidelity,

    /** Deterministically reduces future suffix grouping for large or range-heavy blocks. */
    Adaptive,

    /** Uses one reveal range per published suffix from the first append. */
    Lightweight,
}

@Immutable
data class RevealPerformancePolicy(
    val mode: RevealPerformanceMode = RevealPerformanceMode.Adaptive,
    val fullFidelityActiveRangeLimit: Int = 32,
    val batchedBlockThreshold: Int = 10_000,
    val batchedActiveRangeLimit: Int = 16,
    val extremeBlockThreshold: Int = 30_000,
    val extremeActiveRangeLimit: Int = 8,
    val maxConcurrentAppendBatches: Int = 5,
    val overflowCompletionMillis: Long = 80,
) {
    init {
        require(fullFidelityActiveRangeLimit > 0) {
            "fullFidelityActiveRangeLimit must be positive"
        }
        require(batchedBlockThreshold > 0) { "batchedBlockThreshold must be positive" }
        require(batchedActiveRangeLimit > 0) { "batchedActiveRangeLimit must be positive" }
        require(extremeBlockThreshold >= batchedBlockThreshold) {
            "extremeBlockThreshold must not precede batchedBlockThreshold"
        }
        require(extremeActiveRangeLimit > 0) { "extremeActiveRangeLimit must be positive" }
        require(extremeActiveRangeLimit <= batchedActiveRangeLimit) {
            "extremeActiveRangeLimit must not exceed batchedActiveRangeLimit"
        }
        require(maxConcurrentAppendBatches > 0) {
            "maxConcurrentAppendBatches must be positive"
        }
        require(overflowCompletionMillis > 0) {
            "overflowCompletionMillis must be positive"
        }
    }
}

@Immutable
data class StructureSettleMotionSpec(
    val durationMillis: Long = 160,
    val initialAlpha: Float = 0.82f,
    val initialOffset: Dp = 2.dp,
    val easing: Easing = ProductEaseOut,
) {
    init {
        require(durationMillis > 0) { "durationMillis must be positive" }
        require(initialAlpha in 0f..1f) { "initialAlpha must be between zero and one" }
        require(initialOffset >= 0.dp) { "initialOffset must be non-negative" }
    }
}

@Immutable
data class CodeHighlightSettleMotionSpec(
    val idleDelayMillis: Long = 120,
    val durationMillis: Int = 120,
    val easing: Easing = ProductEaseOut,
) {
    init {
        require(idleDelayMillis >= 0) { "idleDelayMillis must be non-negative" }
        require(durationMillis > 0) { "durationMillis must be positive" }
    }
}

@Immutable
data class RevealMotion(
    val durationMillis: Long,
    val startWindowMillis: Long,
    val easing: Easing,
) {
    init {
        require(durationMillis > 0) { "durationMillis must be positive" }
        require(startWindowMillis >= 0) { "startWindowMillis must be non-negative" }
    }
}

/** Deterministic approximation of UIKit's default ease-in-out paragraph entrance. */
object SwiftUIKitEaseInOut : Easing {
    private val delegate = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    override fun transform(fraction: Float): Float = delegate.transform(fraction.coerceIn(0f, 1f))
}

/** Low-presence ease-out used for chrome, highlight and accelerated old reveal batches. */
object ProductEaseOut : Easing {
    private val delegate = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    override fun transform(fraction: Float): Float = delegate.transform(fraction.coerceIn(0f, 1f))
}

/** Cubic ease-out polynomial used by SwiftStreamingMarkdown paragraph suffix reveals. */
object SwiftParagraphEasing : Easing {
    override fun transform(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        val t2 = t * t
        val t3 = t2 * t
        val inverse = 1f - t
        val inverse2 = inverse * inverse
        return 3f * inverse2 * t * 0.1f + 3f * inverse * t2 + t3
    }

    /** First derivative of [transform] in normalized timeline coordinates. */
    internal fun derivative(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        val inverse = 1f - t
        return 0.3f * inverse * inverse + 5.4f * inverse * t
    }
}
