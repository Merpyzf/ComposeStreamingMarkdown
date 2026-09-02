package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import com.zhijian.composestreamingmarkdown.core.BlockId
import kotlin.coroutines.coroutineContext

/**
 * Single presentation owner for the reveal clock and transient-motion policy.
 *
 * Resource acquisition never depends on this object. Renderers only use [epoch] to settle or start
 * their visual transition for a result that has already been accepted by its lifecycle owner.
 */
@Stable
internal class MarkdownMotionRuntime(
    val frameClock: RevealFrameClock,
    private val ledger: RevealLedger,
    private val timeSource: RevealTimeSource,
) {
    private var isSpecEnabled = true
    private var isRevisionSuppressed = false
    private var systemDurationScale = 1f

    var epoch by mutableLongStateOf(0L)
        private set

    val isEnabled: Boolean
        get() = frameClock.durationScale > 0f

    val durationScale: Float
        get() = frameClock.durationScale

    /**
     * Resolves a resource/chrome alpha in draw phase so a policy change is visible on the very
     * next draw, without waiting for [epoch] to launch a successor visual effect.
     */
    fun visualAlpha(animatedAlpha: Float, settledAlpha: Float): Float =
        if (isEnabled) animatedAlpha else settledAlpha

    fun updatePolicy(
        isSpecEnabled: Boolean,
        isRevisionSuppressed: Boolean,
        systemDurationScale: Float = this.systemDurationScale,
    ) {
        require(systemDurationScale >= 0f) { "Motion duration scale must be non-negative" }
        val previousScale = frameClock.durationScale
        val policyChanged = this.isSpecEnabled != isSpecEnabled ||
            this.isRevisionSuppressed != isRevisionSuppressed ||
            this.systemDurationScale != systemDurationScale
        if (!policyChanged) return

        this.isSpecEnabled = isSpecEnabled
        this.isRevisionSuppressed = isRevisionSuppressed
        this.systemDurationScale = systemDurationScale
        val nextScale = if (isSpecEnabled && !isRevisionSuppressed) systemDurationScale else 0f
        frameClock.durationScale = nextScale
        if (previousScale != nextScale) {
            // A scale or policy change is one-way for content already on screen.
            ledger.updateDurationScale(nextScale, timeSource.nowMillis())
        }
        if (nextScale == 0f) ledger.settleAll()
        epoch += 1L
    }

    suspend fun refreshSystemDurationScale() {
        val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        updatePolicy(
            isSpecEnabled = isSpecEnabled,
            isRevisionSuppressed = isRevisionSuppressed,
            systemDurationScale = scale,
        )
    }
}

@Composable
internal fun rememberMarkdownMotionRuntime(
    ledger: RevealLedger,
    timeSource: RevealTimeSource,
    isSpecEnabled: Boolean,
    isRevisionSuppressed: Boolean,
): MarkdownMotionRuntime {
    val clock = remember(ledger, timeSource) { RevealFrameClock(timeSource.nowMillis()) }
    val runtime = remember(ledger, timeSource, clock) {
        MarkdownMotionRuntime(
            frameClock = clock,
            ledger = ledger,
            timeSource = timeSource,
        )
    }
    val effectScope = rememberCoroutineScope()
    val compositionScale = effectScope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    SideEffect {
        runtime.updatePolicy(
            isSpecEnabled = isSpecEnabled,
            isRevisionSuppressed = isRevisionSuppressed,
            systemDurationScale = compositionScale,
        )
    }

    val activityVersion = ledger.activityVersion
    LaunchedEffect(runtime, activityVersion) {
        do {
            runtime.refreshSystemDurationScale()
            clock.nowMillis = timeSource.nowMillis()
            withFrameNanos { frameTimeNanos ->
                clock.nowMillis = timeSource.frameTimeMillis(frameTimeNanos)
                clock.frameEpoch = if (clock.frameEpoch == Long.MAX_VALUE) {
                    Long.MAX_VALUE
                } else {
                    clock.frameEpoch + 1L
                }
            }
        } while (ledger.hasActiveAnimations(clock.nowMillis))
    }
    return runtime
}

/** Applies only the shared BlockEnter timeline; resource-local transitions remain independent. */
internal fun Modifier.revealBlockEnterAlpha(
    blockId: BlockId,
    ledger: RevealLedger,
    frameClock: RevealFrameClock,
): Modifier = drawWithCache {
    val paint = Paint()
    val layerBounds = Rect(0f, 0f, size.width, size.height)
    onDrawWithContent {
        val alpha = ledger.blockAlphaAt(blockId, frameClock.nowMillis)
        if (alpha >= 1f) {
            drawContent()
        } else if (alpha > 0f) {
            paint.alpha = alpha
            drawContext.canvas.saveLayer(layerBounds, paint)
            try {
                drawContent()
            } finally {
                drawContext.canvas.restore()
            }
        }
    }
}
