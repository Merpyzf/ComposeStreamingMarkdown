package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import kotlin.math.max

@Immutable
data class FollowMotionMetrics(
    val motionRuns: Long,
    val retargetCount: Long,
    val maxActiveSegments: Int,
    val maxSingleFrameScrollPx: Float,
    val maxVelocityViewportsPerSecond: Float,
    val maxAccelerationViewportsPerSecondSquared: Float,
    val inexactDistanceFrames: Long,
    val settleLatencyP95Millis: Double,
)

/** Main-thread telemetry sink. Frame recording mutates primitives only and performs no allocation. */
@Stable
class FollowMotionTelemetry {
    private val settleLatencyMillis = LongArray(MaxSettleSamples)
    private var settleSampleCount = 0
    private var settleWriteIndex = 0
    private var activeRunStartedNanos = UnsetNanos
    private var activeRunLastRetargetNanos = UnsetNanos
    private var motionRuns = 0L
    private var retargetCount = 0L
    private var maxActiveSegments = 0
    private var maxSingleFrameScrollPx = 0f
    private var maxVelocityViewportsPerSecond = 0f
    private var maxAccelerationViewportsPerSecondSquared = 0f
    private var inexactDistanceFrames = 0L

    fun reset() {
        settleSampleCount = 0
        settleWriteIndex = 0
        activeRunStartedNanos = UnsetNanos
        activeRunLastRetargetNanos = UnsetNanos
        motionRuns = 0L
        retargetCount = 0L
        maxActiveSegments = 0
        maxSingleFrameScrollPx = 0f
        maxVelocityViewportsPerSecond = 0f
        maxAccelerationViewportsPerSecondSquared = 0f
        inexactDistanceFrames = 0L
    }

    fun snapshot(): FollowMotionMetrics = FollowMotionMetrics(
        motionRuns = motionRuns,
        retargetCount = retargetCount,
        maxActiveSegments = maxActiveSegments,
        maxSingleFrameScrollPx = maxSingleFrameScrollPx,
        maxVelocityViewportsPerSecond = maxVelocityViewportsPerSecond,
        maxAccelerationViewportsPerSecondSquared = maxAccelerationViewportsPerSecondSquared,
        inexactDistanceFrames = inexactDistanceFrames,
        settleLatencyP95Millis = settleLatencyP95(),
    )

    internal fun onRunStarted(nowNanos: Long) {
        motionRuns += 1
        activeRunStartedNanos = nowNanos
        activeRunLastRetargetNanos = nowNanos
    }

    internal fun onRetarget(nowNanos: Long) {
        retargetCount += 1
        activeRunLastRetargetNanos = nowNanos
    }

    internal fun onFrame(
        consumedScrollPx: Float,
        velocityViewportsPerSecond: Float,
        accelerationViewportsPerSecondSquared: Float,
        activeSegments: Int,
        isDistanceExact: Boolean,
    ) {
        maxSingleFrameScrollPx = max(maxSingleFrameScrollPx, consumedScrollPx)
        maxVelocityViewportsPerSecond = max(maxVelocityViewportsPerSecond, velocityViewportsPerSecond)
        maxAccelerationViewportsPerSecondSquared = max(
            maxAccelerationViewportsPerSecondSquared,
            accelerationViewportsPerSecondSquared,
        )
        maxActiveSegments = max(maxActiveSegments, activeSegments)
        if (!isDistanceExact) inexactDistanceFrames += 1
    }

    internal fun onRunSettled(nowNanos: Long) {
        if (activeRunStartedNanos == UnsetNanos) return
        val latencyOrigin = if (activeRunLastRetargetNanos != UnsetNanos) {
            activeRunLastRetargetNanos
        } else {
            activeRunStartedNanos
        }
        val latency = ((nowNanos - latencyOrigin).coerceAtLeast(0L) / NanosPerMillisecond)
        settleLatencyMillis[settleWriteIndex] = latency
        settleWriteIndex = (settleWriteIndex + 1) % MaxSettleSamples
        settleSampleCount = minOf(settleSampleCount + 1, MaxSettleSamples)
        activeRunStartedNanos = UnsetNanos
        activeRunLastRetargetNanos = UnsetNanos
    }

    internal fun onRunCancelled() {
        activeRunStartedNanos = UnsetNanos
        activeRunLastRetargetNanos = UnsetNanos
    }

    private fun settleLatencyP95(): Double {
        if (settleSampleCount == 0) return 0.0
        val copy = LongArray(settleSampleCount)
        for (index in 0 until settleSampleCount) copy[index] = settleLatencyMillis[index]
        copy.sort()
        val percentileIndex = ((copy.lastIndex) * 0.95).toInt().coerceIn(0, copy.lastIndex)
        return copy[percentileIndex].toDouble()
    }

    private companion object {
        const val MaxSettleSamples = 64
        const val UnsetNanos = Long.MIN_VALUE
        const val NanosPerMillisecond = 1_000_000L
    }
}

@Composable
fun rememberFollowMotionTelemetry(): FollowMotionTelemetry = remember { FollowMotionTelemetry() }
