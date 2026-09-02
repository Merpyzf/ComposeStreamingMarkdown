package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Connects a controller to one vertical viewport without transferring scroll ownership to Markdown. */
@Composable
fun StreamingFollowEffect(
    controller: StreamingFollowController,
    viewport: ScrollViewportAdapter,
    motionSpec: FollowMotionSpec = FollowMotionSpec(),
    resumeThreshold: Dp = 24.dp,
    pauseThreshold: Dp = 48.dp,
    telemetry: FollowMotionTelemetry? = null,
) {
    val density = LocalDensity.current
    val resumeThresholdPx = with(density) { resumeThreshold.toPx() }
    val pauseThresholdPx = with(density) { pauseThreshold.toPx() }
    val settleDistancePx = with(density) { motionSpec.passive.settleDistance.toPx() }

    LaunchedEffect(controller, viewport, resumeThresholdPx, pauseThresholdPx) {
        viewport.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> controller.onUserScrollStart()
                is DragInteraction.Stop,
                is DragInteraction.Cancel,
                -> controller.onUserScrollEnd(
                    distanceToEndPx = viewport.snapshot().distanceToEndPx,
                    resumeThresholdPx = resumeThresholdPx,
                    pauseThresholdPx = pauseThresholdPx,
                )
            }
        }
    }

    LaunchedEffect(
        controller,
        viewport,
        motionSpec,
        resumeThresholdPx,
        settleDistancePx,
        telemetry,
    ) {
        coroutineScope {
            var motionJob: Job? = null
            var passiveRequestVersion = 0L
            var finalFlushRequestVersion = NoRequestVersion
            var passiveMotionGeneration = 0L

            fun durationScale(): Float =
                coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f

            fun reduceMotion(): Boolean = !motionSpec.enabled || durationScale() == 0f

            suspend fun cancelCurrentMotion() {
                passiveMotionGeneration += 1
                motionJob?.cancelAndJoin()
                motionJob = null
                finalFlushRequestVersion = NoRequestVersion
                telemetry?.onRunCancelled()
            }

            suspend fun runPassiveFollow(): Long {
                if (reduceMotion()) {
                    viewport.snapToEnd(MutatePriority.Default)
                    val processedVersion = passiveRequestVersion
                    if (finalFlushRequestVersion <= processedVersion) {
                        finalFlushRequestVersion = NoRequestVersion
                    }
                    return processedVersion
                }

                val effectiveMotionSpec = motionSpec.scaledForDurationScale(durationScale())
                val settleVelocityPxPerSecond = with(density) {
                    effectiveMotionSpec.passive.settleVelocityDpPerSecond.dp.toPx()
                }
                val timeline = PassiveFollowTimeline(effectiveMotionSpec.passive)
                val startedNanos = withFrameNanos { it }
                telemetry?.onRunStarted(startedNanos)
                var seenRequestVersion = -1L
                var settledFrames = 0
                var lastFrameNanos = startedNanos
                var didSettle = false

                viewport.mutateScroll(MutatePriority.Default) {
                    while (
                        coroutineContext.isActive &&
                        controller.state.value is StreamingFollowState.Following
                    ) {
                        val frameNanos = withFrameNanos { it }
                        lastFrameNanos = frameNanos
                        if (reduceMotion()) {
                            val current = snapshot()
                            scrollBy(current.distanceToEndPx)
                            timeline.reset()
                            seenRequestVersion = passiveRequestVersion
                            didSettle = true
                            break
                        }
                        val requestVersionAtFrameStart = passiveRequestVersion
                        if (requestVersionAtFrameStart != seenRequestVersion) {
                            seenRequestVersion = requestVersionAtFrameStart
                            settledFrames = 0
                        }

                        val before = snapshot()
                        if (
                            timeline.retarget(
                                observedDistancePx = before.distanceToEndPx,
                                viewportExtentPx = before.viewportExtentPx,
                                nowNanos = frameNanos,
                                thresholdPx = settleDistancePx,
                            )
                        ) {
                            telemetry?.onRetarget(frameNanos)
                        }

                        val requestedScroll = timeline.nextScrollDeltaPx(
                            nowNanos = frameNanos,
                            observedDistancePx = before.distanceToEndPx,
                            viewportExtentPx = before.viewportExtentPx,
                        )
                        val consumedScroll = if (requestedScroll > 0f) {
                            scrollBy(requestedScroll).coerceAtLeast(0f)
                        } else {
                            0f
                        }
                        val after = snapshot()
                        timeline.onScrollConsumed(
                            consumedPx = consumedScroll,
                            remainingDistancePx = after.distanceToEndPx,
                        )
                        telemetry?.onFrame(
                            consumedScrollPx = consumedScroll,
                            velocityViewportsPerSecond = timeline.lastVelocityViewportsPerSecond,
                            accelerationViewportsPerSecondSquared =
                                timeline.lastAccelerationViewportsPerSecondSquared,
                            activeSegments = timeline.activeSegmentCount,
                            isDistanceExact = after.isDistanceExact,
                        )

                        val settled = timeline.isSettled(
                            observedDistancePx = after.distanceToEndPx,
                            settleDistancePx = settleDistancePx,
                            settleVelocityPxPerSecond = settleVelocityPxPerSecond,
                        )
                        val finalFlushPendingForSeenVersion =
                            finalFlushRequestVersion != NoRequestVersion &&
                                finalFlushRequestVersion <= seenRequestVersion
                        if (
                            settled &&
                            seenRequestVersion == passiveRequestVersion &&
                            (!finalFlushPendingForSeenVersion || after.isDistanceExact)
                        ) {
                            settledFrames += 1
                        } else {
                            settledFrames = 0
                        }

                        // One extra quiet frame closes the race between a presentation callback
                        // and the following layout pass. Final flush also consumes the sub-dp tail.
                        if (settledFrames >= QuietFramesBeforeSettle) {
                            if (finalFlushPendingForSeenVersion) {
                                if (after.distanceToEndPx > 0f) {
                                    scrollBy(after.distanceToEndPx)
                                }
                                if (finalFlushRequestVersion <= seenRequestVersion) {
                                    finalFlushRequestVersion = NoRequestVersion
                                }
                            }
                            didSettle = true
                            break
                        }
                    }
                }
                if (didSettle) {
                    telemetry?.onRunSettled(lastFrameNanos)
                } else {
                    telemetry?.onRunCancelled()
                }
                return seenRequestVersion
            }

            fun ensurePassiveMotion() {
                if (motionJob?.isActive == true) return
                val runGeneration = passiveMotionGeneration
                motionJob = launch {
                    var processedVersion = NoRequestVersion
                    try {
                        processedVersion = runPassiveFollow()
                    } catch (_: CancellationException) {
                        // User input and explicit ownership transitions are expected cancellation.
                        telemetry?.onRunCancelled()
                    } finally {
                        motionJob = null
                        // A geometry/final request can arrive while a settled runner is closing.
                        // Relaunch it here so that narrow hand-off window cannot strand the tail.
                        if (
                            runGeneration == passiveMotionGeneration &&
                            controller.state.value is StreamingFollowState.Following &&
                            processedVersion != NoRequestVersion &&
                            processedVersion != passiveRequestVersion
                        ) {
                            ensurePassiveMotion()
                        }
                    }
                }
            }

            fun launchPassiveMotion(isFinalFlush: Boolean) {
                passiveRequestVersion += 1
                if (isFinalFlush) finalFlushRequestVersion = passiveRequestVersion
                ensurePassiveMotion()
            }

            suspend fun runReturnToLatest() {
                if (reduceMotion()) {
                    viewport.snapToEnd(MutatePriority.UserInput)
                } else {
                    val effectiveMotionSpec = motionSpec.scaledForDurationScale(durationScale())
                    val initial = viewport.snapshot()
                    if (
                        !initial.isDistanceExact ||
                        initial.distanceToEndPx >
                        initial.viewportExtentPx *
                        effectiveMotionSpec.returnToLatest.prepositionThresholdInViewports
                    ) {
                        viewport.prepositionNearEnd(MutatePriority.UserInput)
                    }
                    viewport.mutateScroll(MutatePriority.UserInput) {
                        var previousFraction = 0f
                        animate(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = tween(
                                durationMillis = effectiveMotionSpec.returnToLatest.durationMillis,
                                easing = effectiveMotionSpec.returnToLatest.easing,
                            ),
                        ) { fraction, _ ->
                            val remaining = snapshot().distanceToEndPx
                            val normalizedStep = if (fraction >= 1f) {
                                1f
                            } else {
                                ((fraction - previousFraction) /
                                    (1f - previousFraction).coerceAtLeast(MinimumRemainingFraction))
                                    .coerceIn(0f, 1f)
                            }
                            scrollBy(remaining * normalizedStep)
                            previousFraction = fraction
                        }
                    }
                }
                controller.onReturnToLatestFinished(
                    distanceToEndPx = viewport.snapshot().distanceToEndPx,
                    resumeThresholdPx = resumeThresholdPx,
                )
            }

            if (
                reduceMotion() &&
                controller.state.value is StreamingFollowState.Following &&
                viewport.snapshot().distanceToEndPx > 0f
            ) {
                viewport.snapToEnd(MutatePriority.Default)
            }

            controller.commands.collect { command ->
                when (command) {
                    StreamingFollowCommand.StopProgrammaticScroll -> cancelCurrentMotion()
                    StreamingFollowCommand.PassiveFollow ->
                        if (controller.state.value is StreamingFollowState.Following) {
                            launchPassiveMotion(isFinalFlush = false)
                        }

                    StreamingFollowCommand.FinalFlush ->
                        if (controller.state.value is StreamingFollowState.Following) {
                            launchPassiveMotion(isFinalFlush = true)
                        }

                    StreamingFollowCommand.ReturnToLatest -> {
                        cancelCurrentMotion()
                        motionJob = launch {
                            try {
                                runReturnToLatest()
                            } catch (_: CancellationException) {
                                // A new user drag owns the viewport now.
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val QuietFramesBeforeSettle = 2
private const val MinimumRemainingFraction = 0.0001f
private const val NoRequestVersion = Long.MIN_VALUE
