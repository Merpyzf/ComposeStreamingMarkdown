package com.zhijian.composestreamingmarkdown.benchmark

import com.zhijian.composestreamingmarkdown.compose.TextRenderBackendId
import com.zhijian.composestreamingmarkdown.compose.TextRenderDiagnosticEvent
import com.zhijian.composestreamingmarkdown.compose.TextRenderDiagnosticSample
import com.zhijian.composestreamingmarkdown.core.BlockId
import java.util.concurrent.atomic.AtomicLongArray

internal enum class RecordedAttributionMode(val wireName: String) {
    Promotion("promotion"),
    Direct("direct");

    companion object {
        fun fromWireName(value: String?): RecordedAttributionMode = entries.firstOrNull {
            it.wireName == value
        } ?: Promotion
    }
}

internal const val RecordedAttributionExtra = "recordedAttribution"
private const val RecordedAttributionProperty =
    "com.zhijian.composestreamingmarkdown.recorded.attribution"
private const val RecordedGenerationTelemetryProperty =
    "com.zhijian.composestreamingmarkdown.recorded.generation-telemetry-v4"
private var recordedGenerationTelemetry: AtomicLongArray? = null

internal fun configureRecordedAttribution(
    mode: RecordedAttributionMode,
    isObserverEnabled: Boolean,
) {
    System.setProperty(RecordedAttributionProperty, mode.wireName)
    recordedGenerationTelemetry = if (isObserverEnabled) {
        AtomicLongArray(RecordedGenerationTelemetryFieldCount).also { counters ->
            System.getProperties()[RecordedGenerationTelemetryProperty] = counters
        }
    } else {
        System.getProperties().remove(RecordedGenerationTelemetryProperty)
        null
    }
}

internal fun clearRecordedAttributionTelemetry() {
    val installed = recordedGenerationTelemetry
    if (System.getProperties()[RecordedGenerationTelemetryProperty] === installed) {
        System.getProperties().remove(RecordedGenerationTelemetryProperty)
    }
    recordedGenerationTelemetry = null
}

/**
 * Measurement-only evidence for the recorded draw-phase candidate.
 *
 * Composition and layout are classified as alpha-only only after a draw reported active ranges
 * and before that block's content version changes or its reveal settles.
 */
internal class RecordedTextBenchmarkTelemetry(
    private val attributionMode: RecordedAttributionMode = RecordedAttributionMode.Promotion,
) {
    private val exactGenerationCounters = recordedGenerationTelemetry
    private val lock = Any()
    private val blocks = mutableMapOf<BlockId, BlockState>()

    private var totalRecordPasses = 0L
    private var totalReplayPasses = 0L
    private var totalClearPasses = 0L
    private var maxClearPasses = 0
    private var maxBandAreaPx = 0L
    private var totalBandAreaPx = 0L
    private var maxLayoutAreaPx = 0L
    private var totalLayoutAreaPx = 0L
    private var maxBandToLayoutRatio = 0f
    private var alphaOnlyCompositionCount = 0L
    private var alphaOnlyLayoutCount = 0L
    private var alphaOnlyRecordPasses = 0L
    private var maxRecordsPerLayout = 0
    private var layoutsWithRecords = 0L
    private var recordPassesWithoutLayout = 0L
    private var eligibleFrameCount = 0L
    private var firstFrameDirectCount = 0L
    private var directAttributionFrameCount = 0L
    private var promotedGenerationCount = 0L
    private var promotionRecordPasses = 0L
    private var postPromotionRecordPasses = 0L
    private var singleUseGenerationCount = 0L
    private var replayAttributedFrameCount = 0L
    private var unattributedReplayPasses = 0L
    private var maxPromotionsPerGeneration = 0

    fun onDiagnosticSample(sample: TextRenderDiagnosticSample) = synchronized(lock) {
        if (sample.backend != TextRenderBackendId.RecordedDrawPhase) return@synchronized
        val block = blocks.getOrPut(sample.blockId, ::BlockState)
        when (sample.event) {
            TextRenderDiagnosticEvent.Composition -> {
                if (
                    block.attributionKey?.layoutKey?.contentVersion != null &&
                    block.attributionKey?.layoutKey?.contentVersion != sample.contentVersion
                ) {
                    retireAttributionGeneration(block)
                }
                if (
                    block.hasActiveRevealAtLastDraw &&
                    block.lastDrawnContentVersion == sample.contentVersion
                ) {
                    alphaOnlyCompositionCount += 1
                }
            }

            TextRenderDiagnosticEvent.Layout -> {
                val nextLayoutKey = sample.layoutKey()
                if (
                    block.attributionKey?.layoutKey != null &&
                    block.attributionKey?.layoutKey != nextLayoutKey
                ) {
                    retireAttributionGeneration(block)
                }
                if (
                    block.hasActiveRevealAtLastDraw &&
                    block.lastDrawnContentVersion == sample.contentVersion
                ) {
                    alphaOnlyLayoutCount += 1
                }
                block.acceptLayout(nextLayoutKey)
                block.layoutAreaPx = sample.layoutAreaPx()
            }

            TextRenderDiagnosticEvent.Draw -> {
                val sampleLayoutArea = sample.layoutAreaPx()
                if (sampleLayoutArea > 0L) {
                    val layoutKey = sample.layoutKey()
                    if (block.layoutKey != layoutKey) {
                        // Draw-only benchmarks intentionally reuse a layout measured before the
                        // measurement reset. The draw sample carries its exact dimensions, so it
                        // establishes the first observable layout generation without a warm-up
                        // Layout sample leaking into the measured counters.
                        block.acceptLayout(layoutKey)
                    }
                    block.layoutAreaPx = sampleLayoutArea
                }
                val layoutArea = block.layoutAreaPx
                val recordPasses = sample.displayListRecordPasses

                classifyAttributionDraw(
                    block = block,
                    sample = sample,
                    layoutArea = layoutArea,
                )

                totalRecordPasses += recordPasses
                totalReplayPasses += sample.displayListReplayPasses
                maxBandAreaPx = maxOf(maxBandAreaPx, sample.offscreenAreaPx)
                maxLayoutAreaPx = maxOf(maxLayoutAreaPx, layoutArea)

                if (recordPasses > 0) {
                    val hasMatchingLayout = block.layoutGeneration > 0L &&
                        block.layoutKey == sample.layoutKey() &&
                        layoutArea > 0L
                    if (!hasMatchingLayout) recordPassesWithoutLayout += recordPasses

                    val isSameLayout = block.recordedLayoutGeneration == block.layoutGeneration &&
                        block.recordedContentVersion == sample.contentVersion
                    if (isSameLayout) {
                        alphaOnlyRecordPasses += recordPasses
                        block.recordsForLayout += recordPasses
                    } else {
                        block.recordedLayoutGeneration = block.layoutGeneration
                        block.recordedContentVersion = sample.contentVersion
                        block.recordsForLayout = recordPasses
                        layoutsWithRecords += 1
                    }
                    maxRecordsPerLayout = maxOf(maxRecordsPerLayout, block.recordsForLayout)

                    totalBandAreaPx += sample.offscreenAreaPx * recordPasses
                    totalLayoutAreaPx += layoutArea * recordPasses
                    val ratio = if (layoutArea > 0L) {
                        sample.offscreenAreaPx.toFloat() / layoutArea.toFloat()
                    } else {
                        0f
                    }
                    maxBandToLayoutRatio = maxOf(maxBandToLayoutRatio, ratio)
                }

                if (
                    sample.textDrawPasses > 0 ||
                    sample.displayListReplayPasses > 0 ||
                    sample.displayListRecordPasses > 0
                ) {
                    block.lastDrawnContentVersion = sample.contentVersion
                    block.hasActiveRevealAtLastDraw = sample.activeRangeCount > 0
                }
            }

            TextRenderDiagnosticEvent.Release -> {
                retireAttributionGeneration(block)
                totalClearPasses += sample.displayListRecordPasses
                maxClearPasses = maxOf(maxClearPasses, sample.displayListRecordPasses)
            }

            TextRenderDiagnosticEvent.FullLayoutRebuild,
            TextRenderDiagnosticEvent.IncrementalReflow,
            -> Unit
        }
    }

    private fun classifyAttributionDraw(
        block: BlockState,
        sample: TextRenderDiagnosticSample,
        layoutArea: Long,
    ) {
        val didDraw = sample.textDrawPasses > 0 ||
            sample.displayListRecordPasses > 0 ||
            sample.displayListReplayPasses > 0
        val isEligible = sample.activeRangeCount > 0 && layoutArea > 0L && didDraw
        if (!isEligible) {
            if (sample.activeRangeCount == 0) retireAttributionGeneration(block)
            return
        }

        eligibleFrameCount += 1
        if (attributionMode == RecordedAttributionMode.Direct) {
            directAttributionFrameCount += 1
            return
        }

        val key = AttributionKey(
            layoutKey = sample.layoutKey(),
            activeRangeCount = sample.activeRangeCount,
            bandAreaPx = sample.offscreenAreaPx,
        )
        val isExactDirectFrame = sample.displayListRecordPasses == 0 &&
            sample.displayListReplayPasses == 0 &&
            sample.textDrawPasses > 0
        if (isExactDirectFrame) {
            if (block.isPromotionPending && block.attributionKey == key) return
            retireAttributionGeneration(block)
            block.attributionKey = key
            block.isPromotionPending = true
            block.hasPromotedGeneration = false
            block.promotionsForGeneration = 0
            firstFrameDirectCount += 1
            return
        }

        val recordPasses = sample.displayListRecordPasses
        if (recordPasses > 0) {
            if (block.isPromotionPending) {
                promotedGenerationCount += 1
                promotionRecordPasses += recordPasses
                block.isPromotionPending = false
                block.hasPromotedGeneration = true
                block.attributionKey = key
                block.promotionsForGeneration = recordPasses
            } else if (block.hasPromotedGeneration && block.attributionKey == key) {
                postPromotionRecordPasses += recordPasses
                block.promotionsForGeneration += recordPasses
            } else {
                // The observer may start after the first direct frame. Treat the first visible
                // record as that generation's promotion; a later record remains post-promotion.
                promotedGenerationCount += 1
                promotionRecordPasses += recordPasses
                block.hasPromotedGeneration = true
                block.attributionKey = key
                block.promotionsForGeneration = recordPasses
            }
            maxPromotionsPerGeneration = maxOf(
                maxPromotionsPerGeneration,
                block.promotionsForGeneration,
            )
        }

        if (sample.displayListReplayPasses > 0) {
            replayAttributedFrameCount += 1
            if (!block.hasPromotedGeneration) {
                // Draw-only measurement can reset its observer after the layer was promoted.
                // The backend emits replay passes only after matching the live generation.
                block.hasPromotedGeneration = true
                block.attributionKey = key
            } else if (block.attributionKey != key) {
                unattributedReplayPasses += sample.displayListReplayPasses
            }
        }
    }

    private fun retireAttributionGeneration(block: BlockState) {
        if (block.isPromotionPending) singleUseGenerationCount += 1
        block.attributionKey = null
        block.isPromotionPending = false
        block.hasPromotedGeneration = false
        block.promotionsForGeneration = 0
    }

    fun reset() = synchronized(lock) {
        blocks.clear()
        totalRecordPasses = 0L
        totalReplayPasses = 0L
        totalClearPasses = 0L
        maxClearPasses = 0
        maxBandAreaPx = 0L
        totalBandAreaPx = 0L
        maxLayoutAreaPx = 0L
        totalLayoutAreaPx = 0L
        maxBandToLayoutRatio = 0f
        alphaOnlyCompositionCount = 0L
        alphaOnlyLayoutCount = 0L
        alphaOnlyRecordPasses = 0L
        maxRecordsPerLayout = 0
        layoutsWithRecords = 0L
        recordPassesWithoutLayout = 0L
        eligibleFrameCount = 0L
        firstFrameDirectCount = 0L
        directAttributionFrameCount = 0L
        promotedGenerationCount = 0L
        promotionRecordPasses = 0L
        postPromotionRecordPasses = 0L
        singleUseGenerationCount = 0L
        replayAttributedFrameCount = 0L
        unattributedReplayPasses = 0L
        maxPromotionsPerGeneration = 0
        exactGenerationCounters?.clearRecordedGenerationTelemetry()
    }

    fun snapshot(): RecordedTextBenchmarkTelemetrySnapshot = synchronized(lock) {
        val exact = exactGenerationCounters?.snapshotRecordedGenerationTelemetry()
        RecordedTextBenchmarkTelemetrySnapshot(
            totalDisplayListRecordPasses = totalRecordPasses,
            totalDisplayListReplayPasses = totalReplayPasses,
            totalDisplayListClearPasses = totalClearPasses,
            maxDisplayListClearPasses = maxClearPasses,
            maxRecordedBandAreaPx = maxBandAreaPx,
            totalRecordedBandAreaPx = totalBandAreaPx,
            maxRecordedLayoutAreaPx = maxLayoutAreaPx,
            totalRecordedLayoutAreaPx = totalLayoutAreaPx,
            maxRecordedBandToLayoutRatio = maxBandToLayoutRatio,
            alphaOnlyCompositionCount = alphaOnlyCompositionCount,
            alphaOnlyLayoutCount = alphaOnlyLayoutCount,
            alphaOnlyDisplayListRecordPasses = alphaOnlyRecordPasses,
            maxNonEmptyDisplayListRecordsPerLayout = maxRecordsPerLayout,
            layoutsWithDisplayListRecords = layoutsWithRecords,
            displayListRecordPassesWithoutLayout = recordPassesWithoutLayout,
            attributionMode = attributionMode,
            hasExactGenerationTelemetry = exact != null,
            recordedEligibleFrameCount = exact?.eligibleFrames ?: eligibleFrameCount,
            recordedFirstFrameDirectCount = exact?.firstDirectFrames ?: firstFrameDirectCount,
            recordedDirectAttributionFrameCount = exact?.directFrames
                ?: directAttributionFrameCount,
            recordedPromotedGenerationCount = exact?.promotedGenerations
                ?: promotedGenerationCount,
            recordedPromotionRecordPasses = exact?.promotionRecords ?: promotionRecordPasses,
            recordedPostPromotionRecordPasses = exact?.postPromotionRecords
                ?: postPromotionRecordPasses,
            recordedSingleUseGenerationCount = exact?.singleUseGenerations
                ?: (singleUseGenerationCount + blocks.values.count(BlockState::isPromotionPending)),
            recordedReplayAttributedFrameCount = exact?.attributedReplays
                ?: replayAttributedFrameCount,
            recordedUnattributedReplayPasses = exact?.unattributedReplays
                ?: unattributedReplayPasses,
            maxRecordedPromotionsPerGeneration = exact?.maximumPromotions?.toInt()
                ?: maxPromotionsPerGeneration,
        )
    }

    private data class BlockState(
        var layoutGeneration: Long = 0L,
        var layoutKey: LayoutKey? = null,
        var layoutAreaPx: Long = 0L,
        var recordedLayoutGeneration: Long = Long.MIN_VALUE,
        var recordedContentVersion: Long = Long.MIN_VALUE,
        var recordsForLayout: Int = 0,
        var lastDrawnContentVersion: Long = Long.MIN_VALUE,
        var hasActiveRevealAtLastDraw: Boolean = false,
        var attributionKey: AttributionKey? = null,
        var isPromotionPending: Boolean = false,
        var hasPromotedGeneration: Boolean = false,
        var promotionsForGeneration: Int = 0,
    ) {
        fun acceptLayout(nextKey: LayoutKey) {
            if (layoutKey == nextKey) return
            layoutGeneration += 1
            layoutKey = nextKey
        }
    }
}

/**
 * Conservative benchmark-only identity for one accepted Compose text layout.
 *
 * A parent remeasure can emit another Layout sample without producing a new TextLayoutResult.
 * Treating every measure as a new generation would hide a second display-list recording for the
 * same layout. Formal scenarios keep style stable, so content version and final dimensions are the
 * strictest identity available without widening the public diagnostic payload.
 */
private data class LayoutKey(
    val contentVersion: Long,
    val widthPx: Int,
    val heightPx: Int,
)

private data class AttributionKey(
    val layoutKey: LayoutKey,
    val activeRangeCount: Int,
    val bandAreaPx: Long,
)

private data class ExactRecordedGenerationTelemetry(
    val eligibleFrames: Long,
    val firstDirectFrames: Long,
    val directFrames: Long,
    val promotedGenerations: Long,
    val promotionRecords: Long,
    val postPromotionRecords: Long,
    val singleUseGenerations: Long,
    val attributedReplays: Long,
    val unattributedReplays: Long,
    val maximumPromotions: Long,
)

private fun AtomicLongArray.snapshotRecordedGenerationTelemetry() =
    ExactRecordedGenerationTelemetry(
        eligibleFrames = get(RecordedGenerationEligibleFrames),
        firstDirectFrames = get(RecordedGenerationFirstDirectFrames),
        directFrames = get(RecordedGenerationDirectFrames),
        promotedGenerations = get(RecordedGenerationPromoted),
        promotionRecords = get(RecordedGenerationPromotionRecords),
        postPromotionRecords = get(RecordedGenerationPostPromotionRecords),
        singleUseGenerations = get(RecordedGenerationSingleUse),
        attributedReplays = get(RecordedGenerationAttributedReplays),
        unattributedReplays = get(RecordedGenerationUnattributedReplays),
        maximumPromotions = get(RecordedGenerationMaximumPromotions),
    )

private fun AtomicLongArray.clearRecordedGenerationTelemetry() {
    repeat(RecordedGenerationTelemetryFieldCount) { index -> set(index, 0L) }
}

internal data class RecordedTextBenchmarkTelemetrySnapshot(
    val totalDisplayListRecordPasses: Long,
    val totalDisplayListReplayPasses: Long,
    val totalDisplayListClearPasses: Long,
    val maxDisplayListClearPasses: Int,
    val maxRecordedBandAreaPx: Long,
    val totalRecordedBandAreaPx: Long,
    val maxRecordedLayoutAreaPx: Long,
    val totalRecordedLayoutAreaPx: Long,
    val maxRecordedBandToLayoutRatio: Float,
    val alphaOnlyCompositionCount: Long,
    val alphaOnlyLayoutCount: Long,
    val alphaOnlyDisplayListRecordPasses: Long,
    val maxNonEmptyDisplayListRecordsPerLayout: Int,
    val layoutsWithDisplayListRecords: Long,
    val displayListRecordPassesWithoutLayout: Long,
    val attributionMode: RecordedAttributionMode,
    val hasExactGenerationTelemetry: Boolean,
    val recordedEligibleFrameCount: Long,
    val recordedFirstFrameDirectCount: Long,
    val recordedDirectAttributionFrameCount: Long,
    val recordedPromotedGenerationCount: Long,
    val recordedPromotionRecordPasses: Long,
    val recordedPostPromotionRecordPasses: Long,
    val recordedSingleUseGenerationCount: Long,
    val recordedReplayAttributedFrameCount: Long,
    val recordedUnattributedReplayPasses: Long,
    val maxRecordedPromotionsPerGeneration: Int,
) {
    val recordedBandToLayoutAreaRatio: Double
        get() = if (totalRecordedLayoutAreaPx > 0L) {
            totalRecordedBandAreaPx.toDouble() / totalRecordedLayoutAreaPx.toDouble()
        } else {
            0.0
        }
}

internal fun StringBuilder.appendRecordedTextTelemetryJson(
    snapshot: RecordedTextBenchmarkTelemetrySnapshot,
) {
    append("\"recordedTelemetrySchemaVersion\":1,")
    append("\"recordedAttributionSchemaVersion\":4,")
    append("\"recordedAttributionExactGenerationTelemetry\":")
        .append(snapshot.hasExactGenerationTelemetry).append(',')
    append("\"recordedAttributionMode\":\"")
        .append(snapshot.attributionMode.wireName).append("\",")
    append("\"recordedPromotionEligible\":")
        .append(
            snapshot.attributionMode == RecordedAttributionMode.Promotion &&
                snapshot.recordedEligibleFrameCount > 0L,
        )
        .append(',')
    append("\"recordedEligibleFrameCount\":")
        .append(snapshot.recordedEligibleFrameCount).append(',')
    append("\"recordedFirstFrameDirectCount\":")
        .append(snapshot.recordedFirstFrameDirectCount).append(',')
    append("\"recordedDirectAttributionFrameCount\":")
        .append(snapshot.recordedDirectAttributionFrameCount).append(',')
    append("\"recordedPromotedGenerationCount\":")
        .append(snapshot.recordedPromotedGenerationCount).append(',')
    append("\"recordedPromotionRecordPasses\":")
        .append(snapshot.recordedPromotionRecordPasses).append(',')
    append("\"recordedPostPromotionRecordPasses\":")
        .append(snapshot.recordedPostPromotionRecordPasses).append(',')
    append("\"recordedSingleUseGenerationCount\":")
        .append(snapshot.recordedSingleUseGenerationCount).append(',')
    append("\"recordedReplayAttributedFrameCount\":")
        .append(snapshot.recordedReplayAttributedFrameCount).append(',')
    append("\"recordedUnattributedReplayPasses\":")
        .append(snapshot.recordedUnattributedReplayPasses).append(',')
    append("\"maxRecordedPromotionsPerGeneration\":")
        .append(snapshot.maxRecordedPromotionsPerGeneration).append(',')
    append("\"totalDisplayListRecordPasses\":")
        .append(snapshot.totalDisplayListRecordPasses).append(',')
    append("\"totalDisplayListReplayPasses\":")
        .append(snapshot.totalDisplayListReplayPasses).append(',')
    append("\"totalDisplayListClearPasses\":")
        .append(snapshot.totalDisplayListClearPasses).append(',')
    append("\"maxDisplayListClearPasses\":")
        .append(snapshot.maxDisplayListClearPasses).append(',')
    append("\"maxRecordedBandAreaPx\":").append(snapshot.maxRecordedBandAreaPx).append(',')
    append("\"totalRecordedBandAreaPx\":").append(snapshot.totalRecordedBandAreaPx).append(',')
    append("\"maxRecordedLayoutAreaPx\":")
        .append(snapshot.maxRecordedLayoutAreaPx).append(',')
    append("\"totalRecordedLayoutAreaPx\":")
        .append(snapshot.totalRecordedLayoutAreaPx).append(',')
    append("\"maxRecordedBandToLayoutRatio\":")
        .append(snapshot.maxRecordedBandToLayoutRatio).append(',')
    append("\"recordedBandToLayoutAreaRatio\":")
        .append(snapshot.recordedBandToLayoutAreaRatio).append(',')
    append("\"alphaOnlyCompositionCount\":")
        .append(snapshot.alphaOnlyCompositionCount).append(',')
    append("\"alphaOnlyLayoutCount\":").append(snapshot.alphaOnlyLayoutCount).append(',')
    append("\"alphaOnlyDisplayListRecordPasses\":")
        .append(snapshot.alphaOnlyDisplayListRecordPasses).append(',')
    append("\"maxNonEmptyDisplayListRecordsPerLayout\":")
        .append(snapshot.maxNonEmptyDisplayListRecordsPerLayout).append(',')
    append("\"layoutsWithDisplayListRecords\":")
        .append(snapshot.layoutsWithDisplayListRecords).append(',')
    append("\"displayListRecordPassesWithoutLayout\":")
        .append(snapshot.displayListRecordPassesWithoutLayout).append(',')
}

private fun TextRenderDiagnosticSample.layoutAreaPx(): Long =
    layoutWidthPx.toLong() * layoutHeightPx.toLong()

private fun TextRenderDiagnosticSample.layoutKey(): LayoutKey = LayoutKey(
    contentVersion = contentVersion,
    widthPx = layoutWidthPx,
    heightPx = layoutHeightPx,
)

private const val RecordedGenerationEligibleFrames = 0
private const val RecordedGenerationFirstDirectFrames = 1
private const val RecordedGenerationDirectFrames = 2
private const val RecordedGenerationPromoted = 3
private const val RecordedGenerationPromotionRecords = 4
private const val RecordedGenerationPostPromotionRecords = 5
private const val RecordedGenerationSingleUse = 6
private const val RecordedGenerationAttributedReplays = 7
private const val RecordedGenerationUnattributedReplays = 8
private const val RecordedGenerationMaximumPromotions = 9
private const val RecordedGenerationTelemetryFieldCount = 10
