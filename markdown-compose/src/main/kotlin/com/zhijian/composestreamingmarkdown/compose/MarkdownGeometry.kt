package com.zhijian.composestreamingmarkdown.compose

import android.os.Trace
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.spatial.RelativeLayoutBounds
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownBlock
import com.zhijian.composestreamingmarkdown.core.MarkdownDocument
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import com.zhijian.composestreamingmarkdown.core.TableCellBlock
import kotlin.math.abs
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect

/** Describes why a rendered block changed its measured geometry. */
enum class GeometryMutationCause {
    TextGrowth,
    StructureRewrite,
    TableMetrics,
    MathArtifact,
    ImageIntrinsicSize,
    EnvironmentChange,
}

/** Stable reading position captured before a geometry-affecting presentation update. */
@Immutable
data class MarkdownReadingAnchor(
    val blockId: BlockId,
    val renderedOffset: Int?,
    val localY: Float,
) {
    init {
        require(localY.isFinite()) { "Reading-anchor Y must be finite" }
        require(renderedOffset == null || renderedOffset >= 0) {
            "Reading-anchor rendered offset must be non-negative"
        }
    }
}

/** Last measured geometry for one stable Markdown block or nested reading-anchor leaf. */
@Immutable
data class BlockGeometrySnapshot(
    val blockId: BlockId,
    val topLevelBlockId: BlockId,
    val contentVersion: Long,
    val documentRevision: Long,
    /** Depth-first order across the immutable document. */
    val orderIndex: Int,
    val topLevelOrder: Int,
    val depth: Int,
    val boundsInRoot: Rect,
    val size: IntSize,
)

/** Diagnostic evidence emitted only when layout geometry, rather than alpha, changes. */
@Immutable
data class MarkdownGeometryEvent(
    val sequence: Long,
    val sessionId: String,
    val documentRevision: Long,
    val blockId: BlockId,
    val cause: GeometryMutationCause,
    val oldSize: IntSize,
    val newSize: IntSize,
    val anchor: MarkdownReadingAnchor?,
    val anchorDisplacementPx: Float,
    val requestedCompensationPx: Float,
    val isExact: Boolean,
)

private data class TextAnchorSnapshot(
    val renderedOffset: Int,
    val lineInsetPx: Float,
)

private data class ActiveReadingAnchor(
    val publicValue: MarkdownReadingAnchor,
    val orderIndex: Int,
    val topLevelBlockId: BlockId,
    val topLevelOrder: Int,
    val depth: Int,
    val textAnchor: TextAnchorSnapshot?,
)

internal data class StoredLazyScrollPosition(
    val index: Int,
    val offset: Int,
)

internal fun interface MarkdownGeometryTraceMarker {
    fun mark(sectionName: String)
}

private val AndroidMarkdownGeometryTraceMarker = MarkdownGeometryTraceMarker { sectionName ->
    Trace.beginSection(sectionName)
    Trace.endSection()
}

internal val NoOpMarkdownGeometryTraceMarker = MarkdownGeometryTraceMarker { }

/**
 * Presentation-only geometry ledger. It deliberately owns neither a parser nor a scroll state.
 * Hosts connect it to a viewport through [StreamingGeometryEffect].
 */
@Stable
class MarkdownGeometryState internal constructor(
    private val traceMarker: MarkdownGeometryTraceMarker = AndroidMarkdownGeometryTraceMarker,
) {
    private val snapshots = LinkedHashMap<BlockId, BlockGeometrySnapshot>()
    private val textLayouts = HashMap<BlockId, TextLayoutResult>()
    private val pendingCauses = HashMap<BlockId, GeometryMutationCause>()
    private val knownContentVersions = HashMap<BlockId, Long>()
    private val translationSuppressed = HashSet<BlockId>()
    private val horizontalScrollPositions = HashMap<BlockId, Int>()
    private val lazyScrollPositions = HashMap<BlockId, StoredLazyScrollPosition>()
    private val _events = MutableSharedFlow<MarkdownGeometryEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val _isUserInteracting = MutableStateFlow(false)
    private val _viewportBoundsInRoot = MutableStateFlow<Rect?>(null)

    private var currentSessionId: String = ""
    private var currentDocumentRevision: Long = 0L
    private var currentPhase: StreamingSessionPhase = StreamingSessionPhase.Idle
    private var currentIndex: MarkdownPresentationIndex = MarkdownPresentationIndex.Empty
    private var followState: StreamingFollowState? = null
    private var viewportInteracting = false
    private var activeAnchor: ActiveReadingAnchor? = null
    private var nextEventSequence = 0L
    private var pendingCompensationPx = 0f
    private var pendingAnchorPositionCause: GeometryMutationCause? = null

    internal var visualCompensationPx by mutableFloatStateOf(0f)
        private set

    val events: SharedFlow<MarkdownGeometryEvent> = _events.asSharedFlow()
    val isUserInteracting: StateFlow<Boolean> = _isUserInteracting.asStateFlow()
    internal val viewportBoundsInRoot: StateFlow<Rect?> = _viewportBoundsInRoot.asStateFlow()

    internal fun synchronizeDocument(
        sessionId: String,
        documentRevision: Long,
        phase: StreamingSessionPhase,
        presentationIndex: MarkdownPresentationIndex,
        causes: Map<BlockId, GeometryMutationCause>,
    ) {
        if (currentSessionId.isNotEmpty() && currentSessionId != sessionId) {
            // The viewport belongs to the host container, not to one Markdown session. Preserve
            // its latest bounds while clearing document-owned placement and scroll state; an
            // unchanged viewport is not guaranteed to emit another layout callback immediately.
            val viewportBounds = _viewportBoundsInRoot.value
            clear()
            _viewportBoundsInRoot.value = viewportBounds
        }
        currentSessionId = sessionId
        currentDocumentRevision = documentRevision
        currentPhase = phase
        pendingCauses.putAll(causes.filterValues { it != GeometryMutationCause.EnvironmentChange })

        val previousAnchor = activeAnchor
        val nextIndex = presentationIndex

        val removedSnapshots = snapshots.values.filter { it.blockId !in nextIndex }
        val anchorWasRemoved = previousAnchor != null &&
            previousAnchor.publicValue.blockId !in nextIndex
        val removedBeforeAnchor = previousAnchor != null && removedSnapshots.any { removed ->
            removed.orderIndex <= previousAnchor.orderIndex
        }
        val nestedMutationCause = previousAnchor?.let { anchor ->
            causes.entries.firstOrNull { (blockId, cause) ->
                cause != GeometryMutationCause.EnvironmentChange &&
                    nextIndex.topLevelBlockIdOf(blockId) == anchor.topLevelBlockId &&
                    (nextIndex.orderOf(blockId) ?: Int.MAX_VALUE) <= anchor.orderIndex
            }?.value
        }
        pendingAnchorPositionCause = if (anchorWasRemoved || removedBeforeAnchor) {
            GeometryMutationCause.StructureRewrite
        } else {
            nestedMutationCause
        }

        currentIndex = nextIndex

        if (anchorWasRemoved) {
            activeAnchor = fallbackAnchorAfterRemoval(requireNotNull(previousAnchor), nextIndex)
        }
        snapshots.keys.retainAll(nextIndex.blockIds)
        textLayouts.keys.retainAll(nextIndex.blockIds)
        pendingCauses.keys.retainAll(nextIndex.blockIds)
        knownContentVersions.keys.retainAll(nextIndex.blockIds)
        translationSuppressed.retainAll(nextIndex.blockIds)
        horizontalScrollPositions.keys.retainAll(nextIndex.blockIds)
        lazyScrollPositions.keys.retainAll(nextIndex.blockIds)

        causes.keys.forEach { blockId ->
            val block = nextIndex.block(blockId) ?: return@forEach
            val previousVersion = knownContentVersions.put(block.id, block.contentVersion)
            if (previousVersion != null && previousVersion != block.contentVersion) {
                translationSuppressed.remove(block.id)
            }
        }
        ensureReadingAnchor()
    }

    /** Compatibility bridge for tests and callers that have not built a presentation index. */
    internal fun synchronizeDocument(
        sessionId: String,
        documentRevision: Long,
        phase: StreamingSessionPhase,
        document: MarkdownDocument,
        causes: Map<BlockId, GeometryMutationCause>,
    ) {
        synchronizeDocument(
            sessionId = sessionId,
            documentRevision = documentRevision,
            phase = phase,
            presentationIndex = MarkdownPresentationIndex.create(document),
            causes = causes,
        )
    }

    /** Compatibility bridge for tests and hosts that only have top-level blocks. */
    internal fun synchronizeDocument(
        sessionId: String,
        documentRevision: Long,
        phase: StreamingSessionPhase,
        blocks: List<MarkdownBlock>,
        causes: Map<BlockId, GeometryMutationCause>,
    ) {
        val sourceLength = blocks.maxOfOrNull { block -> block.sourceRange.endExclusive } ?: 0
        synchronizeDocument(
            sessionId = sessionId,
            documentRevision = documentRevision,
            phase = phase,
            document = MarkdownDocument.of(blocks, sourceLength),
            causes = causes,
        )
    }

    internal fun expectMutation(blockId: BlockId, cause: GeometryMutationCause) {
        pendingCauses[blockId] = cause
        val anchor = activeAnchor
        if (anchor != null && currentIndex.topLevelBlockIdOf(blockId) == anchor.topLevelBlockId) {
            pendingAnchorPositionCause = cause
        }
    }

    internal fun reportTextLayout(blockId: BlockId, result: TextLayoutResult) {
        textLayouts[blockId] = result
    }

    internal fun reportViewport(boundsInRoot: Rect) {
        _viewportBoundsInRoot.value = boundsInRoot
        if (shouldRefreshReadingAnchorFromPlacement()) {
            activeAnchor = selectReadingAnchor()
        } else {
            ensureReadingAnchor()
        }
    }

    internal fun reportBlock(
        block: MarkdownBlock,
        orderIndex: Int,
        topLevelBlockId: BlockId,
        depth: Int,
        boundsInRoot: Rect,
        size: IntSize,
        defaultCause: GeometryMutationCause,
        structureTranslationThresholdPx: Float,
        suppressHorizontalOnlyTableCellMovement: Boolean = false,
    ) {
        val visualOffset = visualCompensationPx
        val normalizedBounds = boundsInRoot.translate(Offset(0f, -visualOffset))
        val oldSnapshot = snapshots[block.id]
        if (
            suppressHorizontalOnlyTableCellMovement &&
            block is TableCellBlock &&
            oldSnapshot != null &&
            oldSnapshot.contentVersion == block.contentVersion &&
            oldSnapshot.documentRevision == currentDocumentRevision &&
            oldSnapshot.orderIndex == (currentIndex.orderOf(block.id) ?: orderIndex) &&
            oldSnapshot.topLevelBlockId == topLevelBlockId &&
            oldSnapshot.depth == depth &&
            block.id !in pendingCauses &&
            oldSnapshot.size == size &&
            oldSnapshot.boundsInRoot.top == normalizedBounds.top &&
            oldSnapshot.boundsInRoot.bottom == normalizedBounds.bottom &&
            oldSnapshot.boundsInRoot != normalizedBounds
        ) {
            // LazyRow moves every retained cell in X while horizontally scrolling. Its reading
            // position and table-local vertical geometry did not change, so keep both the anchor
            // and the last meaningful snapshot stable instead of turning scroll into geometry work.
            traceMarker.mark(TableHorizontalGeometrySuppressedTrace)
            return
        }
        ensureReadingAnchor()
        if (
            oldSnapshot != null &&
            oldSnapshot.size == size &&
            oldSnapshot.boundsInRoot == normalizedBounds
        ) {
            pendingCauses.remove(block.id)
            if (shouldRefreshReadingAnchorFromPlacement()) {
                activeAnchor = selectReadingAnchor()
            }
            return
        }
        val newSnapshot = BlockGeometrySnapshot(
            blockId = block.id,
            topLevelBlockId = topLevelBlockId,
            contentVersion = block.contentVersion,
            documentRevision = currentDocumentRevision,
            orderIndex = currentIndex.orderOf(block.id) ?: orderIndex,
            topLevelOrder = currentIndex.topLevelOrderOf(block.id) ?: orderIndex,
            depth = depth,
            boundsInRoot = normalizedBounds,
            size = size,
        )
        snapshots[block.id] = newSnapshot
        val cause = pendingCauses.remove(block.id) ?: defaultCause
        if (oldSnapshot == null) {
            ensureReadingAnchor()
            return
        }

        val sizeChanged = oldSnapshot.size != newSnapshot.size
        val activeBlockMoved = activeAnchor?.publicValue?.blockId == block.id &&
            abs(newSnapshot.boundsInRoot.top - oldSnapshot.boundsInRoot.top) >
            MinimumGeometryDeltaPx
        val shouldHandlePositionMutation = !sizeChanged && activeBlockMoved &&
            pendingAnchorPositionCause != null
        if (!sizeChanged && !shouldHandlePositionMutation) {
            // Global positions also change while the user scrolls. Refresh the reading anchor only
            // while there is no geometry compensation in flight; otherwise a layout shift would
            // accidentally redefine the very anchor we are preserving.
            if (shouldRefreshReadingAnchorFromPlacement()) {
                activeAnchor = selectReadingAnchor()
            }
            return
        }

        if (depth > 0 && activeAnchor?.publicValue?.blockId != block.id) {
            return
        }

        val anchorBefore = activeAnchor
        val displacementPx = calculateAnchorDisplacement(
            changedBlockId = block.id,
            oldSnapshot = oldSnapshot,
            newSnapshot = newSnapshot,
            anchor = anchorBefore,
        )
        if (sizeChanged &&
            abs(newSnapshot.size.height - oldSnapshot.size.height) > structureTranslationThresholdPx
        ) {
            translationSuppressed += block.id
        }

        val shouldHoldReadingAnchor = when (followState) {
            is StreamingFollowState.PausedByUser,
            is StreamingFollowState.UserInteracting,
            StreamingFollowState.Disabled,
            -> true

            StreamingFollowState.Following,
            StreamingFollowState.ReturningToLatest,
            null,
            -> false
        }
        val requestedCompensation = if (
            shouldHoldReadingAnchor && abs(displacementPx) > MinimumGeometryDeltaPx
        ) {
            pendingCompensationPx += displacementPx
            visualCompensationPx -= displacementPx
            displacementPx
        } else {
            0f
        }

        val positionMutationCause = pendingAnchorPositionCause
        updateAnchorAfterMutation(block.id, newSnapshot, anchorBefore)
        if (shouldHandlePositionMutation) pendingAnchorPositionCause = null
        nextEventSequence += 1
        _events.tryEmit(
            MarkdownGeometryEvent(
                sequence = nextEventSequence,
                sessionId = currentSessionId,
                documentRevision = currentDocumentRevision,
                blockId = block.id,
                cause = if (shouldHandlePositionMutation) {
                    positionMutationCause ?: GeometryMutationCause.StructureRewrite
                } else {
                    cause
                },
                oldSize = oldSnapshot.size,
                newSize = newSnapshot.size,
                anchor = anchorBefore?.publicValue,
                anchorDisplacementPx = displacementPx,
                requestedCompensationPx = requestedCompensation,
                isExact = anchorBefore != null,
            ),
        )
    }

    internal fun updateFollowState(state: StreamingFollowState) {
        val wasInteracting = followState is StreamingFollowState.UserInteracting
        followState = state
        updateInteractionState()
        if (state is StreamingFollowState.UserInteracting || wasInteracting) {
            activeAnchor = selectReadingAnchor()
        } else {
            ensureReadingAnchor()
        }
    }

    internal fun updateViewportInteraction(interacting: Boolean) {
        if (viewportInteracting == interacting) return
        viewportInteracting = interacting
        updateInteractionState()
        if (pendingCompensationPx == 0f) activeAnchor = selectReadingAnchor()
    }

    internal fun pendingCompensation(): Float = pendingCompensationPx

    internal fun readingAnchor(): MarkdownReadingAnchor? = activeAnchor?.publicValue

    internal fun blockGeometrySnapshot(blockId: BlockId): BlockGeometrySnapshot? =
        snapshots[blockId]

    internal fun consumeCompensation(consumedPx: Float) {
        if (!consumedPx.isFinite() || consumedPx == 0f) return
        val previous = pendingCompensationPx
        pendingCompensationPx -= consumedPx
        visualCompensationPx += consumedPx
        if (previous.signDiffersFrom(pendingCompensationPx) ||
            abs(pendingCompensationPx) <= MinimumGeometryDeltaPx
        ) {
            pendingCompensationPx = 0f
            visualCompensationPx = 0f
        }
    }

    internal fun releaseUnconsumedCompensation() {
        pendingCompensationPx = 0f
        visualCompensationPx = 0f
        activeAnchor = selectReadingAnchor()
    }

    internal fun shouldSuppressStructureTranslation(blockId: BlockId): Boolean =
        blockId in translationSuppressed

    internal fun horizontalScrollPosition(blockId: BlockId): Int =
        horizontalScrollPositions[blockId] ?: 0

    internal fun horizontalScrollPosition(sessionId: String, blockId: BlockId): Int =
        if (currentSessionId == sessionId) horizontalScrollPosition(blockId) else 0

    internal fun updateHorizontalScrollPosition(blockId: BlockId, value: Int) {
        horizontalScrollPositions[blockId] = value.coerceAtLeast(0)
    }

    internal fun updateHorizontalScrollPosition(sessionId: String, blockId: BlockId, value: Int) {
        if (currentSessionId == sessionId) updateHorizontalScrollPosition(blockId, value)
    }

    internal fun lazyScrollPosition(blockId: BlockId): StoredLazyScrollPosition =
        lazyScrollPositions[blockId] ?: StoredLazyScrollPosition(index = 0, offset = 0)

    internal fun lazyScrollPosition(sessionId: String, blockId: BlockId): StoredLazyScrollPosition =
        if (currentSessionId == sessionId) {
            lazyScrollPosition(blockId)
        } else {
            StoredLazyScrollPosition(index = 0, offset = 0)
        }

    internal fun updateLazyScrollPosition(blockId: BlockId, index: Int, offset: Int) {
        lazyScrollPositions[blockId] = StoredLazyScrollPosition(
            index = index.coerceAtLeast(0),
            offset = offset.coerceAtLeast(0),
        )
    }

    internal fun updateLazyScrollPosition(
        sessionId: String,
        blockId: BlockId,
        index: Int,
        offset: Int,
    ) {
        if (currentSessionId == sessionId) {
            updateLazyScrollPosition(blockId, index, offset)
        }
    }

    /** Removes placement-only state when a virtualized cell leaves the row window. */
    internal fun detachTableCell(tableId: BlockId, cellId: BlockId) {
        val anchor = activeAnchor
        if (anchor?.publicValue?.blockId == cellId) {
            val cellSnapshot = snapshots[cellId]
            val tableSnapshot = snapshots[tableId]
            if (cellSnapshot != null && tableSnapshot != null && tableId in currentIndex) {
                val rootAnchorY = cellSnapshot.boundsInRoot.top + anchor.publicValue.localY
                val tableLocalY = (rootAnchorY - tableSnapshot.boundsInRoot.top)
                    .coerceIn(0f, tableSnapshot.size.height.toFloat())
                activeAnchor = ActiveReadingAnchor(
                    publicValue = MarkdownReadingAnchor(
                        blockId = tableId,
                        renderedOffset = null,
                        localY = tableLocalY,
                    ),
                    orderIndex = tableSnapshot.orderIndex,
                    topLevelBlockId = tableSnapshot.topLevelBlockId,
                    topLevelOrder = tableSnapshot.topLevelOrder,
                    depth = tableSnapshot.depth,
                    textAnchor = null,
                )
            }
        }
        snapshots.remove(cellId)
        textLayouts.remove(cellId)
    }

    fun clear() {
        snapshots.clear()
        textLayouts.clear()
        pendingCauses.clear()
        knownContentVersions.clear()
        translationSuppressed.clear()
        horizontalScrollPositions.clear()
        lazyScrollPositions.clear()
        _viewportBoundsInRoot.value = null
        activeAnchor = null
        pendingCompensationPx = 0f
        pendingAnchorPositionCause = null
        visualCompensationPx = 0f
        nextEventSequence = 0L
        currentSessionId = ""
        currentDocumentRevision = 0L
        currentPhase = StreamingSessionPhase.Idle
        currentIndex = MarkdownPresentationIndex.Empty
        followState = null
        viewportInteracting = false
        updateInteractionState()
    }

    private fun ensureReadingAnchor() {
        if (activeAnchor == null) activeAnchor = selectReadingAnchor()
    }

    private fun shouldRefreshReadingAnchorFromPlacement(): Boolean =
        pendingCompensationPx == 0f &&
            pendingAnchorPositionCause == null && when (followState) {
            is StreamingFollowState.PausedByUser,
            is StreamingFollowState.UserInteracting,
            StreamingFollowState.Disabled,
            -> true

            StreamingFollowState.Following,
            StreamingFollowState.ReturningToLatest,
            null,
            -> false
        }

    private fun updateInteractionState() {
        _isUserInteracting.value = viewportInteracting ||
            followState is StreamingFollowState.UserInteracting
    }

    private fun selectReadingAnchor(): ActiveReadingAnchor? {
        val viewport = _viewportBoundsInRoot.value ?: return null
        val candidate = snapshots.values
            .asSequence()
            .filter { snapshot ->
                snapshot.boundsInRoot.bottom > viewport.top &&
                    snapshot.boundsInRoot.top < viewport.bottom
            }
            .sortedWith(
                compareBy<BlockGeometrySnapshot> {
                    maxOf(it.boundsInRoot.top, viewport.top)
                }.thenByDescending(BlockGeometrySnapshot::depth)
                    .thenBy(BlockGeometrySnapshot::orderIndex),
            )
            .firstOrNull()
            ?: return null
        val localY = (viewport.top - candidate.boundsInRoot.top)
            .coerceIn(0f, candidate.size.height.toFloat())
        val layout = textLayouts[candidate.blockId]
        val textAnchor = layout?.takeIf { it.lineCount > 0 }?.let { textLayout ->
            val line = textLayout.getLineForVerticalPosition(
                localY.coerceIn(0f, textLayout.size.height.toFloat()),
            )
            TextAnchorSnapshot(
                renderedOffset = textLayout.getLineStart(line),
                lineInsetPx = localY - textLayout.getLineTop(line),
            )
        }
        return ActiveReadingAnchor(
            publicValue = MarkdownReadingAnchor(
                blockId = candidate.blockId,
                renderedOffset = textAnchor?.renderedOffset,
                localY = localY,
            ),
            orderIndex = candidate.orderIndex,
            topLevelBlockId = candidate.topLevelBlockId,
            topLevelOrder = candidate.topLevelOrder,
            depth = candidate.depth,
            textAnchor = textAnchor,
        )
    }

    private fun calculateAnchorDisplacement(
        changedBlockId: BlockId,
        oldSnapshot: BlockGeometrySnapshot,
        newSnapshot: BlockGeometrySnapshot,
        anchor: ActiveReadingAnchor?,
    ): Float {
        anchor ?: return 0f
        if (
            newSnapshot.depth == 0 &&
            newSnapshot.topLevelBlockId != anchor.topLevelBlockId &&
            newSnapshot.topLevelOrder < anchor.topLevelOrder
        ) {
            return (newSnapshot.size.height - oldSnapshot.size.height).toFloat()
        }
        if (changedBlockId != anchor.publicValue.blockId) return 0f
        val localDisplacement = anchor.textAnchor?.let { textAnchor ->
            val layout = textLayouts[changedBlockId] ?: return@let 0f
            if (layout.lineCount == 0) return@let 0f
            val safeOffset = textAnchor.renderedOffset.coerceIn(
                0,
                (layout.layoutInput.text.length - 1).coerceAtLeast(0),
            )
            val line = layout.getLineForOffset(safeOffset)
            val newLocalY = layout.getLineTop(line) + textAnchor.lineInsetPx
            newLocalY - anchor.publicValue.localY
        } ?: 0f
        return (newSnapshot.boundsInRoot.top - oldSnapshot.boundsInRoot.top) +
            localDisplacement
    }

    private fun updateAnchorAfterMutation(
        changedBlockId: BlockId,
        snapshot: BlockGeometrySnapshot,
        previous: ActiveReadingAnchor?,
    ) {
        previous ?: return
        if (changedBlockId != previous.publicValue.blockId) return
        val textAnchor = previous.textAnchor
        val currentLayout = textLayouts[changedBlockId]
        if (
            textAnchor != null &&
            (currentLayout == null ||
                currentLayout.layoutInput.text.isEmpty() ||
                textAnchor.renderedOffset >= currentLayout.layoutInput.text.length)
        ) {
            activeAnchor = anchorAtBlockTop(snapshot)
            return
        }
        val newLocalY = if (textAnchor == null) {
            previous.publicValue.localY.coerceAtMost(snapshot.size.height.toFloat())
        } else {
            val layout = currentLayout
            if (layout == null || layout.lineCount == 0) {
                previous.publicValue.localY
            } else {
                val safeOffset = textAnchor.renderedOffset.coerceIn(
                    0,
                    (layout.layoutInput.text.length - 1).coerceAtLeast(0),
                )
                layout.getLineTop(layout.getLineForOffset(safeOffset)) + textAnchor.lineInsetPx
            }
        }
        activeAnchor = previous.copy(
            publicValue = previous.publicValue.copy(localY = newLocalY),
            orderIndex = snapshot.orderIndex,
            topLevelBlockId = snapshot.topLevelBlockId,
            topLevelOrder = snapshot.topLevelOrder,
            depth = snapshot.depth,
        )
    }

    private fun fallbackAnchorAfterRemoval(
        previous: ActiveReadingAnchor,
        activeIndex: MarkdownPresentationIndex,
    ): ActiveReadingAnchor? {
        val sameTopLevel = snapshots[previous.topLevelBlockId]
            ?.takeIf { it.blockId in activeIndex }
        if (sameTopLevel != null) return anchorAtBlockTop(sameTopLevel)

        val preceding = snapshots.values
            .asSequence()
            .filter { it.blockId in activeIndex && it.orderIndex < previous.orderIndex }
            .maxByOrNull(BlockGeometrySnapshot::orderIndex)
        if (preceding != null) return anchorAtBlockTop(preceding)

        return snapshots.values
            .asSequence()
            .filter { it.blockId in activeIndex }
            .minByOrNull(BlockGeometrySnapshot::orderIndex)
            ?.let(::anchorAtBlockTop)
    }

    private fun anchorAtBlockTop(snapshot: BlockGeometrySnapshot): ActiveReadingAnchor =
        ActiveReadingAnchor(
            publicValue = MarkdownReadingAnchor(
                blockId = snapshot.blockId,
                renderedOffset = null,
                localY = 0f,
            ),
            orderIndex = snapshot.orderIndex,
            topLevelBlockId = snapshot.topLevelBlockId,
            topLevelOrder = snapshot.topLevelOrder,
            depth = snapshot.depth,
            textAnchor = null,
        )

    private fun Float.signDiffersFrom(other: Float): Boolean =
        (this > 0f && other < 0f) || (this < 0f && other > 0f)

    private companion object {
        const val MinimumGeometryDeltaPx = 0.5f
    }
}

internal const val TableHorizontalGeometrySuppressedTrace =
    "CSM/TableHorizontalGeometrySuppressed"

@Composable
fun rememberMarkdownGeometryState(): MarkdownGeometryState = remember { MarkdownGeometryState() }

/** Installs the host viewport bounds used to choose a stable reading anchor. */
fun Modifier.markdownGeometryViewport(state: MarkdownGeometryState): Modifier =
    onLayoutRectChanged(0L, 0L) { bounds ->
        state.reportViewport(bounds.rootRect())
    }

internal fun Modifier.markdownBlockGeometry(
    state: MarkdownGeometryState,
    block: MarkdownBlock,
    orderIndex: Int,
    topLevelBlockId: BlockId = block.id,
    depth: Int = 0,
    defaultCause: GeometryMutationCause,
    structureTranslationThresholdPx: Float,
): Modifier {
    val suppressHorizontalOnlyTableCellMovement = any { element ->
        element === SuppressHorizontalOnlyTableCellMovementElement
    }
    return onLayoutRectChanged(0L, 0L) { bounds ->
        state.reportBlock(
            block = block,
            orderIndex = orderIndex,
            topLevelBlockId = topLevelBlockId,
            depth = depth,
            boundsInRoot = bounds.rootRect(),
            size = IntSize(bounds.width, bounds.height),
            defaultCause = defaultCause,
            structureTranslationThresholdPx = structureTranslationThresholdPx,
            suppressHorizontalOnlyTableCellMovement = suppressHorizontalOnlyTableCellMovement,
        )
    }
}

private data object SuppressHorizontalOnlyTableCellMovementElement : Modifier.Element

internal fun Modifier.suppressHorizontalOnlyTableCellMovement(isEnabled: Boolean): Modifier =
    if (isEnabled) then(SuppressHorizontalOnlyTableCellMovementElement) else this

private fun RelativeLayoutBounds.rootRect(): Rect = boundsInRoot.let { bounds ->
    Rect(
        left = bounds.left.toFloat(),
        top = bounds.top.toFloat(),
        right = bounds.right.toFloat(),
        bottom = bounds.bottom.toFloat(),
    )
}

/**
 * One-child layout that applies temporary inverse geometry in placement only. The measured size
 * stays canonical while the viewport consumes the matching scroll compensation on the next frame.
 */
@Composable
internal fun AnchorPreservingLayout(
    state: MarkdownGeometryState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        require(measurables.size == 1) { "AnchorPreservingLayout requires exactly one child" }
        val placeable = measurables.single().measure(constraints)
        layout(placeable.width, placeable.height) {
            placeable.placeRelativeWithLayer(0, 0) {
                translationY = state.visualCompensationPx
            }
        }
    }
}

/**
 * Applies signed reading-anchor compensation without changing FollowController ownership rules.
 * Following still uses the existing passive motion timeline; paused readers are kept stationary.
 */
@Composable
fun StreamingGeometryEffect(
    geometryState: MarkdownGeometryState,
    controller: StreamingFollowController,
    viewport: ScrollViewportAdapter,
) {
    suspend fun flushReadingCompensation() {
        val requested = geometryState.pendingCompensation()
        if (abs(requested) <= 0.5f) return
        var consumed = 0f
        viewport.mutateScroll(MutatePriority.Default) {
            consumed = scrollBy(requested)
        }
        geometryState.consumeCompensation(consumed)
        if (abs(consumed) <= 0.01f) geometryState.releaseUnconsumedCompensation()
    }

    LaunchedEffect(geometryState, controller, viewport) {
        controller.state.collect { state ->
            geometryState.updateFollowState(state)
            if (state !is StreamingFollowState.UserInteracting) {
                flushReadingCompensation()
            }
        }
    }
    LaunchedEffect(geometryState, controller, viewport) {
        geometryState.events.collect { event ->
            if (geometryState.isUserInteracting.value) return@collect
            when (controller.state.value) {
                StreamingFollowState.Following ->
                    controller.onContentGeometryChanged(event.sequence)

                is StreamingFollowState.PausedByUser,
                StreamingFollowState.Disabled,
                -> flushReadingCompensation()

                is StreamingFollowState.UserInteracting,
                StreamingFollowState.ReturningToLatest,
                -> Unit
            }
        }
    }
    LaunchedEffect(geometryState, controller, viewport) {
        viewport.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> geometryState.updateViewportInteraction(true)
                is DragInteraction.Stop,
                is DragInteraction.Cancel,
                -> {
                    geometryState.updateViewportInteraction(false)
                    if (controller.state.value !is StreamingFollowState.UserInteracting) {
                        flushReadingCompensation()
                    }
                }
            }
        }
    }
}
