package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

/** Motion configuration for passive streaming follow and explicit return-to-latest actions. */
@Immutable
data class FollowMotionSpec(
    val enabled: Boolean = true,
    val passive: PassiveFollowMotionSpec = PassiveFollowMotionSpec(),
    val returnToLatest: ReturnToLatestMotionSpec = ReturnToLatestMotionSpec(),
) {
    companion object {
        val None = FollowMotionSpec(enabled = false)
    }
}

/**
 * A low-presence streaming motion that gives each newly measured height increment its own
 * timeline. Velocity and acceleration are expressed relative to the current viewport so the
 * behavior remains comparable across window sizes and refresh rates.
 */
@Immutable
data class PassiveFollowMotionSpec(
    val durationMillis: Int = 160,
    val easing: Easing = SwiftLikeSmoothEasing,
    val maxVelocityViewportsPerSecond: Float = 2f,
    val maxAccelerationViewportsPerSecondSquared: Float = 12f,
    val settleDistance: Dp = 0.5.dp,
    val settleVelocityDpPerSecond: Float = 4f,
) {
    init {
        require(durationMillis > 0) { "durationMillis must be positive" }
        require(maxVelocityViewportsPerSecond > 0f) {
            "maxVelocityViewportsPerSecond must be positive"
        }
        require(maxAccelerationViewportsPerSecondSquared > 0f) {
            "maxAccelerationViewportsPerSecondSquared must be positive"
        }
        require(settleDistance >= 0.dp) { "settleDistance must be non-negative" }
        require(settleVelocityDpPerSecond >= 0f) {
            "settleVelocityDpPerSecond must be non-negative"
        }
    }
}

/** Motion used after an explicit user request to return to the latest content. */
@Immutable
data class ReturnToLatestMotionSpec(
    val durationMillis: Int = 220,
    val easing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
    val prepositionThresholdInViewports: Float = 1.5f,
) {
    init {
        require(durationMillis > 0) { "durationMillis must be positive" }
        require(prepositionThresholdInViewports > 0f) {
            "prepositionThresholdInViewports must be positive"
        }
    }
}

/** Cubic Hermite smoothstep: Swift-like 160ms midpoint with zero velocity at both ends. */
object SwiftLikeSmoothEasing : Easing {
    override fun transform(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

internal fun FollowMotionSpec.scaledForDurationScale(scale: Float): FollowMotionSpec {
    require(scale > 0f) { "A non-zero duration scale is required" }
    return copy(
        passive = passive.copy(
            durationMillis = max(1, (passive.durationMillis * scale).roundToInt()),
            maxVelocityViewportsPerSecond = passive.maxVelocityViewportsPerSecond / scale,
            maxAccelerationViewportsPerSecondSquared =
                passive.maxAccelerationViewportsPerSecondSquared / (scale * scale),
            settleVelocityDpPerSecond = passive.settleVelocityDpPerSecond / scale,
        ),
        returnToLatest = returnToLatest.copy(
            durationMillis = max(1, (returnToLatest.durationMillis * scale).roundToInt()),
        ),
    )
}
