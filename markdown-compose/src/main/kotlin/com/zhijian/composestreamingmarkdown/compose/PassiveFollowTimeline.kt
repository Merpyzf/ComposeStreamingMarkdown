package com.zhijian.composestreamingmarkdown.compose

import kotlin.math.abs
import kotlin.math.min

/**
 * Allocation-free timeline for passive follow motion.
 *
 * Each measured growth delta receives an independent absolute start time. Generated motion that
 * cannot be consumed immediately remains in a bounded backlog and is still governed by the global
 * velocity and acceleration limits.
 */
internal class PassiveFollowTimeline(
    private val spec: PassiveFollowMotionSpec,
) {
    private val distancesPx = FloatArray(MaxActiveSegments)
    private val generatedPx = FloatArray(MaxActiveSegments)
    private val startNanos = LongArray(MaxActiveSegments)
    private var segmentCount = 0
    private var backlogPx = 0f
    private var velocityPxPerSecond = 0f
    private var lastFrameNanos = UnsetNanos
    private var lastDeltaSeconds = 0f

    var lastAccelerationViewportsPerSecondSquared: Float = 0f
        private set
    var lastVelocityViewportsPerSecond: Float = 0f
        private set
    var lastRequestedScrollPx: Float = 0f
        private set

    val activeSegmentCount: Int
        get() = segmentCount

    fun reset() {
        segmentCount = 0
        backlogPx = 0f
        velocityPxPerSecond = 0f
        lastFrameNanos = UnsetNanos
        lastDeltaSeconds = 0f
        lastAccelerationViewportsPerSecondSquared = 0f
        lastVelocityViewportsPerSecond = 0f
        lastRequestedScrollPx = 0f
    }

    /** Returns true when a newly observed distance was added to the timeline. */
    fun retarget(
        observedDistancePx: Float,
        viewportExtentPx: Float,
        nowNanos: Long,
        thresholdPx: Float,
    ): Boolean {
        val observed = observedDistancePx.coerceAtLeast(0f)
        reconcileShrink(observed, thresholdPx)
        val newDistance = observed - plannedRemainingPx()
        if (newDistance <= thresholdPx) return false

        addSegment(newDistance, nowNanos)
        if (lastFrameNanos == UnsetNanos) lastFrameNanos = nowNanos
        updateNormalizedVelocity(viewportExtentPx)
        return true
    }

    /** Advances the absolute timelines and returns the scroll distance requested for this frame. */
    fun nextScrollDeltaPx(
        nowNanos: Long,
        observedDistancePx: Float,
        viewportExtentPx: Float,
    ): Float {
        val viewport = viewportExtentPx.coerceAtLeast(1f)
        val previousFrame = lastFrameNanos
        if (previousFrame == UnsetNanos) {
            lastFrameNanos = nowNanos
            lastRequestedScrollPx = 0f
            return 0f
        }

        val deltaSeconds = ((nowNanos - previousFrame).coerceAtLeast(0L) / NanosPerSecond)
            .toFloat()
            .coerceAtMost(MaxFrameDeltaSeconds)
        lastFrameNanos = nowNanos
        lastDeltaSeconds = deltaSeconds

        advanceSegments(nowNanos)
        if (deltaSeconds <= 0f) {
            lastRequestedScrollPx = 0f
            return 0f
        }

        val maximumVelocity = spec.maxVelocityViewportsPerSecond * viewport
        val maximumAcceleration = spec.maxAccelerationViewportsPerSecondSquared * viewport
        val targetVelocity = if (backlogPx <= MotionEpsilonPx) {
            0f
        } else {
            min(maximumVelocity, backlogPx / deltaSeconds)
        }
        val previousVelocity = velocityPxPerSecond
        velocityPxPerSecond = moveTowards(
            current = previousVelocity,
            target = targetVelocity,
            maximumDelta = maximumAcceleration * deltaSeconds,
        )
        lastAccelerationViewportsPerSecondSquared =
            abs(velocityPxPerSecond - previousVelocity) / deltaSeconds / viewport
        updateNormalizedVelocity(viewport)

        lastRequestedScrollPx = minOf(
            backlogPx,
            velocityPxPerSecond * deltaSeconds,
            observedDistancePx.coerceAtLeast(0f),
        ).coerceAtLeast(0f)
        return lastRequestedScrollPx
    }

    fun onScrollConsumed(consumedPx: Float, remainingDistancePx: Float) {
        val consumed = consumedPx.coerceAtLeast(0f)
        backlogPx = (backlogPx - consumed).coerceAtLeast(0f)
        if (lastRequestedScrollPx > MotionEpsilonPx && consumed + MotionEpsilonPx < lastRequestedScrollPx) {
            velocityPxPerSecond = if (lastDeltaSeconds > 0f) consumed / lastDeltaSeconds else 0f
        }
        if (remainingDistancePx <= MotionEpsilonPx) {
            segmentCount = 0
            backlogPx = 0f
            velocityPxPerSecond = 0f
            lastVelocityViewportsPerSecond = 0f
        }
    }

    fun isSettled(
        observedDistancePx: Float,
        settleDistancePx: Float,
        settleVelocityPxPerSecond: Float,
    ): Boolean =
        observedDistancePx <= settleDistancePx &&
            plannedRemainingPx() <= settleDistancePx &&
            velocityPxPerSecond <= settleVelocityPxPerSecond

    internal fun plannedRemainingPx(): Float {
        var remaining = backlogPx
        for (index in 0 until segmentCount) {
            remaining += (distancesPx[index] - generatedPx[index]).coerceAtLeast(0f)
        }
        return remaining
    }

    private fun addSegment(distancePx: Float, nowNanos: Long) {
        if (segmentCount > 0 && startNanos[segmentCount - 1] == nowNanos) {
            distancesPx[segmentCount - 1] += distancePx
            return
        }
        if (segmentCount >= MaxActiveSegments) {
            backlogPx += distancePx
            return
        }
        distancesPx[segmentCount] = distancePx
        generatedPx[segmentCount] = 0f
        startNanos[segmentCount] = nowNanos
        segmentCount += 1
    }

    private fun advanceSegments(nowNanos: Long) {
        val durationNanos = spec.durationMillis * NanosPerMillisecond
        var writeIndex = 0
        for (readIndex in 0 until segmentCount) {
            val elapsed = (nowNanos - startNanos[readIndex]).coerceAtLeast(0L)
            val fraction = (elapsed.toDouble() / durationNanos).toFloat().coerceIn(0f, 1f)
            val desired = distancesPx[readIndex] * spec.easing.transform(fraction)
            val newlyGenerated = (desired - generatedPx[readIndex]).coerceAtLeast(0f)
            backlogPx += newlyGenerated
            generatedPx[readIndex] = desired

            if (fraction < 1f && distancesPx[readIndex] - generatedPx[readIndex] > MotionEpsilonPx) {
                if (writeIndex != readIndex) {
                    distancesPx[writeIndex] = distancesPx[readIndex]
                    generatedPx[writeIndex] = generatedPx[readIndex]
                    startNanos[writeIndex] = startNanos[readIndex]
                }
                writeIndex += 1
            }
        }
        segmentCount = writeIndex
    }

    private fun reconcileShrink(observedDistancePx: Float, thresholdPx: Float) {
        var excess = plannedRemainingPx() - observedDistancePx
        if (excess <= thresholdPx) return

        for (index in segmentCount - 1 downTo 0) {
            val future = (distancesPx[index] - generatedPx[index]).coerceAtLeast(0f)
            val removed = min(excess, future)
            distancesPx[index] -= removed
            excess -= removed
            if (excess <= MotionEpsilonPx) break
        }
        compactEmptySegments()
        if (excess > MotionEpsilonPx) backlogPx = (backlogPx - excess).coerceAtLeast(0f)
    }

    private fun compactEmptySegments() {
        var writeIndex = 0
        for (readIndex in 0 until segmentCount) {
            if (distancesPx[readIndex] - generatedPx[readIndex] <= MotionEpsilonPx) continue
            if (writeIndex != readIndex) {
                distancesPx[writeIndex] = distancesPx[readIndex]
                generatedPx[writeIndex] = generatedPx[readIndex]
                startNanos[writeIndex] = startNanos[readIndex]
            }
            writeIndex += 1
        }
        segmentCount = writeIndex
    }

    private fun updateNormalizedVelocity(viewportExtentPx: Float) {
        lastVelocityViewportsPerSecond = velocityPxPerSecond / viewportExtentPx.coerceAtLeast(1f)
    }

    private fun moveTowards(current: Float, target: Float, maximumDelta: Float): Float = when {
        current < target -> min(current + maximumDelta, target)
        current > target -> maxOf(current - maximumDelta, target)
        else -> current
    }

    companion object {
        const val MaxActiveSegments = 32
        private const val UnsetNanos = Long.MIN_VALUE
        private const val NanosPerMillisecond = 1_000_000L
        private const val NanosPerSecond = 1_000_000_000.0
        private const val MaxFrameDeltaSeconds = 1f / 30f
        private const val MotionEpsilonPx = 0.001f
    }
}
