package com.zhijian.composestreamingmarkdown.compose

import org.junit.Assert.assertSame
import org.junit.Test

class SessionRevealBackendBindingTest {
    @Test
    fun `ledger keeps the backend when the same session leaves and re-enters composition`() {
        val ledger = RevealLedger()

        assertSame(
            DrawPhaseTextRevealBackend,
            ledger.resolveBackend("first", DrawPhaseTextRevealBackend),
        )
        // A fresh Composable invocation has no local binding to reuse. The longer-lived ledger is
        // therefore the owner that keeps the original decision for this still-active session.
        assertSame(
            DrawPhaseTextRevealBackend,
            ledger.resolveBackend("first", RecordedDrawPhaseTextRevealBackend),
        )
        assertSame(
            RecordedDrawPhaseTextRevealBackend,
            ledger.resolveBackend("second", RecordedDrawPhaseTextRevealBackend),
        )
        assertSame(
            RecordedDrawPhaseTextRevealBackend,
            ledger.resolveBackend("second", DrawPhaseTextRevealBackend),
        )
    }
}
