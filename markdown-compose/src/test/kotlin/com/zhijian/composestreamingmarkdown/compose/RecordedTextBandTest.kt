package com.zhijian.composestreamingmarkdown.compose

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.atomic.AtomicLongArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordedTextBandTest {
    @Test
    fun bandUsesOutwardIntegerBoundsWithOnePixelSafety() {
        val band = calculateRecordedTextBand(
            bounds = listOf(Rect(10.25f, 20.75f, 30.1f, 40.2f)),
            layoutSize = IntSize(100, 80),
        )

        assertEquals(RecordedTextBand(9, 19, 32, 42), band)
    }

    @Test
    fun bandClampsToLayoutAndIgnoresInvalidBounds() {
        val band = calculateRecordedTextBand(
            bounds = listOf(
                Rect(Float.NaN, 0f, 4f, 4f),
                Rect(-4f, -3f, 102f, 83f),
            ),
            layoutSize = IntSize(100, 80),
        )

        assertEquals(RecordedTextBand(0, 0, 100, 80), band)
        assertNull(
            calculateRecordedTextBand(
                bounds = listOf(Rect(2f, 3f, 2f, 4f)),
                layoutSize = IntSize(100, 80),
            ),
        )
    }

    @Test
    fun expandingBandKeepsPriorCoverage() {
        val first = RecordedTextBand(10, 20, 30, 40)
        val second = RecordedTextBand(25, 15, 45, 35)

        val union = first.union(second)

        assertEquals(RecordedTextBand(10, 15, 45, 40), union)
        assertTrue(union.contains(first))
        assertTrue(union.contains(second))
    }

    @Test
    fun promotionWaitsForStrictlyNewerSharedFrameStamp() {
        val tracker = RecordedPromotionTracker()
        val layout = Any()

        val first = tracker.nextFrame(layout, 7L, 3L, frameStamp = 100L)
        val duplicateDraw = tracker.nextFrame(layout, 7L, 3L, frameStamp = 100L)
        val promotion = tracker.nextFrame(layout, 7L, 3L, frameStamp = 101L)
        val replay = tracker.nextFrame(layout, 7L, 3L, frameStamp = 102L)

        assertEquals(RecordedPromotionAction.DirectFirstFrame, first)
        assertEquals(RecordedPromotionAction.DirectSameFrame, duplicateDraw)
        assertEquals(RecordedPromotionAction.Promote, promotion)
        assertEquals(RecordedPromotionAction.Replay, replay)
        assertEquals(0L, tracker.completedSingleUseGenerationCount)
    }

    @Test
    fun singleFrameGenerationIsRetiredWithoutPromotion() {
        val tracker = RecordedPromotionTracker()
        val firstLayout = Any()
        val nextLayout = Any()

        tracker.nextFrame(firstLayout, 1L, 1L, frameStamp = 200L)
        val next = tracker.nextFrame(nextLayout, 2L, 2L, frameStamp = 201L)

        assertEquals(RecordedPromotionAction.DirectFirstFrame, next)
        assertEquals(1L, tracker.completedSingleUseGenerationCount)
        assertEquals(1, tracker.finishGeneration())
        assertEquals(2L, tracker.completedSingleUseGenerationCount)
        assertEquals(0, tracker.finishGeneration())
    }

    @Test
    fun layoutContentAndRangeBandEachDefineThePromotionGeneration() {
        val tracker = RecordedPromotionTracker()
        val firstLayout = Any()
        val secondLayout = Any()

        tracker.nextFrame(firstLayout, 1L, 1L, frameStamp = 300L)
        assertEquals(
            RecordedPromotionAction.DirectFirstFrame,
            tracker.nextFrame(firstLayout, 2L, 1L, frameStamp = 301L),
        )
        assertEquals(
            RecordedPromotionAction.DirectFirstFrame,
            tracker.nextFrame(firstLayout, 2L, 2L, frameStamp = 302L),
        )
        assertEquals(
            RecordedPromotionAction.DirectFirstFrame,
            tracker.nextFrame(secondLayout, 2L, 2L, frameStamp = 303L),
        )
        assertEquals(
            RecordedPromotionAction.Promote,
            tracker.nextFrame(secondLayout, 2L, 2L, frameStamp = 304L),
        )
        assertEquals(
            RecordedPromotionAction.Replay,
            tracker.nextFrame(secondLayout, 2L, 2L, frameStamp = 305L),
        )
    }

    @Test
    fun exactTelemetryCountsCompletedRecordsInsteadOfPlannedPromotionActions() {
        val tracker = RecordedPromotionTracker()
        val telemetry = RecordedGenerationTelemetry(AtomicLongArray(10))
        val layout = Any()

        val first = tracker.nextFrame(layout, 1L, 1L, frameStamp = 400L)
        telemetry.recordPromotionFrame(first, tracker.currentGeneration, 0L)
        val promotion = tracker.nextFrame(layout, 1L, 1L, frameStamp = 401L)
        telemetry.recordPromotionFrame(promotion, tracker.currentGeneration, 0L)

        assertEquals(
            RecordedGenerationTelemetrySnapshot(
                promotedGenerations = 1L,
                promotionRecords = 0L,
                postPromotionRecords = 0L,
                maximumRecordsPerGeneration = 0L,
            ),
            telemetry.snapshot(),
        )

        telemetry.recordDisplayListRecord(tracker.currentGeneration)
        assertEquals(1L, telemetry.snapshot().promotionRecords)
        assertEquals(0L, telemetry.snapshot().postPromotionRecords)
        assertEquals(1L, telemetry.snapshot().maximumRecordsPerGeneration)

        telemetry.recordDisplayListRecord(tracker.currentGeneration)
        assertEquals(1L, telemetry.snapshot().promotionRecords)
        assertEquals(1L, telemetry.snapshot().postPromotionRecords)
        assertEquals(2L, telemetry.snapshot().maximumRecordsPerGeneration)
    }
}
