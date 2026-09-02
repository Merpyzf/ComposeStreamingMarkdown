package com.zhijian.composestreamingmarkdown.compose

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PassiveFollowTimelineTest {
    @Test
    fun `swift-like easing has zero-edge velocity and a half-time midpoint`() {
        assertEquals(0f, SwiftLikeSmoothEasing.transform(0f), 0.0001f)
        assertEquals(0.15625f, SwiftLikeSmoothEasing.transform(0.25f), 0.0001f)
        assertEquals(0.5f, SwiftLikeSmoothEasing.transform(0.5f), 0.0001f)
        assertEquals(0.84375f, SwiftLikeSmoothEasing.transform(0.75f), 0.0001f)
        assertEquals(1f, SwiftLikeSmoothEasing.transform(1f), 0.0001f)

        val edgeStep = 0.001f
        assertTrue(SwiftLikeSmoothEasing.transform(edgeStep) < edgeStep)
        assertTrue(1f - SwiftLikeSmoothEasing.transform(1f - edgeStep) < edgeStep)
    }

    @Test
    fun `small growth reaches half at 80ms and settles at 160ms`() {
        val simulation = TimelineSimulation()
        simulation.grow(40f, atMillis = 0)

        simulation.frame(0)
        assertEquals(0f, simulation.positionPx, 0.01f)
        simulation.frame(40)
        simulation.frame(80)
        assertEquals(20f, simulation.positionPx, 2f)
        simulation.frame(120)
        simulation.frame(160)

        assertEquals(40f, simulation.positionPx, 0.01f)
        assertTrue(simulation.isSettled())
    }

    @Test
    fun `retargeted growth keeps each segment absolute start time`() {
        val spec = PassiveFollowMotionSpec(
            maxVelocityViewportsPerSecond = 100f,
            maxAccelerationViewportsPerSecondSquared = 1_000f,
        )
        val simulation = TimelineSimulation(spec)
        val starts = listOf(0L, 80L, 150L)
        val checkpoints = listOf(0L, 40L, 80L, 120L, 150L, 160L, 200L, 240L, 310L)

        checkpoints.forEach { time ->
            if (time in starts) simulation.grow(10f, time)
            simulation.frame(time)
            val expected = starts.sumOf { start ->
                if (start > time) {
                    0.0
                } else {
                    val fraction = ((time - start) / 160.0).coerceIn(0.0, 1.0).toFloat()
                    (10f * SwiftLikeSmoothEasing.transform(fraction)).toDouble()
                }
            }.toFloat()
            assertEquals("trajectory at ${time}ms", expected, simulation.positionPx, 0.05f)
        }
        assertEquals(30f, simulation.positionPx, 0.01f)
    }

    @Test
    fun `global speed and acceleration remain bounded without reverse or overshoot`() {
        val simulation = TimelineSimulation()
        simulation.grow(10_000f, 0)

        for (frame in 0..60) {
            simulation.frame((frame * 16L).coerceAtMost(960L))
            assertTrue(simulation.timeline.lastRequestedScrollPx >= 0f)
            assertTrue(simulation.timeline.lastVelocityViewportsPerSecond <= 2f + 0.001f)
            assertTrue(
                simulation.timeline.lastAccelerationViewportsPerSecondSquared <= 12f + 0.001f,
            )
            assertTrue(simulation.positionPx <= 10_000f + 0.001f)
        }
    }

    @Test
    fun `active segments are bounded and shortened content never animates backward`() {
        val simulation = TimelineSimulation(
            PassiveFollowMotionSpec(
                maxVelocityViewportsPerSecond = 100f,
                maxAccelerationViewportsPerSecondSquared = 1_000f,
            ),
        )
        repeat(48) { index -> simulation.grow(1f, index.toLong()) }
        assertEquals(PassiveFollowTimeline.MaxActiveSegments, simulation.timeline.activeSegmentCount)

        simulation.frame(80)
        val positionBeforeShrink = simulation.positionPx
        simulation.shrinkRemainingTo(2f, atMillis = 81)
        simulation.frame(100)

        assertTrue(simulation.positionPx >= positionBeforeShrink)
        assertTrue(simulation.timeline.lastRequestedScrollPx >= 0f)
        assertTrue(simulation.remainingDistancePx >= 0f)
    }

    @Test
    fun `segment overflow moves into backlog without losing distance`() {
        val simulation = TimelineSimulation(
            PassiveFollowMotionSpec(
                maxVelocityViewportsPerSecond = 100f,
                maxAccelerationViewportsPerSecondSquared = 1_000f,
            ),
        )
        repeat(48) { index -> simulation.grow(1f, index.toLong()) }

        listOf(80L, 160L, 240L, 280L).forEach(simulation::frame)

        assertEquals(48f, simulation.positionPx, 0.01f)
        assertEquals(0f, simulation.remainingDistancePx, 0.01f)
        assertEquals(0f, simulation.timeline.plannedRemainingPx(), 0.01f)
    }

    @Test
    fun `60hz and 120hz normalized checkpoints remain within two percent of a viewport`() {
        val sixtyHz = simulateFrames(frameMillis = 1_000.0 / 60.0)
        val oneTwentyHz = simulateFrames(frameMillis = 1_000.0 / 120.0)

        sixtyHz.zip(oneTwentyHz).forEachIndexed { index, (sixty, oneTwenty) ->
            assertTrue(
                "checkpoint $index differs by ${abs(sixty - oneTwenty)}px",
                abs(sixty - oneTwenty) <= 20f,
            )
        }
    }

    @Test
    fun `non-zero system scale preserves the normalized follow trajectory`() {
        val base = FollowMotionSpec()
        val half = base.scaledForDurationScale(0.5f)
        val double = base.scaledForDurationScale(2f)

        assertEquals(80, half.passive.durationMillis)
        assertEquals(320, double.passive.durationMillis)
        assertEquals(110, half.returnToLatest.durationMillis)
        assertEquals(440, double.returnToLatest.durationMillis)
        assertEquals(
            base.passive.maxVelocityViewportsPerSecond * 2f,
            half.passive.maxVelocityViewportsPerSecond,
            0.0001f,
        )
        assertEquals(
            base.passive.maxAccelerationViewportsPerSecondSquared / 4f,
            double.passive.maxAccelerationViewportsPerSecondSquared,
            0.0001f,
        )

        val expected = normalizedPositions(base.passive)
        listOf(half.passive, double.passive).forEach { scaled ->
            val actual = normalizedPositions(scaled)
            expected.zip(actual).forEach { (left, right) ->
                assertEquals(left, right, 0.5f)
            }
        }
    }

    @Test
    fun `settle latency starts at the latest retarget rather than the whole generation`() {
        val telemetry = FollowMotionTelemetry()
        telemetry.onRunStarted(0L)
        telemetry.onRetarget(1_000L * NanosPerMillisecond)
        telemetry.onRunSettled(1_180L * NanosPerMillisecond)

        assertEquals(180.0, telemetry.snapshot().settleLatencyP95Millis, 0.01)
    }

    private fun simulateFrames(frameMillis: Double): List<Float> {
        val simulation = TimelineSimulation()
        simulation.grow(40f, 0)
        val checkpoints = listOf(40L, 80L, 120L, 160L)
        val samples = mutableListOf<Float>()
        var nextFrame = 0.0
        checkpoints.forEach { checkpoint ->
            while (nextFrame < checkpoint) {
                simulation.frame(nextFrame.toLong())
                nextFrame += frameMillis
            }
            simulation.frame(checkpoint)
            samples += simulation.positionPx
            nextFrame = checkpoint + frameMillis
        }
        return samples
    }

    private fun normalizedPositions(spec: PassiveFollowMotionSpec): List<Float> {
        val simulation = TimelineSimulation(spec)
        simulation.grow(40f, 0)
        var frameMillis = 0L
        return listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { fraction ->
            val targetMillis = (spec.durationMillis * fraction).toLong()
            while (frameMillis < targetMillis) {
                frameMillis = minOf(frameMillis + 8L, targetMillis)
                simulation.frame(frameMillis)
            }
            if (targetMillis == 0L) simulation.frame(0)
            simulation.positionPx
        }
    }

    private class TimelineSimulation(
        spec: PassiveFollowMotionSpec = PassiveFollowMotionSpec(),
        private val viewportPx: Float = 1_000f,
    ) {
        val timeline = PassiveFollowTimeline(spec)
        var remainingDistancePx = 0f
            private set
        var positionPx = 0f
            private set

        fun grow(distancePx: Float, atMillis: Long) {
            remainingDistancePx += distancePx
            timeline.retarget(
                observedDistancePx = remainingDistancePx,
                viewportExtentPx = viewportPx,
                nowNanos = atMillis * NanosPerMillisecond,
                thresholdPx = 0.001f,
            )
        }

        fun shrinkRemainingTo(distancePx: Float, atMillis: Long) {
            remainingDistancePx = distancePx.coerceAtLeast(0f)
            timeline.retarget(
                observedDistancePx = remainingDistancePx,
                viewportExtentPx = viewportPx,
                nowNanos = atMillis * NanosPerMillisecond,
                thresholdPx = 0.001f,
            )
        }

        fun frame(atMillis: Long) {
            timeline.retarget(
                observedDistancePx = remainingDistancePx,
                viewportExtentPx = viewportPx,
                nowNanos = atMillis * NanosPerMillisecond,
                thresholdPx = 0.001f,
            )
            val requested = timeline.nextScrollDeltaPx(
                nowNanos = atMillis * NanosPerMillisecond,
                observedDistancePx = remainingDistancePx,
                viewportExtentPx = viewportPx,
            )
            val consumed = requested.coerceAtMost(remainingDistancePx)
            remainingDistancePx -= consumed
            positionPx += consumed
            timeline.onScrollConsumed(consumed, remainingDistancePx)
        }

        fun isSettled(): Boolean = timeline.isSettled(
            observedDistancePx = remainingDistancePx,
            settleDistancePx = 0.5f,
            settleVelocityPxPerSecond = 4f,
        )
    }

    private companion object {
        const val NanosPerMillisecond = 1_000_000L
    }
}
