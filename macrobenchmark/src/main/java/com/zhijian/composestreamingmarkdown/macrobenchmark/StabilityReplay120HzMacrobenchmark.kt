package com.zhijian.composestreamingmarkdown.macrobenchmark

import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Fixed, offline 30-case Android replay slice for the high-refresh secondary gate. */
@OptIn(ExperimentalMacrobenchmarkApi::class, ExperimentalMetricApi::class)
@LargeTest
@RunWith(Parameterized::class)
class StabilityReplay120HzMacrobenchmark(
    private val scenario: ReplayScenario,
) {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    private val instrumentationArguments
        get() = InstrumentationRegistry.getArguments()
    private val formalRefreshMode: FormalBenchmarkRefreshMode
        get() = FormalBenchmarkRefreshMode.requireFormal(
            instrumentationArguments.getString(RefreshModeArgument),
        )
    private val refreshMode: String
        get() = formalRefreshMode.wireName
    private val compilationMode: CompilationMode
        get() = if (
            instrumentationArguments.getString(PrecompiledArgument)?.toBooleanStrictOrNull() == true
        ) {
            CompilationMode.Ignore()
        } else {
            CompilationMode.Full()
        }

    @Test
    fun replay() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = scenario.intent(refreshMode)
        benchmarkRule.measureRepeated(
            packageName = TargetPackage,
            metrics = formalFrameAndMemoryMetrics(),
            compilationMode = compilationMode,
            iterations = 1,
            setupBlock = {
                killProcess()
                device.executeShellCommand(
                    "rm -f /sdcard/Android/data/$TargetPackage/files/stability-result.json",
                )
            },
        ) {
            startActivityAndWait(intent)
            val expectedStatus = if (scenario.expectedPhase == "Failed") {
                "STABILITY Failed"
            } else {
                "STABILITY Done"
            }
            assertTrue(
                "Replay ${scenario.label} did not terminate",
                device.wait(Until.hasObject(By.text(expectedStatus)), scenario.timeoutMillis),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TargetPackage/files/stability-result.json",
            )
            val json = JSONObject(result)
            assertEquals(scenario.caseId, json.getString("caseId"))
            assertEquals(scenario.expectedPhase, json.getString("phase"))
            assertTrue(
                "Parser queue escaped latest-only bound: $result",
                json.getInt("maximumWaitingRequests") <= 1,
            )
            assertTrue(
                "Replay stopped responding for more than 250ms: $result",
                json.getDouble("maximumFrameIntervalMs") <= 250.0,
            )
            if (scenario.requireNoActiveResources) {
                assertEquals(0, json.getInt("resourceActiveRequests"))
            }
            assertFormalRefreshQualification(json, formalRefreshMode)
            println("CSM_120HZ_STABILITY_RESULT label=${scenario.label} result=$result")
        }
    }

    data class ReplayScenario(
        val label: String,
        val caseId: String,
        val transport: String,
        val chunkSize: Int,
        val cadenceMillis: Int,
        val finalization: String = "complete",
        val lifecycle: String = "none",
        val resourceMode: String = "success",
        val expectedPhase: String = "Completed",
        val requireNoActiveResources: Boolean = false,
        val timeoutMillis: Long = 60_000L,
    ) {
        fun intent(refreshMode: String) = Intent().apply {
            component = ComponentName(TargetPackage, StabilityReplayActivity)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("case_id", caseId)
            putExtra("transport", transport)
            putExtra("chunk_size", chunkSize)
            putExtra("cadence_ms", cadenceMillis)
            putExtra("finalization", finalization)
            putExtra("lifecycle", lifecycle)
            putExtra("resource_mode", resourceMode)
            putExtra(BenchmarkRefreshModeExtra, refreshMode)
        }

        override fun toString(): String = label
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{index}-{0}")
        fun parameters(): List<Array<ReplayScenario>> = highRiskScenarios().map { arrayOf(it) }

        private fun highRiskScenarios(): List<ReplayScenario> {
            val chunkSizes = intArrayOf(1, 3, 16, 48)
            val cadences = intArrayOf(0, 8, 20, 64, 200)
            val resourceModes = arrayOf("success", "failure", "timeout", "stale")
            val baseline = (1..20).map { index ->
                ReplayScenario(
                    label = "seed-${index.toString().padStart(2, '0')}",
                    caseId = "bootstrap-${index.toString().padStart(2, '0')}-" + CaseSuffixes[index - 1],
                    transport = "append",
                    chunkSize = chunkSizes[(index - 1) % chunkSizes.size],
                    cadenceMillis = cadences[(index - 1) % cadences.size],
                    resourceMode = resourceModes[(index - 1) % resourceModes.size],
                )
            }
            return baseline + listOf(
                ReplayScenario("variant-fence-snapshot", "bootstrap-02-fence-ambiguity", "prefix-snapshot", 1, 8, resourceMode = "stale"),
                ReplayScenario("variant-loose-list-replace", "bootstrap-03-loose-list", "non-prefix-replace", 3, 20),
                ReplayScenario("variant-table-cancel", "bootstrap-04-table-escaped", "append", 16, 64, finalization = "cancel", resourceMode = "failure", expectedPhase = "Cancelled"),
                ReplayScenario("variant-unicode-reset", "bootstrap-05-unicode", "prefix-snapshot", 48, 0, finalization = "reset", expectedPhase = "Idle", requireNoActiveResources = true),
                ReplayScenario("variant-math-complete-reset", "bootstrap-08-math", "append", 3, 8, finalization = "complete-then-reset", resourceMode = "stale", expectedPhase = "Idle", requireNoActiveResources = true),
                ReplayScenario("variant-images-complete-reset", "bootstrap-09-images-links", "append", 16, 20, finalization = "complete-then-reset", resourceMode = "stale", expectedPhase = "Idle", requireNoActiveResources = true),
                ReplayScenario("variant-nested-cancel-mid", "bootstrap-10-cross-nested", "append", 1, 0, lifecycle = "cancel-mid-stream", resourceMode = "timeout", expectedPhase = "Cancelled"),
                ReplayScenario("variant-quote-reset-mid", "bootstrap-15-deep-quote", "prefix-snapshot", 3, 64, lifecycle = "reset-mid-stream"),
                ReplayScenario("variant-unclosed-paused", "bootstrap-18-unclosed", "non-prefix-replace", 16, 200, lifecycle = "pause-for-reading", resourceMode = "failure"),
                ReplayScenario("variant-tail-session-switch", "bootstrap-20-structure-tail", "prefix-snapshot", 48, 8, lifecycle = "session-switch-mid-stream", resourceMode = "stale"),
            )
        }

        private const val TargetPackage = "com.zhijian.composestreamingmarkdown"
        private const val StabilityReplayActivity =
            "com.zhijian.composestreamingmarkdown.benchmark.StabilityReplayActivity"
        private const val BenchmarkRefreshModeExtra = "benchmarkRefreshMode"
        private const val RefreshModeArgument = "csm.refreshMode"
        private const val PrecompiledArgument = "csm.precompiled"
        private val CaseSuffixes = arrayOf(
            "core-commonmark",
            "fence-ambiguity",
            "loose-list",
            "table-escaped",
            "unicode",
            "rtl",
            "dense-inline",
            "math",
            "images-links",
            "cross-nested",
            "setext-reference-html",
            "breaks",
            "task-lists",
            "long-word",
            "deep-quote",
            "tilde-fence",
            "malformed-table",
            "unclosed",
            "emoji-combining",
            "structure-tail",
        )
    }
}
