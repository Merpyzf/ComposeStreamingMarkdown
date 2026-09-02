package com.zhijian.composestreamingmarkdown.benchmark

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Choreographer
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.abs
import kotlin.math.ceil

internal const val BenchmarkRefreshModeExtra = "benchmarkRefreshMode"

internal enum class BenchmarkRefreshMode(
    val wireName: String,
    val targetRefreshRateHz: Float?,
) {
    Automatic("automatic", null),
    Fixed60("fixed60", 60f),
    Fixed120("fixed120", 120f),
    ;

    companion object {
        fun fromWireName(value: String?): BenchmarkRefreshMode =
            entries.firstOrNull { it.wireName == value } ?: Automatic
    }
}

/** Benchmark-only display qualification. It never changes the library's production API. */
internal fun ComponentActivity.configureBenchmarkRefreshRate(
    mode: BenchmarkRefreshMode,
): BenchmarkRefreshRateMonitor {
    val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    val primaryDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
    val targetRefreshRate = mode.targetRefreshRateHz
    var requestedDisplayModeId = 0
    var requestedDisplayModeRefreshRateHz = 0f
    var requestedDisplayModeMatched = mode == BenchmarkRefreshMode.Automatic
    if (primaryDisplay != null && targetRefreshRate != null) {
        val currentMode = primaryDisplay.mode
        val preferredMode = primaryDisplay.supportedModes
            .asSequence()
            .filter {
                it.physicalWidth == currentMode.physicalWidth &&
                    it.physicalHeight == currentMode.physicalHeight
            }
            .minByOrNull { abs(it.refreshRate - targetRefreshRate) }
        if (preferredMode != null) {
            requestedDisplayModeId = preferredMode.modeId
            requestedDisplayModeRefreshRateHz = preferredMode.refreshRate
            requestedDisplayModeMatched =
                abs(preferredMode.refreshRate - targetRefreshRate) <= RequestedModeToleranceHz
        }
        if (preferredMode != null && requestedDisplayModeMatched) {
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = preferredMode.modeId
            }
        }
        if (Build.VERSION.SDK_INT >= 35 && requestedDisplayModeMatched) {
            window.decorView.requestedFrameRate = targetRefreshRate
        }
    }
    val monitor = BenchmarkRefreshRateMonitor(
        displayManager = displayManager,
        mode = mode,
        requestedDisplayModeId = requestedDisplayModeId,
        requestedDisplayModeRefreshRateHz = requestedDisplayModeRefreshRateHz,
        requestedDisplayModeMatched = requestedDisplayModeMatched,
    )
    lifecycle.addObserver(
        object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                monitor.close()
                owner.lifecycle.removeObserver(this)
            }
        },
    )
    return monitor
}

internal data class BenchmarkRefreshRateSnapshot(
    val requestedMode: String,
    val requestedRefreshRateHz: Float?,
    val requestedDisplayModeId: Int,
    val requestedDisplayModeRefreshRateHz: Float,
    val requestedDisplayModeMatched: Boolean,
    val measuredRefreshRateMatchedRequestedMode: Boolean,
    val supportedMaximumRefreshRateHz: Float,
    val activeRefreshRateMinimumHz: Float,
    val activeRefreshRateMaximumHz: Float,
    val activeRefreshRateLastHz: Float,
    val activeRefreshRateSwitchCount: Int,
    val highRefreshFrameFraction: Double,
    val frameIntervalP50Millis: Double,
    val frameIntervalP95Millis: Double,
    val frameIntervalP99Millis: Double,
    val recordedFrameCount: Int,
    val virtualDisplayCount: Int,
    val maximumVirtualDisplayCount: Int,
) {
    fun appendJsonFields(builder: StringBuilder) {
        builder.append("\"requestedRefreshMode\":\"").append(requestedMode).append("\",")
        builder.append("\"requestedRefreshRateHz\":")
            .append(requestedRefreshRateHz ?: 0f).append(',')
        builder.append("\"requestedDisplayModeId\":").append(requestedDisplayModeId).append(',')
        builder.append("\"requestedDisplayModeRefreshRateHz\":")
            .append(requestedDisplayModeRefreshRateHz).append(',')
        builder.append("\"requestedDisplayModeMatched\":")
            .append(requestedDisplayModeMatched).append(',')
        builder.append("\"measuredRefreshRateMatchedRequestedMode\":")
            .append(measuredRefreshRateMatchedRequestedMode).append(',')
        builder.append("\"supportedMaximumRefreshRateHz\":")
            .append(supportedMaximumRefreshRateHz).append(',')
        builder.append("\"activeRefreshRateMinimumHz\":")
            .append(activeRefreshRateMinimumHz).append(',')
        builder.append("\"activeRefreshRateMaximumHz\":")
            .append(activeRefreshRateMaximumHz).append(',')
        builder.append("\"activeRefreshRateLastHz\":")
            .append(activeRefreshRateLastHz).append(',')
        builder.append("\"activeRefreshRateSwitchCount\":")
            .append(activeRefreshRateSwitchCount).append(',')
        builder.append("\"highRefreshFrameFraction\":")
            .append(highRefreshFrameFraction).append(',')
        builder.append("\"frameIntervalP50Millis\":")
            .append(frameIntervalP50Millis).append(',')
        builder.append("\"frameIntervalP95Millis\":")
            .append(frameIntervalP95Millis).append(',')
        builder.append("\"frameIntervalP99Millis\":")
            .append(frameIntervalP99Millis).append(',')
        builder.append("\"recordedRefreshFrameCount\":")
            .append(recordedFrameCount).append(',')
        builder.append("\"virtualDisplayCount\":").append(virtualDisplayCount).append(',')
        builder.append("\"maximumVirtualDisplayCount\":")
            .append(maximumVirtualDisplayCount).append(',')
    }
}

/** Main-thread recorder with bounded primitive storage and no per-frame allocation. */
internal class BenchmarkRefreshRateMonitor(
    private val displayManager: DisplayManager,
    private val mode: BenchmarkRefreshMode,
    private val requestedDisplayModeId: Int,
    private val requestedDisplayModeRefreshRateHz: Float,
    private val requestedDisplayModeMatched: Boolean,
) : AutoCloseable {
    private val frameIntervalsNanos = LongArray(MaxFrameSamples)
    private var frameIntervalCount = 0
    private var lastFrameNanos = UnsetNanos
    private var isRecording = false
    private var activeRefreshMinimumHz = Float.POSITIVE_INFINITY
    private var activeRefreshMaximumHz = 0f
    private var activeRefreshLastHz = 0f
    private var activeRefreshSwitchCount = 0
    private var highRefreshFrameCount = 0
    private var recordedFrameCount = 0
    private var maximumVirtualDisplayCount = 0
    private var isClosed = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (isRecording) recordVirtualDisplayCount()
        }

        override fun onDisplayRemoved(displayId: Int) {
            if (isRecording) recordVirtualDisplayCount()
        }

        override fun onDisplayChanged(displayId: Int) {
            if (!isRecording) return
            recordVirtualDisplayCount()
            if (displayId == Display.DEFAULT_DISPLAY) recordActiveRefreshRate()
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isRecording) return
            if (lastFrameNanos != UnsetNanos && frameIntervalCount < frameIntervalsNanos.size) {
                frameIntervalsNanos[frameIntervalCount++] =
                    (frameTimeNanos - lastFrameNanos).coerceAtLeast(0L)
            }
            lastFrameNanos = frameTimeNanos
            recordVirtualDisplayCount()
            recordActiveRefreshRate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        displayManager.registerDisplayListener(displayListener, null)
    }

    fun start() {
        if (isRecording) return
        frameIntervalCount = 0
        lastFrameNanos = UnsetNanos
        activeRefreshMinimumHz = Float.POSITIVE_INFINITY
        activeRefreshMaximumHz = 0f
        activeRefreshLastHz = 0f
        activeRefreshSwitchCount = 0
        highRefreshFrameCount = 0
        recordedFrameCount = 0
        maximumVirtualDisplayCount = 0
        isRecording = true
        recordVirtualDisplayCount()
        recordActiveRefreshRate()
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun stopAndSnapshot(): BenchmarkRefreshRateSnapshot {
        if (isRecording) {
            isRecording = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        val primaryDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val supportedMaximum = primaryDisplay?.supportedModes
            ?.maxOfOrNull { it.refreshRate }
            ?: 0f
        val minimum = if (activeRefreshMinimumHz.isFinite()) activeRefreshMinimumHz else 0f
        val currentVirtualDisplayCount = currentVirtualDisplayCount()
        maximumVirtualDisplayCount = maxOf(maximumVirtualDisplayCount, currentVirtualDisplayCount)
        val measuredModeMatched = mode.targetRefreshRateHz?.let { target ->
            requestedDisplayModeMatched &&
                activeRefreshSwitchCount == 0 &&
                abs(minimum - target) <= RequestedModeToleranceHz &&
                abs(activeRefreshMaximumHz - target) <= RequestedModeToleranceHz &&
                abs(activeRefreshLastHz - target) <= RequestedModeToleranceHz
        } ?: true
        return BenchmarkRefreshRateSnapshot(
            requestedMode = mode.wireName,
            requestedRefreshRateHz = mode.targetRefreshRateHz,
            requestedDisplayModeId = requestedDisplayModeId,
            requestedDisplayModeRefreshRateHz = requestedDisplayModeRefreshRateHz,
            requestedDisplayModeMatched = requestedDisplayModeMatched,
            measuredRefreshRateMatchedRequestedMode = measuredModeMatched,
            supportedMaximumRefreshRateHz = supportedMaximum,
            activeRefreshRateMinimumHz = minimum,
            activeRefreshRateMaximumHz = activeRefreshMaximumHz,
            activeRefreshRateLastHz = activeRefreshLastHz,
            activeRefreshRateSwitchCount = activeRefreshSwitchCount,
            highRefreshFrameFraction = if (recordedFrameCount == 0) {
                0.0
            } else {
                highRefreshFrameCount.toDouble() / recordedFrameCount
            },
            frameIntervalP50Millis = percentileMillis(0.50),
            frameIntervalP95Millis = percentileMillis(0.95),
            frameIntervalP99Millis = percentileMillis(0.99),
            recordedFrameCount = recordedFrameCount,
            virtualDisplayCount = currentVirtualDisplayCount,
            maximumVirtualDisplayCount = maximumVirtualDisplayCount,
        )
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        if (isRecording) {
            isRecording = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        displayManager.unregisterDisplayListener(displayListener)
    }

    private fun recordActiveRefreshRate() {
        val refreshRate = displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.refreshRate ?: 0f
        if (refreshRate <= 0f) return
        if (activeRefreshLastHz > 0f && abs(activeRefreshLastHz - refreshRate) > RefreshToleranceHz) {
            activeRefreshSwitchCount += 1
        }
        activeRefreshLastHz = refreshRate
        activeRefreshMinimumHz = minOf(activeRefreshMinimumHz, refreshRate)
        activeRefreshMaximumHz = maxOf(activeRefreshMaximumHz, refreshRate)
        recordedFrameCount += 1
        if (refreshRate >= MinimumHighRefreshRateHz) highRefreshFrameCount += 1
    }

    private fun recordVirtualDisplayCount() {
        maximumVirtualDisplayCount = maxOf(
            maximumVirtualDisplayCount,
            currentVirtualDisplayCount(),
        )
    }

    private fun currentVirtualDisplayCount(): Int = displayManager.displays.count {
        // Display type is not part of the public SDK. Treat every secondary display as virtual so
        // qualification remains fail-closed instead of missing a mirroring/recording surface.
        it.displayId != Display.DEFAULT_DISPLAY
    }

    private fun percentileMillis(percentile: Double): Double {
        if (frameIntervalCount == 0) return 0.0
        val values = frameIntervalsNanos.copyOf(frameIntervalCount)
        values.sort()
        val index = ceil((values.size - 1) * percentile).toInt().coerceIn(0, values.lastIndex)
        return values[index] / NanosPerMillisecond
    }

    private companion object {
        const val MaxFrameSamples = 16_384
        const val UnsetNanos = Long.MIN_VALUE
        const val RefreshToleranceHz = 0.5f
        const val MinimumHighRefreshRateHz = 118f
        const val NanosPerMillisecond = 1_000_000.0
    }
}

private const val RequestedModeToleranceHz = 1f
