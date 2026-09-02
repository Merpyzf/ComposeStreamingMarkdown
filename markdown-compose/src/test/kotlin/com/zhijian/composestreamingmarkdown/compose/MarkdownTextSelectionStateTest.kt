package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.ui.geometry.Offset
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextSelectionStateTest {
    @Test
    fun `selection freezes presentation while latest revision keeps advancing`() {
        val initial = transitionState(initialComposeState(), "first", revision = 1)
        val latest = transitionState(initial, "first latest", revision = 2)
        val selectionState = MarkdownTextSelectionState()
        selectionState.synchronizeIncoming(initial)

        selectionState.onRegionSelectionChanged(
            regionKey = "adjacent:first",
            selectedText = "first",
        )
        selectionState.synchronizeIncoming(latest)

        assertTrue(selectionState.isSelectionActive)
        assertEquals(1L, selectionState.frozenDocumentRevision)
        assertEquals(1L, selectionState.stateForPresentation(latest).documentRevision)

        selectionState.clearSelection()
        val resumed = selectionState.stateForPresentation(latest)
        assertFalse(selectionState.isSelectionActive)
        assertNull(selectionState.frozenDocumentRevision)
        assertEquals(2L, resumed.documentRevision)
        assertNull(resumed.diff)
        assertTrue(resumed.motionPlan.intents.isEmpty())
    }

    @Test
    fun `select more callback receives selected text and fixed semantic snapshot once`() {
        val state = transitionState(initialComposeState(), "你好 😀", revision = 1)
            .copy(phase = StreamingSessionPhase.Streaming)
        val requests = mutableListOf<MarkdownSelectMoreTextRequest>()
        val selectionState = MarkdownTextSelectionState()
        selectionState.updateCallback(requests::add)
        selectionState.synchronizeIncoming(state)
        selectionState.onRegionSelectionChanged(
            regionKey = "adjacent:first",
            selectedText = "你好",
        )

        selectionState.requestSelectMore("adjacent:first")

        assertEquals(1, requests.size)
        assertEquals("你好", requests.single().selectedText)
        assertEquals("你好 😀", requests.single().snapshot.plainText)
        assertEquals("你好 😀", requests.single().snapshot.markdownSource)
        assertEquals(1L, requests.single().snapshot.documentRevision)
    }

    @Test
    fun `new session clears a frozen selection immediately`() {
        val first = transitionState(initialComposeState(), "old", revision = 1)
        val selectionState = MarkdownTextSelectionState()
        selectionState.synchronizeIncoming(first)
        selectionState.onRegionSelectionChanged(
            regionKey = "adjacent:first",
            selectedText = "old",
        )
        val reset = initialComposeState().copy(sessionId = "new-session")

        selectionState.synchronizeIncoming(reset)

        assertFalse(selectionState.isSelectionActive)
        assertNull(selectionState.frozenDocumentRevision)
        assertEquals("new-session", selectionState.stateForPresentation(reset).sessionId)
    }

    @Test
    fun `cross region activation keeps the frozen revision until the new region selects`() {
        val initial = transitionState(initialComposeState(), "first", revision = 1)
        val latest = transitionState(initial, "first latest", revision = 2)
        val selectionState = MarkdownTextSelectionState()
        selectionState.synchronizeIncoming(initial)
        selectionState.onRegionSelectionChanged(
            regionKey = "AdjacentText:first",
            selectedText = "first",
        )
        selectionState.synchronizeIncoming(latest)

        selectionState.requestRegionActivation(
            regionKey = "IndependentText:code",
            position = Offset(20f, 12f),
        )
        selectionState.onRegionSelectionChanged(
            regionKey = "AdjacentText:first",
            selectedText = "",
        )

        assertTrue(selectionState.isSelectionActive)
        assertEquals(1L, selectionState.frozenDocumentRevision)
        assertFalse(selectionState.shouldInstallRegion("AdjacentText:first"))
        assertTrue(selectionState.shouldInstallRegion("IndependentText:code"))
        assertEquals(1L, selectionState.stateForPresentation(latest).documentRevision)

        selectionState.completeRegionActivation(
            regionKey = "IndependentText:code",
            selectedText = "code",
        )

        assertTrue(selectionState.isSelectionActive)
        assertTrue(selectionState.shouldInstallRegion("IndependentText:code"))
        assertEquals(1L, selectionState.frozenDocumentRevision)

        selectionState.clearSelection()
        assertEquals(2L, selectionState.stateForPresentation(latest).documentRevision)
    }

    @Test
    fun `failed cross region activation ends selection and publishes latest without motion`() {
        val initial = transitionState(initialComposeState(), "first", revision = 1)
        val latest = transitionState(initial, "first latest", revision = 2)
        val selectionState = MarkdownTextSelectionState()
        selectionState.synchronizeIncoming(initial)
        selectionState.onRegionSelectionChanged(
            regionKey = "AdjacentText:first",
            selectedText = "first",
        )
        selectionState.synchronizeIncoming(latest)

        selectionState.requestRegionActivation(
            regionKey = "IndependentText:code",
            position = Offset(20f, 12f),
        )
        selectionState.onRegionSelectionChanged(
            regionKey = "AdjacentText:first",
            selectedText = "",
        )
        selectionState.completeRegionActivation(
            regionKey = "IndependentText:code",
            selectedText = "",
        )

        val resumed = selectionState.stateForPresentation(latest)
        assertFalse(selectionState.isSelectionActive)
        assertNull(selectionState.frozenDocumentRevision)
        assertEquals(2L, resumed.documentRevision)
        assertNull(resumed.diff)
        assertTrue(resumed.motionPlan.intents.isEmpty())
    }

    @Test
    fun `streaming cadences coalesce to one latest no-motion presentation`() {
        listOf(20L, 64L, 200L).forEach { cadenceMillis ->
            var latest = transitionState(initialComposeState(), "A", revision = 1)
            val selectionState = MarkdownTextSelectionState()
            selectionState.synchronizeIncoming(latest)
            selectionState.onRegionSelectionChanged(
                regionKey = "cadence-$cadenceMillis",
                selectedText = "A",
            )

            repeat(12) { index ->
                latest = transitionState(
                    previous = latest,
                    text = latest.source + ('a'.code + index).toChar(),
                    revision = index + 2L,
                )
                selectionState.synchronizeIncoming(latest)
                assertEquals(1L, selectionState.stateForPresentation(latest).documentRevision)
            }
            latest = latest.copy(
                revision = 14,
                documentRevision = 14,
                phase = StreamingSessionPhase.Completed,
            )
            selectionState.synchronizeIncoming(latest)

            selectionState.clearSelection()
            val resumed = selectionState.stateForPresentation(latest)

            assertEquals(latest.source, resumed.source)
            assertEquals(StreamingSessionPhase.Completed, resumed.phase)
            assertEquals(14L, resumed.documentRevision)
            assertTrue(resumed.motionPlan.intents.isEmpty())
        }
    }
}
