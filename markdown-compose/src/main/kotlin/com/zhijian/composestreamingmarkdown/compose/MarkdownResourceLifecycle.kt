package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Snapshot of presentation-owned resource work. It deliberately excludes backend-global caches. */
@Immutable
data class MarkdownResourceLifecycleDiagnostics(
    val activeRequests: Int,
    val cancelledRequests: Long,
    val discardedResults: Long,
)

/**
 * Owns image and math request identities outside individual block/lazy-item lifetimes.
 *
 * The state never closes host-provided backends and never clears their shared caches. It only
 * cancels request attempts owned by this one Markdown presentation scope.
 */
@Stable
class MarkdownResourceLifecycleState(
    val scopeId: MarkdownResourceScopeId = MarkdownResourceScopeId(UUID.randomUUID().toString()),
) {
    private val lock = Any()
    private val generation = AtomicLong(0L)
    private val registrations = LinkedHashMap<MarkdownResourceRequestId, Registration>()
    private var sessionId: String? = null
    private var phase: StreamingSessionPhase = StreamingSessionPhase.Idle
    private val attachments = LinkedHashSet<Any>()
    private var cancelledRequests = 0L
    private var discardedResults = 0L

    internal fun owner(
        sessionId: String,
        blockId: BlockId,
        localId: String,
    ): MarkdownResourceOwner = MarkdownResourceOwner(
        scopeId = scopeId,
        sessionId = sessionId,
        blockId = blockId,
        localId = localId,
    )

    internal fun nextRequestId(owner: MarkdownResourceOwner): MarkdownResourceRequestId {
        require(owner.scopeId == scopeId) { "Resource owner belongs to another scope" }
        return MarkdownResourceRequestId(owner, generation.getAndIncrement())
    }

    internal fun synchronize(state: MarkdownDocumentState) {
        synchronize(state) { MarkdownPresentationIndex.create(state.document) }
    }

    internal fun synchronize(
        state: MarkdownDocumentState,
        presentationIndex: MarkdownPresentationIndex,
    ) {
        synchronize(state) { presentationIndex }
    }

    private inline fun synchronize(
        state: MarkdownDocumentState,
        presentationIndex: () -> MarkdownPresentationIndex,
    ) {
        val hasActiveResources = synchronized(lock) {
            sessionId = state.sessionId
            phase = state.phase
            registrations.isNotEmpty()
        }
        // The common streaming path contains only text. Avoid walking and allocating an ID set for
        // every presentation revision when there is no resource request to validate.
        if (!hasActiveResources) return
        val nextIndex = presentationIndex()
        val cancellations = mutableListOf<(MarkdownResourceRequestId) -> Unit>()
        val cancelledIds = mutableListOf<MarkdownResourceRequestId>()
        synchronized(lock) {
            sessionId = state.sessionId
            phase = state.phase
            registrations.entries.removeAll { (id, registration) ->
                val shouldCancel = id.owner.sessionId != state.sessionId ||
                    id.owner.blockId !in nextIndex ||
                    state.phase.stopsPendingResources()
                if (shouldCancel) {
                    cancelledIds += id
                    cancellations += registration.cancel
                }
                shouldCancel
            }
            cancelledRequests += cancelledIds.size
        }
        cancelledIds.indices.forEach { index -> cancellations[index](cancelledIds[index]) }
    }

    internal fun attach(): Any = Any().also { token ->
        synchronized(lock) { attachments += token }
    }

    internal fun detach(token: Any) {
        val shouldCancel = synchronized(lock) {
            attachments.remove(token)
            attachments.isEmpty()
        }
        if (shouldCancel) cancelScope()
    }

    internal fun register(
        requestId: MarkdownResourceRequestId,
        cancel: (MarkdownResourceRequestId) -> Unit,
    ): MarkdownResourceLease {
        val token = Any()
        val superseded = mutableListOf<Pair<MarkdownResourceRequestId, Registration>>()
        val accepted = synchronized(lock) {
            // DisposableEffect is installed before the parent's SideEffect publishes the newest
            // document snapshot. Accept the scope here, then let synchronize() atomically validate
            // session, block and terminal phase after composition commits.
            val canAccept = requestId.owner.scopeId == scopeId
            if (canAccept) {
                if (sessionId == null) sessionId = requestId.owner.sessionId
                registrations.entries.removeAll { (existingId, registration) ->
                    val shouldReplace = existingId.owner == requestId.owner &&
                        existingId != requestId
                    if (shouldReplace) superseded += existingId to registration
                    shouldReplace
                }
                registrations.put(requestId, Registration(token, cancel))?.let { existing ->
                    superseded += requestId to existing
                }
            }
            canAccept
        }
        superseded.forEach { (id, registration) -> registration.cancel(id) }
        if (superseded.isNotEmpty()) {
            synchronized(lock) { cancelledRequests += superseded.size }
        }
        if (!accepted) cancel(requestId)
        return MarkdownResourceLease(this, requestId, token, accepted)
    }

    internal fun isCurrent(requestId: MarkdownResourceRequestId): Boolean = synchronized(lock) {
        registrations.containsKey(requestId) &&
            requestId.owner.scopeId == scopeId
    }

    internal fun recordDiscardedResult(requestId: MarkdownResourceRequestId) {
        synchronized(lock) {
            if (!registrations.containsKey(requestId)) discardedResults++
        }
    }

    internal fun release(
        requestId: MarkdownResourceRequestId,
        token: Any,
        cancelRequest: Boolean,
    ) {
        val registration = synchronized(lock) {
            val current = registrations[requestId]
            if (current?.token !== token) return@synchronized null
            registrations.remove(requestId)
            if (cancelRequest) cancelledRequests++
            current
        }
        if (cancelRequest) registration?.cancel?.invoke(requestId)
    }

    /** Cancels all work for this presentation without closing or resetting shared backends. */
    fun cancelScope() {
        val current = synchronized(lock) {
            val values = registrations.toList()
            registrations.clear()
            cancelledRequests += values.size
            sessionId = null
            phase = StreamingSessionPhase.Idle
            values
        }
        current.forEach { (id, registration) -> registration.cancel(id) }
    }

    fun diagnostics(): MarkdownResourceLifecycleDiagnostics = synchronized(lock) {
        MarkdownResourceLifecycleDiagnostics(
            activeRequests = registrations.size,
            cancelledRequests = cancelledRequests,
            discardedResults = discardedResults,
        )
    }

    private data class Registration(
        val token: Any,
        val cancel: (MarkdownResourceRequestId) -> Unit,
    )
}

internal class MarkdownResourceLease(
    private val owner: MarkdownResourceLifecycleState,
    private val requestId: MarkdownResourceRequestId,
    private val token: Any,
    val isActive: Boolean,
) {
    fun dispose(cancelRequest: Boolean = true) {
        if (isActive) owner.release(requestId, token, cancelRequest)
    }
}

@Composable
fun rememberMarkdownResourceLifecycleState(): MarkdownResourceLifecycleState =
    remember { MarkdownResourceLifecycleState() }

@Composable
internal fun RegisterMarkdownResourceRequest(
    state: MarkdownResourceLifecycleState,
    requestId: MarkdownResourceRequestId,
    backend: Any,
    cancel: (MarkdownResourceRequestId) -> Unit,
) {
    DisposableEffect(state, requestId, backend) {
        val lease = state.register(requestId, cancel)
        onDispose { lease.dispose() }
    }
}

internal fun StreamingSessionPhase.stopsPendingResources(): Boolean =
    this == StreamingSessionPhase.Cancelled || this == StreamingSessionPhase.Failed
