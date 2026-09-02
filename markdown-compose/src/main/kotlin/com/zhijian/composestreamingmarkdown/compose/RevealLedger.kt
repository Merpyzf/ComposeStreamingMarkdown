package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.zhijian.composestreamingmarkdown.core.BlockChange
import com.zhijian.composestreamingmarkdown.core.BlockId
import com.zhijian.composestreamingmarkdown.core.MarkdownDocumentState
import com.zhijian.composestreamingmarkdown.core.MotionIntent
import com.zhijian.composestreamingmarkdown.core.RenderedRange
import com.zhijian.composestreamingmarkdown.core.RevealSegment
import com.zhijian.composestreamingmarkdown.core.StreamingSessionPhase
import kotlin.math.max

@Stable
class RevealLedger {
    private val entries = LinkedHashMap<BlockId, BlockEntry>()
    private var sessionId: String? = null
    private var backendSessionId: String? = null
    private var sessionBackend: TextRevealBackend? = null
    private var lastAppliedDocumentRevision: Long = -1
    private var lastTerminalPhase: StreamingSessionPhase? = null
    private var durationScale: Float = 1f

    internal var activityVersion by mutableLongStateOf(0)
        private set

    /**
     * Captures the reveal backend for the full ledger/session lifetime.
     *
     * The ledger deliberately outlives lazy item composition, so detaching and reattaching the
     * same session cannot migrate an in-flight reveal when an experimental default changes.
     */
    internal fun resolveBackend(
        sessionId: String,
        candidate: TextRevealBackend,
    ): TextRevealBackend {
        if (backendSessionId != sessionId || sessionBackend == null) {
            backendSessionId = sessionId
            sessionBackend = candidate
        }
        return checkNotNull(sessionBackend)
    }

    /** Applies each published document revision at most once. */
    fun apply(
        state: MarkdownDocumentState,
        nowMillis: Long,
        motionSpec: MarkdownMotionSpec,
        motionDurationScale: Float = 1f,
    ) {
        require(motionDurationScale >= 0f) { "motionDurationScale must be non-negative" }

        if (sessionId != state.sessionId) {
            entries.clear()
            sessionId = state.sessionId
            lastAppliedDocumentRevision = -1
            lastTerminalPhase = null
            durationScale = motionDurationScale
            markChanged()
        }

        updateDurationScale(motionDurationScale, nowMillis)

        if (!motionSpec.enabled || state.phase == StreamingSessionPhase.Cancelled ||
            state.phase == StreamingSessionPhase.Failed || motionDurationScale == 0f
        ) {
            settleAll()
        }

        if (state.documentRevision > lastAppliedDocumentRevision) {
            applyDocumentChangeCleanup(state)
            if (
                motionSpec.enabled &&
                motionDurationScale > 0f &&
                state.phase != StreamingSessionPhase.Cancelled &&
                state.phase != StreamingSessionPhase.Failed &&
                state.motionPlan.revision == state.documentRevision
            ) {
                state.motionPlan.intents.forEach { intent ->
                    applyIntent(intent, nowMillis, motionSpec, motionDurationScale)
                }
            }
            lastAppliedDocumentRevision = state.documentRevision
        }

        if (lastTerminalPhase != state.phase) {
            lastTerminalPhase = state.phase
            if (state.phase == StreamingSessionPhase.Cancelled || state.phase == StreamingSessionPhase.Failed) {
                settleAll()
            }
        }

        pruneCompleted(nowMillis)
    }

    fun frame(blockId: BlockId, textLength: Int, nowMillis: Long): BlockRevealFrame {
        val entry = entries[blockId] ?: return BlockRevealFrame.FullyVisible
        val blockAlpha = entry.blockEnter?.alphaAt(nowMillis) ?: 1f
        val structureProgress = entry.structureSettle?.progressAt(nowMillis) ?: 1f
        val ranges = entry.ranges.mapNotNull { reveal ->
            if (reveal.range.start >= textLength) return@mapNotNull null
            val clippedEnd = reveal.range.endExclusive.coerceAtMost(textLength)
            if (clippedEnd <= reveal.range.start) return@mapNotNull null
            val alpha = reveal.alphaAt(nowMillis)
            if (alpha >= 1f) null else RevealRangeAlpha(
                range = RenderedRange(reveal.range.start, clippedEnd),
                alpha = alpha,
            )
        }
        return BlockRevealFrame(
            blockAlpha = blockAlpha,
            structureProgress = structureProgress,
            ranges = ranges,
        )
    }

    /** Allocation-free lookup for block chrome that shares the block-enter timeline. */
    internal fun blockAlphaAt(blockId: BlockId, nowMillis: Long): Float =
        entries[blockId]?.blockEnter?.alphaAt(nowMillis) ?: 1f

    /** Allocation-free lookup for structure chrome that shares the settle timeline. */
    internal fun structureProgressAt(blockId: BlockId, nowMillis: Long): Float =
        entries[blockId]?.structureSettle?.progressAt(nowMillis) ?: 1f

    /**
     * Populates a reusable frame buffer for draw-phase backends.
     *
     * Unlike [frame], this performs no per-frame collection or range allocation after the buffer
     * has reached the largest active range count observed for the block.
     */
    internal fun populateFrame(
        blockId: BlockId,
        textLength: Int,
        nowMillis: Long,
        destination: MutableBlockRevealFrame,
    ): MutableBlockRevealFrame {
        destination.reset()
        val entry = entries[blockId] ?: return destination
        destination.blockAlpha = entry.blockEnter?.alphaAt(nowMillis) ?: 1f
        destination.structureProgress = entry.structureSettle?.progressAt(nowMillis) ?: 1f
        entry.ranges.forEach { reveal ->
            if (reveal.range.start < textLength) {
                val clippedEnd = reveal.range.endExclusive.coerceAtMost(textLength)
                if (clippedEnd > reveal.range.start) {
                    val alpha = reveal.alphaAt(nowMillis)
                    if (alpha < 1f) {
                        destination.add(reveal.range.start, clippedEnd, alpha)
                    }
                }
            }
        }
        return destination
    }

    /** Allocation-free frame traversal used by the platform long-text backend. */
    internal fun visitActiveRanges(
        blockId: BlockId,
        textLength: Int,
        nowMillis: Long,
        visitor: RevealRangeVisitor,
    ): Float {
        val entry = entries[blockId] ?: return 1f
        entry.ranges.forEach { reveal ->
            if (reveal.range.start < textLength) {
                val clippedEnd = reveal.range.endExclusive.coerceAtMost(textLength)
                if (clippedEnd > reveal.range.start) {
                    val alpha = reveal.alphaAt(nowMillis)
                    if (alpha < 1f) visitor.visit(reveal.range.start, clippedEnd, alpha)
                }
            }
        }
        return entry.blockEnter?.alphaAt(nowMillis) ?: 1f
    }

    fun hasActiveAnimations(nowMillis: Long): Boolean = entries.values.any { entry ->
        entry.blockEnter?.alphaAt(nowMillis)?.let { it < 1f } == true ||
            entry.structureSettle?.progressAt(nowMillis)?.let { it < 1f } == true ||
            entry.ranges.any { it.alphaAt(nowMillis) < 1f }
    }

    /**
     * Returns the exact remaining absolute-time reveal debt without waiting for a draw frame.
     *
     * This is a diagnostic value only: document publication and Complete must never wait for it.
     */
    fun remainingVisualTailMillis(nowMillis: Long): Long {
        val latestDeadline = entries.values.maxOfOrNull { entry ->
            maxOf(
                entry.blockEnter?.completionMillis ?: Long.MIN_VALUE,
                entry.structureSettle?.completionMillis ?: Long.MIN_VALUE,
                entry.ranges.maxOfOrNull(TimedReveal::completionMillis) ?: Long.MIN_VALUE,
            )
        } ?: return 0L
        if (latestDeadline == Long.MIN_VALUE) return 0L
        return (latestDeadline - nowMillis).coerceAtLeast(0L)
    }

    internal fun hasActiveAnimations(blockId: BlockId, nowMillis: Long): Boolean {
        val entry = entries[blockId] ?: return false
        return entry.blockEnter?.alphaAt(nowMillis)?.let { it < 1f } == true ||
            entry.structureSettle?.progressAt(nowMillis)?.let { it < 1f } == true ||
            entry.ranges.any { it.alphaAt(nowMillis) < 1f }
    }

    internal fun activeAppendBatchCount(blockId: BlockId, nowMillis: Long): Int =
        entries[blockId]?.ranges
            ?.asSequence()
            ?.filter { it.batchId != null && it.alphaAt(nowMillis) < 1f }
            ?.mapNotNull(TimedReveal::batchId)
            ?.distinct()
            ?.count()
            ?: 0

    fun settleAll() {
        if (entries.isEmpty()) return
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            entry.blockEnter = null
            entry.structureSettle = null
            entry.ranges.clear()
            if (entry.quality == RevealQuality.Full) iterator.remove()
        }
        markChanged()
    }

    /** Completes motion for a selection region without disturbing unrelated streaming blocks. */
    fun settle(blockIds: Set<BlockId>) {
        if (blockIds.isEmpty()) return
        var changed = false
        blockIds.forEach { blockId ->
            val entry = entries[blockId] ?: return@forEach
            entry.blockEnter = null
            entry.structureSettle = null
            entry.ranges.clear()
            if (entry.quality == RevealQuality.Full) {
                entries.remove(blockId)
            }
            changed = true
        }
        if (changed) markChanged()
    }

    fun clear() {
        entries.clear()
        sessionId = null
        lastAppliedDocumentRevision = -1
        lastTerminalPhase = null
        markChanged()
    }

    internal fun updateDurationScale(scale: Float, nowMillis: Long) {
        require(scale >= 0f) { "scale must be non-negative" }
        if (scale == durationScale) return
        // A runtime accessibility setting change must never make already-visible text dim again.
        settleAll()
        durationScale = scale
        pruneCompleted(nowMillis)
    }

    private fun applyDocumentChangeCleanup(state: MarkdownDocumentState) {
        val structureSettleBlockIds = state.motionPlan.intents.asSequence()
            .filterIsInstance<MotionIntent.StructureSettle>()
            .map(MotionIntent.StructureSettle::blockId)
            .toSet()
        state.diff?.changes?.forEach { change ->
            when (change) {
                is BlockChange.Removed -> entries.remove(change.blockId)?.also { markChanged() }

                is BlockChange.Replaced -> if (change.blockId !in structureSettleBlockIds) {
                    entries.remove(change.blockId)?.also { markChanged() }
                }

                is BlockChange.Inserted,
                is BlockChange.AppendedText,
                is BlockChange.Unchanged,
                -> Unit
            }
        }
    }

    private fun applyIntent(
        intent: MotionIntent,
        nowMillis: Long,
        spec: MarkdownMotionSpec,
        scale: Float,
    ) {
        when (intent) {
            is MotionIntent.BlockEnter -> {
                val quality = initialQuality(
                    textLength = intent.renderedRange.endExclusive,
                    policy = spec.performancePolicy,
                )
                entries[intent.blockId] = BlockEntry(
                    contentVersion = intent.contentVersion,
                    quality = quality,
                    blockEnter = TimedReveal(
                        range = intent.renderedRange,
                        startMillis = nowMillis,
                        durationMillis = scaledDuration(spec.blockEnter.durationMillis, scale),
                        easing = spec.blockEnter.easing,
                        grouping = RevealGrouping.Exact,
                    ),
                )
                markChanged()
            }

            is MotionIntent.TextAppend -> {
                val entry = entries.getOrPut(intent.blockId) {
                    BlockEntry(contentVersion = intent.contentVersion)
                }
                entry.contentVersion = intent.contentVersion
                val motion = spec.textAppend
                val duration = scaledDuration(motion.durationMillis, scale)
                entry.quality = nextQuality(
                    current = entry.quality,
                    intent = intent,
                    entry = entry,
                    nowMillis = nowMillis,
                    policy = spec.performancePolicy,
                )
                val pendingReveals = when (entry.quality) {
                    RevealQuality.Full -> intent.segments.map { segment ->
                        PendingReveal(
                            range = segment.renderedRange,
                            delayMillis = if (segment.sequenceSize <= 1) {
                                0L
                            } else {
                                motion.startWindowMillis *
                                    segment.sequenceIndex /
                                    segment.sequenceSize
                            },
                            grouping = RevealGrouping.Exact,
                        )
                    }

                    RevealQuality.Batched,
                    RevealQuality.Extreme,
                    -> intent.segments.toContiguousSuffix()?.let { suffix ->
                        listOf(
                            PendingReveal(
                                range = suffix,
                                delayMillis = 0L,
                                grouping = RevealGrouping.Batched,
                            ),
                        )
                    }.orEmpty()
                }
                pendingReveals.forEach { reveal ->
                    require(entry.ranges.none { it.range.overlaps(reveal.range) }) {
                        "Reveal ranges for one block must not overlap"
                    }
                    entry.ranges += TimedReveal(
                        range = reveal.range,
                        startMillis = nowMillis + scaledDuration(reveal.delayMillis, scale),
                        durationMillis = duration,
                        easing = motion.easing,
                        grouping = reveal.grouping,
                        batchId = intent.contentVersion,
                    )
                }
                enforceConcurrentAppendBatchLimit(
                    entry = entry,
                    policy = spec.performancePolicy,
                    nowMillis = nowMillis,
                    scale = scale,
                )
                enforceRangeLimit(
                    entry = entry,
                    policy = spec.performancePolicy,
                    nowMillis = nowMillis,
                    scale = scale,
                )
                markChanged()
            }

            is MotionIntent.StructureSettle -> {
                val motion = spec.structureSettle
                val entry = entries.getOrPut(intent.blockId) {
                    BlockEntry(contentVersion = intent.contentVersion)
                }
                entry.contentVersion = intent.contentVersion
                // Reinterpreted text invalidates old suffix ranges, while an in-flight block
                // entrance remains an independent visual timeline and must not jump to opaque.
                entry.ranges.clear()
                entry.structureSettle = TimedProgress(
                    startMillis = nowMillis,
                    durationMillis = scaledDuration(motion.durationMillis, scale),
                    easing = motion.easing,
                )
                markChanged()
            }
        }
    }

    private fun initialQuality(
        textLength: Int,
        policy: RevealPerformancePolicy,
    ): RevealQuality = when (policy.mode) {
        RevealPerformanceMode.FullFidelity -> RevealQuality.Full
        RevealPerformanceMode.Lightweight -> if (textLength >= policy.extremeBlockThreshold) {
            RevealQuality.Extreme
        } else {
            RevealQuality.Batched
        }

        RevealPerformanceMode.Adaptive -> when {
            textLength >= policy.extremeBlockThreshold -> RevealQuality.Extreme
            textLength >= policy.batchedBlockThreshold -> RevealQuality.Batched
            else -> RevealQuality.Full
        }
    }

    private fun nextQuality(
        current: RevealQuality,
        intent: MotionIntent.TextAppend,
        entry: BlockEntry,
        nowMillis: Long,
        policy: RevealPerformancePolicy,
    ): RevealQuality {
        val textLength = intent.segments.maxOfOrNull { it.renderedRange.endExclusive } ?: 0
        val activeRanges = entry.ranges.count { it.alphaAt(nowMillis) < 1f }
        val desired = when (policy.mode) {
            RevealPerformanceMode.FullFidelity -> RevealQuality.Full
            RevealPerformanceMode.Lightweight -> if (textLength >= policy.extremeBlockThreshold) {
                RevealQuality.Extreme
            } else {
                RevealQuality.Batched
            }

            RevealPerformanceMode.Adaptive -> when {
                textLength >= policy.extremeBlockThreshold -> RevealQuality.Extreme
                textLength >= policy.batchedBlockThreshold ||
                    activeRanges + intent.segments.size >
                    policy.fullFidelityActiveRangeLimit -> RevealQuality.Batched
                else -> RevealQuality.Full
            }
        }
        // A block never upgrades after reducing reveal detail. This keeps behavior deterministic
        // across every subsequent revision and avoids quality oscillation.
        return if (desired.ordinal > current.ordinal) desired else current
    }

    private fun enforceConcurrentAppendBatchLimit(
        entry: BlockEntry,
        policy: RevealPerformancePolicy,
        nowMillis: Long,
        scale: Float,
    ) {
        if (policy.mode == RevealPerformanceMode.FullFidelity) return
        while (true) {
            val activeBatchIds = entry.ranges.asSequence()
                .filter { it.batchId != null && it.alphaAt(nowMillis) < 1f }
                .mapNotNull(TimedReveal::batchId)
                .distinct()
                .toList()
            if (activeBatchIds.size <= policy.maxConcurrentAppendBatches) return
            accelerateBatch(
                entry = entry,
                batchId = activeBatchIds.first(),
                nowMillis = nowMillis,
                durationMillis = scaledDuration(policy.overflowCompletionMillis, scale),
            )
        }
    }

    private fun enforceRangeLimit(
        entry: BlockEntry,
        policy: RevealPerformancePolicy,
        nowMillis: Long,
        scale: Float,
    ) {
        val limit = when (entry.quality) {
            RevealQuality.Full -> return
            RevealQuality.Batched -> policy.batchedActiveRangeLimit
            RevealQuality.Extreme -> policy.extremeActiveRangeLimit
        }
        var batchedCount = entry.ranges.count { it.grouping == RevealGrouping.Batched }
        var index = 0
        while (batchedCount > limit && index < entry.ranges.size) {
            if (entry.ranges[index].grouping == RevealGrouping.Batched) {
                entry.ranges[index] = entry.ranges[index].accelerated(
                    nowMillis = nowMillis,
                    durationMillis = scaledDuration(policy.overflowCompletionMillis, scale),
                )
                batchedCount -= 1
            }
            index += 1
        }
    }

    private fun accelerateBatch(
        entry: BlockEntry,
        batchId: Long,
        nowMillis: Long,
        durationMillis: Long,
    ) {
        entry.ranges.indices.forEach { index ->
            if (entry.ranges[index].batchId == batchId) {
                entry.ranges[index] = entry.ranges[index].accelerated(
                    nowMillis = nowMillis,
                    durationMillis = durationMillis,
                )
            }
        }
    }

    private fun pruneCompleted(nowMillis: Long) {
        val iterator = entries.iterator()
        var changed = false
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.blockEnter?.alphaAt(nowMillis) == 1f) {
                entry.blockEnter = null
                changed = true
            }
            if (entry.structureSettle?.progressAt(nowMillis) == 1f) {
                entry.structureSettle = null
                changed = true
            }
            changed = entry.ranges.removeAll { it.alphaAt(nowMillis) == 1f } || changed
            if (
                entry.blockEnter == null &&
                entry.structureSettle == null &&
                entry.ranges.isEmpty() &&
                entry.quality == RevealQuality.Full
            ) {
                iterator.remove()
                changed = true
            }
        }
        if (changed) markChanged()
    }

    private fun scaledDuration(durationMillis: Long, scale: Float): Long =
        max(1L, (durationMillis * scale).toLong())

    private fun markChanged() {
        activityVersion += 1
    }

    private data class BlockEntry(
        var contentVersion: Long,
        var quality: RevealQuality = RevealQuality.Full,
        var blockEnter: TimedReveal? = null,
        var structureSettle: TimedProgress? = null,
        val ranges: MutableList<TimedReveal> = mutableListOf(),
    )

    private data class TimedReveal(
        val range: RenderedRange,
        val startMillis: Long,
        val durationMillis: Long,
        val easing: Easing,
        val grouping: RevealGrouping,
        val startAlpha: Float = 0f,
        val batchId: Long? = null,
    ) {
        val completionMillis: Long
            get() = startMillis + durationMillis

        fun alphaAt(nowMillis: Long): Float {
            val rawFraction = (nowMillis - startMillis).toFloat() / durationMillis
            val progress = easing.transform(rawFraction.coerceIn(0f, 1f))
            return startAlpha + (1f - startAlpha) * progress
        }

        fun accelerated(nowMillis: Long, durationMillis: Long): TimedReveal {
            val remainingMillis = completionMillis - nowMillis
            if (remainingMillis <= durationMillis) {
                // This batch no longer counts toward the regular concurrency bound, but retains
                // its original absolute timeline when it already completes inside the budget.
                return copy(
                    grouping = RevealGrouping.Overflow,
                    batchId = null,
                )
            }

            val currentAlpha = alphaAt(nowMillis)
            val remainingAlpha = 1f - currentAlpha
            val continuationEasing = if (
                easing === SwiftParagraphEasing &&
                remainingAlpha > 0f
            ) {
                val rawFraction = (nowMillis - startMillis).toFloat() / this.durationMillis
                val sourceVelocity = when {
                    rawFraction < 0f || rawFraction > 1f -> 0f
                    else -> (1f - startAlpha) *
                        SwiftParagraphEasing.derivative(rawFraction) /
                        this.durationMillis
                }
                val normalizedTangent = sourceVelocity * durationMillis / remainingAlpha
                normalizedTangent
                    .takeIf { it.isFinite() && it in 0f..3f }
                    ?.let(::MonotonicHermiteEaseOut)
            } else {
                null
            } ?: ProductEaseOut

            return copy(
                startMillis = nowMillis,
                durationMillis = durationMillis,
                easing = continuationEasing,
                grouping = RevealGrouping.Overflow,
                startAlpha = currentAlpha,
                batchId = null,
            )
        }
    }

    private data class TimedProgress(
        val startMillis: Long,
        val durationMillis: Long,
        val easing: Easing,
    ) {
        val completionMillis: Long
            get() = startMillis + durationMillis

        fun progressAt(nowMillis: Long): Float {
            val rawFraction = (nowMillis - startMillis).toFloat() / durationMillis
            return easing.transform(rawFraction.coerceIn(0f, 1f))
        }
    }

    private data class PendingReveal(
        val range: RenderedRange,
        val delayMillis: Long,
        val grouping: RevealGrouping,
    )
}

/**
 * Cubic Hermite continuation from zero to one with a preserved initial velocity and zero terminal
 * velocity. An initial tangent in [0, 3] makes this curve monotonic and prevents overshoot.
 */
internal class MonotonicHermiteEaseOut(
    private val initialTangent: Float,
) : Easing {
    init {
        require(initialTangent in 0f..3f) { "initialTangent must preserve monotonicity" }
    }

    override fun transform(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        val t2 = t * t
        val t3 = t2 * t
        val value = (-2f * t3 + 3f * t2) +
            (t3 - 2f * t2 + t) * initialTangent
        return value.coerceIn(0f, 1f)
    }
}

internal fun interface RevealRangeVisitor {
    fun visit(start: Int, endExclusive: Int, alpha: Float)
}

/** Reusable primitive storage for one block's draw frame. */
internal class MutableBlockRevealFrame(initialCapacity: Int = 8) {
    private var starts = IntArray(initialCapacity.coerceAtLeast(1))
    private var ends = IntArray(starts.size)
    private var alphas = FloatArray(starts.size)

    var blockAlpha: Float = 1f
        internal set
    var structureProgress: Float = 1f
        internal set
    var rangeCount: Int = 0
        private set

    val isFullyVisible: Boolean
        get() = blockAlpha >= 1f && structureProgress >= 1f && rangeCount == 0

    fun startAt(index: Int): Int = starts[index]

    fun endAt(index: Int): Int = ends[index]

    fun alphaAt(index: Int): Float = alphas[index]

    internal fun reset() {
        blockAlpha = 1f
        structureProgress = 1f
        rangeCount = 0
    }

    internal fun add(start: Int, endExclusive: Int, alpha: Float) {
        ensureCapacity(rangeCount + 1)
        starts[rangeCount] = start
        ends[rangeCount] = endExclusive
        alphas[rangeCount] = alpha
        rangeCount += 1
    }

    private fun ensureCapacity(required: Int) {
        if (required <= starts.size) return
        val nextSize = max(required, starts.size * 2)
        starts = starts.copyOf(nextSize)
        ends = ends.copyOf(nextSize)
        alphas = alphas.copyOf(nextSize)
    }
}

private enum class RevealQuality {
    Full,
    Batched,
    Extreme,
}

private enum class RevealGrouping {
    Exact,
    Batched,
    Overflow,
}

private fun List<RevealSegment>.toContiguousSuffix(): RenderedRange? {
    if (isEmpty()) return null
    zipWithNext().forEach { (before, after) ->
        require(before.renderedRange.endExclusive <= after.renderedRange.start) {
            "Reveal ranges for one block must not overlap"
        }
    }
    return RenderedRange(
        start = first().renderedRange.start,
        endExclusive = last().renderedRange.endExclusive,
    )
}

private fun RenderedRange.overlaps(other: RenderedRange): Boolean =
    start < other.endExclusive && other.start < endExclusive

data class RevealRangeAlpha(
    val range: RenderedRange,
    val alpha: Float,
)

data class BlockRevealFrame(
    val blockAlpha: Float,
    val structureProgress: Float,
    val ranges: List<RevealRangeAlpha>,
) {
    val isFullyVisible: Boolean
        get() = blockAlpha >= 1f && structureProgress >= 1f && ranges.isEmpty()

    companion object {
        val FullyVisible = BlockRevealFrame(1f, 1f, emptyList())
    }
}

@Composable
fun rememberRevealLedger(): RevealLedger = remember { RevealLedger() }
