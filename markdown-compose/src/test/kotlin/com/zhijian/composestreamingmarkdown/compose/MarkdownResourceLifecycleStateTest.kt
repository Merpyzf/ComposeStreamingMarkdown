package com.zhijian.composestreamingmarkdown.compose

import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MotionPlan
import com.zhijian.composestreamingmarkdown.core.SourceRange
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.UnsupportedBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownResourceLifecycleStateTest {
    @Test
    fun identicalBlockIdsInDifferentScopesDoNotCancelEachOther() {
        val blockId = BlockId("shared-block")
        val first = MarkdownResourceLifecycleState(MarkdownResourceScopeId("scope-a"))
        val second = MarkdownResourceLifecycleState(MarkdownResourceScopeId("scope-b"))
        first.synchronize(state("session-a", StreamingSessionPhase.Streaming, blockId))
        second.synchronize(state("session-b", StreamingSessionPhase.Streaming, blockId))
        val firstRequest = first.nextRequestId(first.owner("session-a", blockId, "math"))
        val secondRequest = second.nextRequestId(second.owner("session-b", blockId, "math"))
        val cancelled = mutableListOf<MarkdownResourceRequestId>()
        first.register(firstRequest, cancelled::add)
        second.register(secondRequest, cancelled::add)

        first.cancelScope()

        assertEquals(listOf(firstRequest), cancelled)
        assertTrue(second.isCurrent(secondRequest))
        assertEquals(1, second.diagnostics().activeRequests)
    }

    @Test
    fun newerGenerationCancelsOnlyTheSupersededAttempt() {
        val blockId = BlockId("image")
        val lifecycle = MarkdownResourceLifecycleState(MarkdownResourceScopeId("scope"))
        lifecycle.synchronize(state("session", StreamingSessionPhase.Streaming, blockId))
        val owner = lifecycle.owner("session", blockId, "block-image")
        val first = lifecycle.nextRequestId(owner)
        val second = lifecycle.nextRequestId(owner)
        val cancelled = mutableListOf<MarkdownResourceRequestId>()
        val firstLease = lifecycle.register(first, cancelled::add)

        val secondLease = lifecycle.register(second, cancelled::add)
        firstLease.dispose()

        assertEquals(listOf(first), cancelled)
        assertFalse(lifecycle.isCurrent(first))
        assertTrue(lifecycle.isCurrent(second))
        assertEquals(1, lifecycle.diagnostics().activeRequests)

        secondLease.dispose()
        assertEquals(listOf(first, second), cancelled)
    }

    @Test
    fun rendererReplacementCancelsOldBackendWithoutInvalidatingNewLease() {
        val blockId = BlockId("formula")
        val lifecycle = MarkdownResourceLifecycleState(MarkdownResourceScopeId("scope"))
        lifecycle.synchronize(state("session", StreamingSessionPhase.Streaming, blockId))
        val request = lifecycle.nextRequestId(lifecycle.owner("session", blockId, "math"))
        val firstBackend = mutableListOf<MarkdownResourceRequestId>()
        val secondBackend = mutableListOf<MarkdownResourceRequestId>()
        val firstLease = lifecycle.register(request, firstBackend::add)
        val secondLease = lifecycle.register(request, secondBackend::add)

        firstLease.dispose()

        assertEquals(listOf(request), firstBackend)
        assertTrue(secondBackend.isEmpty())
        assertTrue(lifecycle.isCurrent(request))

        secondLease.dispose()
        assertEquals(listOf(request), secondBackend)
    }

    @Test
    fun completeKeepsResourcesButCancelAndRemovalCancelThem() {
        val blockId = BlockId("resource")
        val lifecycle = MarkdownResourceLifecycleState(MarkdownResourceScopeId("scope"))
        lifecycle.synchronize(state("session", StreamingSessionPhase.Streaming, blockId))
        val completedRequest = lifecycle.nextRequestId(
            lifecycle.owner("session", blockId, "complete-resource"),
        )
        val cancelled = mutableListOf<MarkdownResourceRequestId>()
        lifecycle.register(completedRequest, cancelled::add)

        lifecycle.synchronize(state("session", StreamingSessionPhase.Completed, blockId))

        assertTrue(cancelled.isEmpty())
        assertTrue(lifecycle.isCurrent(completedRequest))

        lifecycle.synchronize(state("session", StreamingSessionPhase.Completed, blockId = null))
        assertEquals(listOf(completedRequest), cancelled)

        val cancelRequest = lifecycle.nextRequestId(
            lifecycle.owner("session-2", blockId, "cancel-resource"),
        )
        lifecycle.synchronize(state("session-2", StreamingSessionPhase.Streaming, blockId))
        lifecycle.register(cancelRequest, cancelled::add)
        lifecycle.synchronize(state("session-2", StreamingSessionPhase.Cancelled, blockId))

        assertEquals(listOf(completedRequest, cancelRequest), cancelled)
        assertEquals(0, lifecycle.diagnostics().activeRequests)
    }

    @Test
    fun changingSessionCancelsPreviousSessionOnly() {
        val blockId = BlockId("same-anchor")
        val lifecycle = MarkdownResourceLifecycleState(MarkdownResourceScopeId("scope"))
        lifecycle.synchronize(state("old", StreamingSessionPhase.Streaming, blockId))
        val oldRequest = lifecycle.nextRequestId(lifecycle.owner("old", blockId, "image"))
        val cancelled = mutableListOf<MarkdownResourceRequestId>()
        lifecycle.register(oldRequest, cancelled::add)
        // Compose installs the new request DisposableEffect before the parent SideEffect publishes
        // the new document session. Both registrations briefly coexist during applyChanges.
        val newRequest = lifecycle.nextRequestId(lifecycle.owner("new", blockId, "image"))
        lifecycle.register(newRequest, cancelled::add)
        assertTrue(lifecycle.isCurrent(newRequest))

        lifecycle.synchronize(state("new", StreamingSessionPhase.Streaming, blockId))

        assertEquals(listOf(oldRequest), cancelled)
        assertFalse(lifecycle.isCurrent(oldRequest))
        assertTrue(lifecycle.isCurrent(newRequest))
    }

    private fun state(
        sessionId: String,
        phase: StreamingSessionPhase,
        blockId: BlockId?,
    ): MarkdownDocumentState {
        val source = if (blockId == null) "" else "x"
        val blocks = listOfNotNull(blockId).map { id ->
            UnsupportedBlock(
                id = id,
                sourceRange = SourceRange(0, 1),
                fallbackText = "x",
                syntaxName = "test",
            )
        }
        return MarkdownDocumentState(
            sessionId = sessionId,
            revision = 1L,
            documentRevision = 1L,
            source = source,
            document = MarkdownDocument.of(blocks, source.length),
            diff = null,
            motionPlan = MotionPlan.empty(1L),
            phase = phase,
        )
    }
}
