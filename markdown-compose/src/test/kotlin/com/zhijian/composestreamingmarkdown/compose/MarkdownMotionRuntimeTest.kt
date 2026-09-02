package com.zhijian.composestreamingmarkdown.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMotionRuntimeTest {
    @Test
    fun `disabling motion settles every timeline and re-enabling never dims content`() {
        val timeSource = MutableRevealTimeSource(1_000L)
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "Hello", revision = 1)
        val block = inserted.document.blocks.single()
        ledger.apply(inserted, nowMillis = timeSource.nowMillis(), motionSpec = MarkdownMotionSpec())
        val runtime = MarkdownMotionRuntime(
            frameClock = RevealFrameClock(timeSource.nowMillis()),
            ledger = ledger,
            timeSource = timeSource,
        )

        assertFalse(ledger.frame(block.id, block.renderedText.length, 1_000L).isFullyVisible)

        runtime.updatePolicy(isSpecEnabled = false, isRevisionSuppressed = false)

        assertFalse(runtime.isEnabled)
        assertEquals(0f, runtime.durationScale, 0f)
        assertEquals(1L, runtime.epoch)
        assertTrue(ledger.frame(block.id, block.renderedText.length, 1_000L).isFullyVisible)

        runtime.updatePolicy(isSpecEnabled = true, isRevisionSuppressed = false)

        assertTrue(runtime.isEnabled)
        assertEquals(1f, runtime.durationScale, 0f)
        assertEquals(2L, runtime.epoch)
        assertTrue(ledger.frame(block.id, block.renderedText.length, 1_000L).isFullyVisible)
    }

    @Test
    fun `selection suppression and zero system scale share the one-way settle policy`() {
        val timeSource = MutableRevealTimeSource(2_000L)
        val ledger = RevealLedger()
        val inserted = transitionState(initialComposeState(), "Selected", revision = 1)
        val block = inserted.document.blocks.single()
        ledger.apply(inserted, nowMillis = timeSource.nowMillis(), motionSpec = MarkdownMotionSpec())
        val runtime = MarkdownMotionRuntime(
            frameClock = RevealFrameClock(timeSource.nowMillis()),
            ledger = ledger,
            timeSource = timeSource,
        )

        runtime.updatePolicy(isSpecEnabled = true, isRevisionSuppressed = true)
        assertFalse(runtime.isEnabled)
        assertEquals(0f, runtime.frameClock.durationScale, 0f)
        assertTrue(ledger.frame(block.id, block.renderedText.length, 2_000L).isFullyVisible)

        runtime.updatePolicy(
            isSpecEnabled = true,
            isRevisionSuppressed = false,
            systemDurationScale = 0f,
        )
        assertFalse(runtime.isEnabled)
        assertEquals(0f, runtime.durationScale, 0f)

        runtime.updatePolicy(
            isSpecEnabled = true,
            isRevisionSuppressed = false,
            systemDurationScale = 1f,
        )
        assertTrue(runtime.isEnabled)
        assertTrue(ledger.frame(block.id, block.renderedText.length, 2_000L).isFullyVisible)
    }

    @Test
    fun `unchanged policy does not advance epoch and negative system scale is rejected`() {
        val timeSource = MutableRevealTimeSource(0L)
        val runtime = MarkdownMotionRuntime(
            frameClock = RevealFrameClock(0L),
            ledger = RevealLedger(),
            timeSource = timeSource,
        )

        runtime.updatePolicy(isSpecEnabled = true, isRevisionSuppressed = false)
        assertEquals(0L, runtime.epoch)
        assertThrows(IllegalArgumentException::class.java) {
            runtime.updatePolicy(
                isSpecEnabled = true,
                isRevisionSuppressed = false,
                systemDurationScale = -1f,
            )
        }
    }

    @Test
    fun `draw phase alpha resolves to settled value immediately after policy suppression`() {
        val runtime = MarkdownMotionRuntime(
            frameClock = RevealFrameClock(0L),
            ledger = RevealLedger(),
            timeSource = MutableRevealTimeSource(0L),
        )

        assertEquals(0.35f, runtime.visualAlpha(animatedAlpha = 0.35f, settledAlpha = 1f), 0f)

        runtime.updatePolicy(isSpecEnabled = true, isRevisionSuppressed = true)

        assertEquals(1f, runtime.visualAlpha(animatedAlpha = 0.35f, settledAlpha = 1f), 0f)
        assertEquals(0f, runtime.visualAlpha(animatedAlpha = 0.65f, settledAlpha = 0f), 0f)
    }

    private class MutableRevealTimeSource(private var nowMillis: Long) : RevealTimeSource {
        override fun nowMillis(): Long = nowMillis
    }
}
