package com.zhijian.composestreamingmarkdown.macrobenchmark

import kotlin.math.abs
import org.json.JSONObject

internal enum class FormalBenchmarkRefreshMode(
    val wireName: String,
    val targetRefreshRateHz: Double,
    val activeRefreshRangeHz: ClosedFloatingPointRange<Double>,
) {
    Fixed60(
        wireName = "fixed60",
        targetRefreshRateHz = 60.0,
        activeRefreshRangeHz = 59.0..61.0,
    ),
    Fixed120(
        wireName = "fixed120",
        targetRefreshRateHz = 120.0,
        activeRefreshRangeHz = 118.0..122.0,
    ),
    ;

    companion object {
        fun requireFormal(value: String?): FormalBenchmarkRefreshMode {
            require(value != null && value != AutomaticWireName) {
                "Formal benchmark evidence requires an explicit csm.refreshMode=fixed60|fixed120; " +
                    "automatic is exploratory only."
            }
            return entries.firstOrNull { it.wireName == value }
                ?: throw IllegalArgumentException(
                    "Unsupported csm.refreshMode=$value; expected fixed60 or fixed120.",
                )
        }
    }
}

internal fun assertFormalRefreshQualification(
    result: String,
    expectedMode: FormalBenchmarkRefreshMode,
) {
    assertFormalRefreshQualification(JSONObject(result), expectedMode)
}

internal fun assertFormalRefreshQualification(
    json: JSONObject,
    expectedMode: FormalBenchmarkRefreshMode,
) {
    fun requireEvidence(condition: Boolean, message: String) {
        check(condition) { "$message: $json" }
    }

    requireEvidence(
        json.getInt("qualificationSchemaVersion") >= MinimumQualificationSchemaVersion,
        "Refresh qualification schema is stale",
    )
    requireEvidence(
        json.getString("requestedRefreshMode") == expectedMode.wireName,
        "App refresh mode does not match the instrumentation request",
    )
    requireEvidence(
        json.getBoolean("requestedDisplayModeMatched"),
        "No same-resolution physical display mode matched the requested refresh rate",
    )
    requireEvidence(
        abs(
            json.getDouble("requestedDisplayModeRefreshRateHz") -
                expectedMode.targetRefreshRateHz,
        ) <= RequestedModeToleranceHz,
        "Selected physical display mode does not match the requested refresh rate",
    )
    requireEvidence(
        json.getBoolean("measuredRefreshRateMatchedRequestedMode"),
        "Measured refresh rate did not stay on the requested physical mode",
    )
    requireEvidence(
        json.getInt("virtualDisplayCount") == 0 &&
            json.getInt("maximumVirtualDisplayCount") == 0,
        "A virtual display was active during the measurement window",
    )
    requireEvidence(
        json.getInt("recordedRefreshFrameCount") > 0,
        "Refresh-rate telemetry captured no frames",
    )
    requireEvidence(
        json.getInt("activeRefreshRateSwitchCount") == 0,
        "Refresh rate switched during the measurement window",
    )
    requireEvidence(
        json.getDouble("activeRefreshRateMinimumHz") in expectedMode.activeRefreshRangeHz &&
            json.getDouble("activeRefreshRateMaximumHz") in expectedMode.activeRefreshRangeHz &&
            json.getDouble("activeRefreshRateLastHz") in expectedMode.activeRefreshRangeHz,
        "Measured window left ${expectedMode.wireName}",
    )
    // Keep callback cadence in the evidence payload for diagnostics, but do not use it as a
    // formal pass signal. Short/idle scenarios can legitimately have sparse Choreographer
    // callbacks; exact FrameTimeline coverage and raw frameOverrunMs are validated separately.
    json.getDouble("frameIntervalP50Millis")
    if (expectedMode == FormalBenchmarkRefreshMode.Fixed120) {
        requireEvidence(
            json.getDouble("supportedMaximumRefreshRateHz") >= Minimum120Hz,
            "Device does not expose a 120Hz physical mode",
        )
        requireEvidence(
            json.getDouble("highRefreshFrameFraction") >= MinimumHighRefreshFraction,
            "High-refresh frame coverage is below the formal threshold",
        )
    }
}

private const val AutomaticWireName = "automatic"
private const val MinimumQualificationSchemaVersion = 2
private const val RequestedModeToleranceHz = 1.0
private const val Minimum120Hz = 118.0
private const val MinimumHighRefreshFraction = 0.95
