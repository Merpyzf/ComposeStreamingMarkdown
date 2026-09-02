package com.zhijian.composestreamingmarkdown.benchmark

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.zhijian.composestreamingmarkdown.compose.FollowMotionTelemetry
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowController
import com.zhijian.composestreamingmarkdown.compose.StreamingFollowEffect
import com.zhijian.composestreamingmarkdown.compose.rememberScrollViewportAdapter
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Isolates follow motion from parsing, text layout and text reveal costs. */
class MotionBenchmarkActivity : ComponentActivity() {
    private lateinit var refreshRateMonitor: BenchmarkRefreshRateMonitor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val config = MotionBenchmarkConfig.from(intent.extras)
        refreshRateMonitor = configureBenchmarkRefreshRate(config.refreshMode)
        setContent {
            ComposeStreamingMarkdownTheme {
                MotionBenchmarkScreen(
                    config = config,
                    refreshRateMonitor = refreshRateMonitor,
                    writeResult = { json ->
                        File(requireNotNull(getExternalFilesDir(null)), ResultFileName).writeText(json)
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        if (::refreshRateMonitor.isInitialized) refreshRateMonitor.close()
        super.onDestroy()
    }
}

@Composable
private fun MotionBenchmarkScreen(
    config: MotionBenchmarkConfig,
    refreshRateMonitor: BenchmarkRefreshRateMonitor,
    writeResult: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val viewport = rememberScrollViewportAdapter(scrollState)
    val controller = remember { StreamingFollowController() }
    val telemetry = remember { FollowMotionTelemetry() }

    var isReady by remember { mutableStateOf(false) }
    var assistantHeightDp by remember { mutableIntStateOf(InitialAssistantHeightDp) }
    var geometryVersion by remember { mutableLongStateOf(0L) }
    var peakManagedHeapBytes by remember { mutableLongStateOf(usedMotionHeapBytes()) }
    var resultText by remember { mutableStateOf("") }
    val runStarted = remember { AtomicBoolean(false) }
    val resultPublished = remember { AtomicBoolean(false) }
    val trajectoryRecorder = remember(config.trajectoryCheckpointsMillis) {
        MotionTrajectoryRecorder(config.trajectoryCheckpointsMillis)
    }

    StreamingFollowEffect(
        controller = controller,
        viewport = viewport,
        telemetry = telemetry,
    )

    fun publishResult() {
        if (!resultPublished.compareAndSet(false, true)) return
        val metrics = telemetry.snapshot()
        val geometry = viewport.snapshot()
        val refreshRate = refreshRateMonitor.stopAndSnapshot()
        val trajectory = trajectoryRecorder.snapshot(scrollState.value.toFloat())
        val json = buildString {
            append('{')
            append("\"scenario\":\"").append(config.name).append("\",")
            append("\"motionOnly\":true,")
            append("\"cadenceMillis\":").append(config.intervalMillis).append(',')
            append("\"updateCount\":").append(config.updateCount).append(',')
            append("\"growthDpPerUpdate\":").append(config.growthDpPerUpdate).append(',')
            append("\"motionRuns\":").append(metrics.motionRuns).append(',')
            append("\"retargetCount\":").append(metrics.retargetCount).append(',')
            append("\"maxActiveSegments\":").append(metrics.maxActiveSegments).append(',')
            append("\"maxSingleFrameScrollPx\":")
                .append(metrics.maxSingleFrameScrollPx).append(',')
            append("\"maxVelocityViewportsPerSecond\":")
                .append(metrics.maxVelocityViewportsPerSecond).append(',')
            append("\"maxAccelerationViewportsPerSecondSquared\":")
                .append(metrics.maxAccelerationViewportsPerSecondSquared).append(',')
            append("\"settleLatencyP95Millis\":")
                .append(metrics.settleLatencyP95Millis).append(',')
            append("\"inexactDistanceFrames\":")
                .append(metrics.inexactDistanceFrames).append(',')
            append("\"finalDistanceToEndPx\":").append(geometry.distanceToEndPx).append(',')
            append("\"finalDistanceExact\":").append(geometry.isDistanceExact).append(',')
            append("\"peakManagedHeapBytes\":").append(peakManagedHeapBytes).append(',')
            refreshRate.appendJsonFields(this)
            trajectory.appendJsonFields(this)
            append("\"qualificationSchemaVersion\":2")
            append('}')
        }
        writeResult(json)
        resultText = "RESULT ${config.name}"
    }

    LaunchedEffect(viewport) {
        withFrameNanos { }
        withFrameNanos { }
        viewport.snapToEnd(MutatePriority.Default)
        // Keep class loading and the first scroll mutation outside the measured region. Cold
        // surface startup is measured independently; this screen measures steady follow motion.
        assistantHeightDp += MotionPrewarmGrowthDp
        withFrameNanos { }
        withFrameNanos { }
        geometryVersion += 1
        controller.onContentGeometryChanged(geometryVersion)
        delay(MotionPrewarmDurationMillis)
        viewport.snapToEnd(MutatePriority.Default)
        withFrameNanos { }
        telemetry.reset()
        isReady = true
    }

    LaunchedEffect(viewport, trajectoryRecorder) {
        while (!resultPublished.get()) {
            val frameNanos = withFrameNanos { it }
            if (runStarted.get()) {
                trajectoryRecorder.onFrame(
                    frameNanos = frameNanos,
                    scrollPositionPx = scrollState.value.toFloat(),
                )
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Motion-only benchmark · ${config.name}")
                Text(
                    "${config.updateCount} × ${config.growthDpPerUpdate}dp · ${config.intervalMillis}ms",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = if (isReady) MotionStartButtonText else MotionPreparingText,
                    modifier = Modifier
                        // Macrobenchmark starts this surface through accessibility. A Material
                        // Button would include its first ripple/shader initialization in the
                        // motion-only trace, which measures the trigger rather than follow motion.
                        .clickable(
                            enabled = isReady,
                            interactionSource = null,
                            indication = null,
                        ) {
                            if (!runStarted.compareAndSet(false, true)) return@clickable
                            telemetry.reset()
                            trajectoryRecorder.arm(scrollState.value.toFloat())
                            refreshRateMonitor.start()
                            scope.launch {
                                config.forEachUpdate {
                                    assistantHeightDp += config.growthDpPerUpdate
                                    peakManagedHeapBytes = maxOf(
                                        peakManagedHeapBytes,
                                        usedMotionHeapBytes(),
                                    )
                                }
                                controller.onGenerationComplete()
                                val deadline =
                                    SystemClock.elapsedRealtime() + MotionSettleTimeoutMillis
                                var quietPolls = 0
                                while (SystemClock.elapsedRealtime() < deadline) {
                                    val distance = viewport.snapshot().distanceToEndPx
                                    quietPolls = if (distance <= MotionDistanceEpsilonPx) {
                                        quietPolls + 1
                                    } else {
                                        0
                                    }
                                    if (quietPolls >= RequiredQuietPolls) break
                                    delay(MotionSettlePollMillis)
                                }
                                publishResult()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    color = if (isReady) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (resultText.isNotEmpty()) Text(resultText)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(8) { index ->
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height((52 + index * 7).dp)
                        .background(if (index % 2 == 0) Color.LightGray else Color.White),
                )
            }
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(assistantHeightDp.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .onSizeChanged {
                        if (runStarted.get() && !resultPublished.get()) {
                            geometryVersion += 1
                            controller.onContentGeometryChanged(geometryVersion)
                        }
                    },
            )
        }
    }
}

private data class MotionBenchmarkConfig(
    val name: String,
    val intervalMillis: Int,
    val updateCount: Int,
    val growthDpPerUpdate: Int,
    val refreshMode: BenchmarkRefreshMode,
    val updateOffsetsMillis: IntArray,
    val trajectoryCheckpointsMillis: IntArray,
) {
    init {
        require(intervalMillis >= 0)
        require(updateCount > 0)
        require(growthDpPerUpdate > 0)
        require(updateOffsetsMillis.isEmpty() || updateOffsetsMillis.size == updateCount)
        require((1 until updateOffsetsMillis.size).all { index ->
            updateOffsetsMillis[index] >= updateOffsetsMillis[index - 1]
        })
        require((1 until trajectoryCheckpointsMillis.size).all { index ->
            trajectoryCheckpointsMillis[index] >= trajectoryCheckpointsMillis[index - 1]
        })
    }

    suspend fun forEachUpdate(block: () -> Unit) {
        if (updateOffsetsMillis.isEmpty()) {
            repeat(updateCount) {
                block()
                delay(intervalMillis.toLong())
            }
            return
        }
        var previousOffsetMillis = 0
        updateOffsetsMillis.forEach { offsetMillis ->
            delay((offsetMillis - previousOffsetMillis).toLong())
            block()
            previousOffsetMillis = offsetMillis
        }
    }

    companion object {
        fun from(bundle: Bundle?): MotionBenchmarkConfig = MotionBenchmarkConfig(
            name = bundle?.getString(MotionExtraScenario) ?: "motion-default",
            intervalMillis = bundle?.getInt(MotionExtraIntervalMillis, 64) ?: 64,
            updateCount = bundle?.getInt(MotionExtraUpdateCount, 80) ?: 80,
            growthDpPerUpdate = bundle?.getInt(MotionExtraGrowthDp, 4) ?: 4,
            refreshMode = BenchmarkRefreshMode.fromWireName(
                bundle?.getString(BenchmarkRefreshModeExtra),
            ),
            updateOffsetsMillis = bundle?.getString(MotionExtraUpdateOffsetsMillisCsv)
                .toIntCsv(),
            trajectoryCheckpointsMillis = bundle
                ?.getString(MotionExtraTrajectoryCheckpointsMillisCsv)
                .toIntCsv(),
        )
    }
}

private fun String?.toIntCsv(): IntArray =
    this
        ?.split(',')
        ?.mapNotNull(String::toIntOrNull)
        ?.toIntArray()
        ?: IntArray(0)

private data class MotionTrajectorySnapshot(
    val checkpointsMillis: IntArray,
    val positionsPx: FloatArray,
    val normalizedPositions: FloatArray,
    val finalTravelPx: Float,
    val maxReversePx: Float,
    val maxOvershootPx: Float,
) {
    fun appendJsonFields(builder: StringBuilder) {
        builder.append("\"trajectoryCheckpointsMillis\":[")
        checkpointsMillis.forEachIndexed { index, value ->
            if (index > 0) builder.append(',')
            builder.append(value)
        }
        builder.append("],\"trajectoryPositionsPx\":[")
        positionsPx.forEachIndexed { index, value ->
            if (index > 0) builder.append(',')
            builder.append(value)
        }
        builder.append("],\"trajectoryNormalizedPositions\":[")
        normalizedPositions.forEachIndexed { index, value ->
            if (index > 0) builder.append(',')
            builder.append(value)
        }
        builder.append("],\"trajectoryFinalTravelPx\":").append(finalTravelPx).append(',')
        builder.append("\"trajectoryMaxReversePx\":").append(maxReversePx).append(',')
        builder.append("\"trajectoryMaxOvershootPx\":").append(maxOvershootPx).append(',')
    }
}

private class MotionTrajectoryRecorder(
    private val checkpointsMillis: IntArray,
) {
    private val positionsPx = FloatArray(checkpointsMillis.size) { Float.NaN }
    private var baseScrollPositionPx = 0f
    private var startFrameNanos = UnsetNanos
    private var previousFrameNanos = UnsetNanos
    private var previousPositionPx = 0f
    private var maximumPositionPx = 0f
    private var maximumReversePx = 0f
    private var isArmed = false

    fun arm(scrollPositionPx: Float) {
        positionsPx.fill(Float.NaN)
        baseScrollPositionPx = scrollPositionPx
        startFrameNanos = UnsetNanos
        previousFrameNanos = UnsetNanos
        previousPositionPx = 0f
        maximumPositionPx = 0f
        maximumReversePx = 0f
        isArmed = checkpointsMillis.isNotEmpty()
    }

    fun onFrame(
        frameNanos: Long,
        scrollPositionPx: Float,
    ) {
        if (!isArmed) return
        val positionPx = (scrollPositionPx - baseScrollPositionPx).coerceAtLeast(0f)
        if (startFrameNanos == UnsetNanos) {
            // Geometry is committed one or two vsyncs before the follow executor consumes its
            // first pixel. Segment generation happens on the frame immediately before that first
            // displacement becomes observable, so use that preceding vsync as the motion origin.
            if (positionPx <= 0f) {
                previousFrameNanos = frameNanos
                return
            }
            startFrameNanos = previousFrameNanos.takeUnless { it == UnsetNanos } ?: frameNanos
            if (checkpointsMillis.firstOrNull() == 0) positionsPx[0] = 0f
        }
        val elapsedMillis = ((frameNanos - startFrameNanos).coerceAtLeast(0L) / 1_000_000L)
        checkpointsMillis.forEachIndexed { index, checkpointMillis ->
            if (positionsPx[index].isNaN() && elapsedMillis >= checkpointMillis) {
                positionsPx[index] = positionPx
            }
        }
        maximumReversePx = maxOf(maximumReversePx, previousPositionPx - positionPx)
        maximumPositionPx = maxOf(maximumPositionPx, positionPx)
        previousPositionPx = positionPx
        previousFrameNanos = frameNanos
    }

    fun snapshot(finalScrollPositionPx: Float): MotionTrajectorySnapshot {
        val finalTravelPx = (finalScrollPositionPx - baseScrollPositionPx).coerceAtLeast(0f)
        val resolvedPositions = FloatArray(positionsPx.size) { index ->
            positionsPx[index].takeUnless(Float::isNaN) ?: previousPositionPx
        }
        val normalized = FloatArray(resolvedPositions.size) { index ->
            if (finalTravelPx <= 0f) 0f else resolvedPositions[index] / finalTravelPx
        }
        return MotionTrajectorySnapshot(
            checkpointsMillis = checkpointsMillis.copyOf(),
            positionsPx = resolvedPositions,
            normalizedPositions = normalized,
            finalTravelPx = finalTravelPx,
            maxReversePx = maximumReversePx,
            maxOvershootPx = (maximumPositionPx - finalTravelPx).coerceAtLeast(0f),
        )
    }

    private companion object {
        const val UnsetNanos = Long.MIN_VALUE
    }
}

private fun usedMotionHeapBytes(): Long = Runtime.getRuntime().run { totalMemory() - freeMemory() }

private const val InitialAssistantHeightDp = 1_000
private const val MotionPrewarmGrowthDp = 4
private const val MotionPrewarmDurationMillis = 240L
private const val MotionStartButtonText = "Start motion benchmark"
private const val MotionPreparingText = "Preparing motion benchmark"
private const val ResultFileName = "benchmark-result.json"
private const val MotionExtraScenario = "scenario"
private const val MotionExtraIntervalMillis = "intervalMillis"
private const val MotionExtraUpdateCount = "updateCount"
private const val MotionExtraGrowthDp = "growthDpPerUpdate"
private const val MotionExtraUpdateOffsetsMillisCsv = "updateOffsetsMillisCsv"
private const val MotionExtraTrajectoryCheckpointsMillisCsv = "trajectoryCheckpointsMillisCsv"
private const val MotionSettleTimeoutMillis = 5_000L
private const val MotionSettlePollMillis = 16L
private const val MotionDistanceEpsilonPx = 0.5f
private const val RequiredQuietPolls = 3
