package com.zhijian.composestreamingmarkdown.macrobenchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor
import androidx.benchmark.traceprocessor.processNameLikePkg
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalMetricApi::class)
internal fun formalFrameAndMemoryMetrics(): List<Metric> = listOf(
    FrameTimingMetric(),
    FrameTimelineCoverageMetric(),
    UiPipelineSliceMetric(),
    MemoryUsageMetric(MemoryUsageMetric.Mode.Max),
    MemoryUsageMetric(MemoryUsageMetric.Mode.Last),
)

@OptIn(ExperimentalMetricApi::class)
internal fun formalTableFrameAndMemoryMetrics(): List<Metric> =
    formalFrameAndMemoryMetrics() + TableLayoutSliceMetric()

/**
 * Makes target-process FrameTimeline coverage explicit in benchmarkData.json.
 *
 * [FrameTimingMetric] already requires actual/expected slices while deriving API 31+ overrun
 * samples. These counts provide a separately named, fail-closed coverage signal so the external
 * gate cannot mistake callback cadence or gfxinfo for exact FrameTimeline evidence.
 */
@OptIn(ExperimentalMetricApi::class)
internal class FrameTimelineCoverageMetric : TraceMetric() {
    override fun getMeasurements(
        captureInfo: Metric.CaptureInfo,
        traceSession: TraceProcessor.Session,
    ): List<Metric.Measurement> {
        if (captureInfo.apiLevel < MinimumExactFrameTimelineApi) {
            return listOf(
                Metric.Measurement(FrameTimelineActualSliceCountMetric, 0.0),
                Metric.Measurement(FrameTimelineExpectedSliceCountMetric, 0.0),
                Metric.Measurement(FrameTimelineSliceCoverageMetric, 0.0),
            )
        }
        val processClause = processNameLikePkg(captureInfo.targetPackageName)
        val row = traceSession.query(
            """
            SELECT
                (
                    SELECT COUNT(*)
                    FROM actual_frame_timeline_slice
                    INNER JOIN process USING(upid)
                    WHERE $processClause AND actual_frame_timeline_slice.dur > 0
                ) AS actual_count,
                (
                    SELECT COUNT(*)
                    FROM expected_frame_timeline_slice
                    INNER JOIN process USING(upid)
                    WHERE $processClause AND expected_frame_timeline_slice.dur > 0
                ) AS expected_count
            """.trimIndent(),
        ).firstOrNull() ?: error("FrameTimeline coverage query returned no row")
        val actualCount = row.long("actual_count")
        val expectedCount = row.long("expected_count")
        check(actualCount > 0L && expectedCount > 0L) {
            "Exact FrameTimeline coverage is missing for ${captureInfo.targetPackageName}: " +
                "actual=$actualCount expected=$expectedCount"
        }
        val coverage = min(actualCount, expectedCount).toDouble() / max(actualCount, expectedCount)
        return listOf(
            Metric.Measurement(FrameTimelineActualSliceCountMetric, actualCount.toDouble()),
            Metric.Measurement(FrameTimelineExpectedSliceCountMetric, expectedCount.toDouble()),
            Metric.Measurement(FrameTimelineSliceCoverageMetric, coverage),
        )
    }
}

/** Target-process Perfetto slice percentiles used for Recorded attribution and promotion gates. */
@OptIn(ExperimentalMetricApi::class)
internal class UiPipelineSliceMetric : TraceMetric() {
    override fun getMeasurements(
        captureInfo: Metric.CaptureInfo,
        traceSession: TraceProcessor.Session,
    ): List<Metric.Measurement> {
        val processClause = processNameLikePkg(captureInfo.targetPackageName)

        fun durationsMillis(nameClause: String, label: String): List<Double> {
            val durations = traceSession.query(
                """
                SELECT slice.dur AS duration_ns
                FROM slice
                INNER JOIN thread_track ON slice.track_id = thread_track.id
                INNER JOIN thread USING(utid)
                INNER JOIN process USING(upid)
                WHERE $processClause
                    AND slice.dur > 0
                    AND ($nameClause)
                """.trimIndent(),
            ).map { row -> row.long("duration_ns") / NanosecondsPerMillisecond }
                .toList()
            check(durations.size >= MinimumUiPipelineSliceSamples) {
                "$label Perfetto slices are missing or insufficient for " +
                    "${captureInfo.targetPackageName}: ${durations.size}"
            }
            return durations
        }

        val drawFrames = durationsMillis(
            nameClause = "slice.name GLOB 'DrawFrames*'",
            label = "DrawFrames",
        )
        val dequeueBuffer = durationsMillis(
            nameClause = "slice.name = 'dequeueBuffer'",
            label = "dequeueBuffer",
        )
        val viewRoot = durationsMillis(
            nameClause = "slice.name = 'traversal'",
            label = "ViewRoot traversal",
        )
        return buildList {
            addSliceMeasurements(
                countMetric = DrawFramesSliceCountMetric,
                p95Metric = DrawFramesP95Metric,
                p99Metric = DrawFramesP99Metric,
                values = drawFrames,
            )
            addSliceMeasurements(
                countMetric = DequeueBufferSliceCountMetric,
                p95Metric = DequeueBufferP95Metric,
                p99Metric = DequeueBufferP99Metric,
                values = dequeueBuffer,
            )
            addSliceMeasurements(
                countMetric = ViewRootSliceCountMetric,
                p95Metric = ViewRootP95Metric,
                p99Metric = ViewRootP99Metric,
                values = viewRoot,
            )
        }
    }

    private fun MutableList<Metric.Measurement>.addSliceMeasurements(
        countMetric: String,
        p95Metric: String,
        p99Metric: String,
        values: List<Double>,
    ) {
        add(Metric.Measurement(countMetric, values.size.toDouble()))
        add(Metric.Measurement(p95Metric, values.percentile(0.95)))
        add(Metric.Measurement(p99Metric, values.percentile(0.99)))
    }
}

/** Compose text/layout slices used by the fixed60 500-cell probe qualification. */
@OptIn(ExperimentalMetricApi::class)
internal class TableLayoutSliceMetric : TraceMetric() {
    override fun getMeasurements(
        captureInfo: Metric.CaptureInfo,
        traceSession: TraceProcessor.Session,
    ): List<Metric.Measurement> {
        val processClause = processNameLikePkg(captureInfo.targetPackageName)

        fun durationsMillis(nameClause: String): List<Double> =
            traceSession.query(
                """
                SELECT slice.dur AS duration_ns
                FROM slice
                INNER JOIN thread_track ON slice.track_id = thread_track.id
                INNER JOIN thread USING(utid)
                INNER JOIN process USING(upid)
                WHERE $processClause
                    AND slice.dur > 0
                    AND ($nameClause)
                """.trimIndent(),
            ).map { row -> row.long("duration_ns") / NanosecondsPerMillisecond }
                .toList()

        val textInitLayout = durationsMillis("slice.name = 'TextLayout:initLayout'")
        val measureAndLayout = durationsMillis("slice.name GLOB '*measureAndLayout'")
        check(textInitLayout.isNotEmpty()) {
            "TextLayout:initLayout Perfetto slices are missing for ${captureInfo.targetPackageName}"
        }
        check(measureAndLayout.isNotEmpty()) {
            "measureAndLayout Perfetto slices are missing for ${captureInfo.targetPackageName}"
        }
        return listOf(
            Metric.Measurement(TextLayoutInitLayoutSliceCountMetric, textInitLayout.size.toDouble()),
            Metric.Measurement(MeasureAndLayoutSliceCountMetric, measureAndLayout.size.toDouble()),
            Metric.Measurement(
                MeasureAndLayoutMaxMetric,
                measureAndLayout.maxOrNull() ?: 0.0,
            ),
        )
    }
}

private fun List<Double>.percentile(fraction: Double): Double {
    check(isNotEmpty())
    val ordered = sorted()
    return ordered[ceil((ordered.lastIndex) * fraction).toInt()]
}

internal const val FrameTimelineActualSliceCountMetric = "frameTimelineActualSliceCount"
internal const val FrameTimelineExpectedSliceCountMetric = "frameTimelineExpectedSliceCount"
internal const val FrameTimelineSliceCoverageMetric = "frameTimelineSliceCoverage"
internal const val DrawFramesSliceCountMetric = "drawFramesSliceCount"
internal const val DrawFramesP95Metric = "drawFramesP95Ms"
internal const val DrawFramesP99Metric = "drawFramesP99Ms"
internal const val DequeueBufferSliceCountMetric = "dequeueBufferSliceCount"
internal const val DequeueBufferP95Metric = "dequeueBufferP95Ms"
internal const val DequeueBufferP99Metric = "dequeueBufferP99Ms"
internal const val ViewRootSliceCountMetric = "viewRootSliceCount"
internal const val ViewRootP95Metric = "viewRootP95Ms"
internal const val ViewRootP99Metric = "viewRootP99Ms"
internal const val TextLayoutInitLayoutSliceCountMetric = "textLayoutInitLayoutSliceCount"
internal const val MeasureAndLayoutSliceCountMetric = "measureAndLayoutSliceCount"
internal const val MeasureAndLayoutMaxMetric = "measureAndLayoutMaxMs"
private const val MinimumExactFrameTimelineApi = 31
private const val MinimumUiPipelineSliceSamples = 3
private const val NanosecondsPerMillisecond = 1_000_000.0
