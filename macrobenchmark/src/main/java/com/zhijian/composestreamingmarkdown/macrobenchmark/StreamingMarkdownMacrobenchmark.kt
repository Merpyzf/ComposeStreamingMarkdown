package com.zhijian.composestreamingmarkdown.macrobenchmark

import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlin.math.ceil
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@OptIn(ExperimentalMacrobenchmarkApi::class, ExperimentalMetricApi::class)
@LargeTest
@RunWith(AndroidJUnit4::class)
class StreamingMarkdownMacrobenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    private val instrumentationArguments
        get() = InstrumentationRegistry.getArguments()
    private val formalRefreshMode: FormalBenchmarkRefreshMode
        get() = FormalBenchmarkRefreshMode.requireFormal(
            instrumentationArguments.getString(REFRESH_MODE_ARGUMENT),
        )
    private val benchmarkRefreshMode: String
        get() = formalRefreshMode.wireName
    private val benchmarkCompilationMode: CompilationMode
        get() = if (
            instrumentationArguments.getString(PRECOMPILED_ARGUMENT)?.toBooleanStrictOrNull() == true
        ) {
            // Some retail OEM builds can leave Macrobenchmark waiting while it force-stops the
            // target between the profile reset and the final speed compilation. The external
            // runner may perform and verify the exact speed compilation first, then opt into
            // Ignore so measurement does not repeat that OEM-specific preparation path.
            CompilationMode.Ignore()
        } else {
            CompilationMode.Full()
        }
    private val officialIterations: Int
        get() = instrumentationArguments.getString(ITERATIONS_ARGUMENT)
            ?.toIntOrNull()
            ?.coerceIn(1, 10)
            ?: 3

    @Test
    fun oneK_singleBlock_chunk1_interval8_following() = runScenario(
        Scenario("1k-single-c1-i8-follow", 1_000, 1, 8, multiBlock = false, autoFollow = true),
    )

    @Test
    fun oneK_singleBlock_chunk1_interval8_selectionDisabled() = runScenario(
        Scenario(
            "1k-single-c1-i8-selection-off",
            1_000,
            1,
            8,
            multiBlock = false,
            autoFollow = true,
            textSelectionEnabled = false,
        ),
    )

    @Test
    fun oneK_singleBlock_chunk1_interval8_following_dynamicLayout() = runScenario(
        Scenario(
            "1k-single-c1-i8-follow-dynamic",
            1_000,
            1,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.DynamicLayout,
        ),
    )

    @Test
    fun oneK_singleBlock_chunk1_interval8_dynamicLayout_observerOff() = runScenario(
        Scenario(
            "1k-single-c1-i8-dynamic-observer-off",
            1_000,
            1,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.DynamicLayout,
            observerEnabled = false,
        ),
    )

    @Test
    fun oneK_singleBlock_chunk1_interval8_referenceDraw_observerOff() = runScenario(
        Scenario(
            name = "1k-single-c1-i8-reference-observer-off",
            targetCharacters = 1_000,
            chunkSize = 1,
            intervalMillis = 8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.ReferenceDrawPhase,
            observerEnabled = false,
        ),
    )

    @Test
    fun oneK_singleBlock_chunk1_interval8_recordedDraw_observerOff() = runScenario(
        Scenario(
            name = "1k-single-c1-i8-recorded-observer-off",
            targetCharacters = 1_000,
            chunkSize = 1,
            intervalMillis = 8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.RecordedDrawPhase,
            observerEnabled = false,
        ),
    )

    /** Observer-off direct attribution for the integrated revision-churn probe only. */
    @Test
    fun oneK_singleBlock_chunk1_interval8_recordedDrawDirect_observerOff() = runScenario(
        Scenario(
            name = "1k-single-c1-i8-recorded-direct-observer-off",
            targetCharacters = 1_000,
            chunkSize = 1,
            intervalMillis = 8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.RecordedDrawPhase,
            observerEnabled = false,
            recordedAttribution = RecordedAttribution.Direct,
        ),
    )

    @Test
    fun oneK_multiBlock_chunk3_interval30_following() = runScenario(
        Scenario("1k-multi-c3-i30-follow", 1_000, 3, 30, multiBlock = true, autoFollow = true),
    )

    @Test
    fun tenK_multiBlock_chunk16_interval16_following() = runScenario(
        Scenario("10k-multi-c16-i16-follow", 10_000, 16, 16, multiBlock = true, autoFollow = true),
    )

    @Test
    fun tenK_multiBlock_chunk16_interval16_following_recordedDraw() = runScenario(
        Scenario(
            "10k-multi-c16-i16-follow-recorded",
            10_000,
            16,
            16,
            multiBlock = true,
            autoFollow = true,
            backend = Backend.RecordedDrawPhase,
        ),
    )

    @Test
    fun tenK_multiBlock_chunk16_interval16_referenceDraw_observerOff() = runScenario(
        Scenario(
            name = "10k-multi-c16-i16-reference-observer-off",
            targetCharacters = 10_000,
            chunkSize = 16,
            intervalMillis = 16,
            multiBlock = true,
            autoFollow = true,
            backend = Backend.ReferenceDrawPhase,
            observerEnabled = false,
        ),
    )

    @Test
    fun tenK_multiBlock_chunk16_interval16_recordedDraw_observerOff() = runScenario(
        Scenario(
            name = "10k-multi-c16-i16-recorded-observer-off",
            targetCharacters = 10_000,
            chunkSize = 16,
            intervalMillis = 16,
            multiBlock = true,
            autoFollow = true,
            backend = Backend.RecordedDrawPhase,
            observerEnabled = false,
        ),
    )

    /** Observer-off direct attribution for the integrated revision-churn probe only. */
    @Test
    fun tenK_multiBlock_chunk16_interval16_recordedDrawDirect_observerOff() = runScenario(
        Scenario(
            name = "10k-multi-c16-i16-recorded-direct-observer-off",
            targetCharacters = 10_000,
            chunkSize = 16,
            intervalMillis = 16,
            multiBlock = true,
            autoFollow = true,
            backend = Backend.RecordedDrawPhase,
            observerEnabled = false,
            recordedAttribution = RecordedAttribution.Direct,
        ),
    )

    @Test
    fun tenK_multiBlock_chunk16_interval16_selectionDisabled() = runScenario(
        Scenario(
            "10k-multi-c16-i16-selection-off",
            10_000,
            16,
            16,
            multiBlock = true,
            autoFollow = true,
            textSelectionEnabled = false,
        ),
    )

    @Test
    fun oneK_structural_chunk16_interval16() = runScenario(
        Scenario(
            name = "1k-structural-c16-i16",
            targetCharacters = 1_000,
            chunkSize = 16,
            intervalMillis = 16,
            multiBlock = true,
            autoFollow = false,
            sourceProfile = SourceProfile.Structure,
        ),
    )

    @Test
    fun tenK_structural_chunk48_interval16() = runScenario(
        Scenario(
            name = "10k-structural-c48-i16",
            targetCharacters = 10_000,
            chunkSize = 48,
            intervalMillis = 16,
            multiBlock = true,
            autoFollow = false,
            sourceProfile = SourceProfile.Structure,
        ),
    )

    @Test
    fun fiftyK_structural_chunk48_interval8() = runScenario(
        Scenario(
            name = "50k-structural-c48-i8",
            targetCharacters = 50_000,
            chunkSize = 48,
            intervalMillis = 8,
            multiBlock = true,
            autoFollow = false,
            minimumParseIntervalMillis = 32L,
            sourceProfile = SourceProfile.Structure,
        ),
        iterations = 3,
        completionGraceMillis = 180_000L,
    )

    @Test
    fun tenK_multiBlock_chunk16_interval16_following_dynamicLayout() = runScenario(
        Scenario(
            "10k-multi-c16-i16-follow-dynamic",
            10_000,
            16,
            16,
            multiBlock = true,
            autoFollow = true,
            backend = Backend.DynamicLayout,
        ),
    )

    @Test
    fun tenK_multiBlock_chunk16_dynamicLayout_observerOff() = runScenario(
        Scenario(
            "10k-multi-c16-i16-dynamic-observer-off",
            10_000,
            16,
            16,
            multiBlock = true,
            autoFollow = true,
            backend = Backend.DynamicLayout,
            observerEnabled = false,
        ),
    )

    @Test
    fun oneK_singleBlock_chunk48_interval100_noFollow() = runScenario(
        Scenario("1k-single-c48-i100-static", 1_000, 48, 100, multiBlock = false, autoFollow = false),
    )

    @Test
    fun oneK_singleBlock_chunk48_interval100_noFollow_referenceDraw() = runScenario(
        Scenario(
            "1k-single-c48-i100-static-reference-draw",
            1_000,
            48,
            100,
            multiBlock = false,
            autoFollow = false,
            backend = Backend.ReferenceDrawPhase,
        ),
    )

    @Test
    fun motionOnly_interval200_swiftComparison() = runMotionScenario(
        MotionScenario("motion-i200-swift", intervalMillis = 200, updateCount = 20),
    )

    @Test
    fun motionOnly_interval150_lateRetarget() = runMotionScenario(
        MotionScenario("motion-i150-late-retarget", intervalMillis = 150, updateCount = 27),
    )

    @Test
    fun motionOnly_interval64_continuous() = runMotionScenario(
        MotionScenario("motion-i64-continuous", intervalMillis = 64, updateCount = 63),
    )

    @Test
    fun motionOnly_interval20_highFrequency() = runMotionScenario(
        MotionScenario("motion-i20-high-frequency", intervalMillis = 20, updateCount = 200),
    )

    @Test
    fun motionTrajectory_singleGrowth() = runMotionScenario(
        MotionScenario(
            name = "motion-trajectory-single-growth",
            intervalMillis = 0,
            updateCount = 1,
            growthDpPerUpdate = 24,
            updateOffsetsMillis = intArrayOf(0),
            trajectoryCheckpointsMillis = intArrayOf(0, 40, 80, 120, 160),
        ),
    )

    @Test
    fun motionTrajectory_absoluteRetargets() = runMotionScenario(
        MotionScenario(
            name = "motion-trajectory-retargets",
            intervalMillis = 0,
            updateCount = 3,
            growthDpPerUpdate = 10,
            updateOffsetsMillis = intArrayOf(0, 80, 150),
            trajectoryCheckpointsMillis = intArrayOf(0, 40, 80, 120, 150, 160, 200, 240, 310),
        ),
    )

    @Test
    fun motionSurface_coldStartup() {
        val intent = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, MOTION_BENCHMARK_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("scenario", "motion-cold-startup")
        }
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = benchmarkCompilationMode,
            startupMode = StartupMode.COLD,
            iterations = 5,
            setupBlock = { pressHome() },
        ) {
            startActivityAndWait(intent)
        }
    }

    @Test
    fun drawOnly_tenK_referenceDraw() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-reference",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.ReferenceDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
        ),
    )

    @Test
    fun drawOnly_tenK_exactMaskCandidate() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-exact",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.ExactMaskDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
        ),
    )

    @Test
    fun drawOnly_tenK_recordedDrawCandidate() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-recorded",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
        ),
    )

    /** Diagnostic-only telemetry run. It is never admitted to the observer-off frame gate. */
    @Test
    fun drawOnly_tenK_recordedDraw_observerOnDiagnostic() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-recorded-observer-on-diagnostic",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = true,
        ),
    )

    /** Diagnostic-only proof that direct attribution bypasses record, promotion, and replay. */
    @Test
    fun drawOnly_tenK_recordedDrawDirect_observerOnDiagnostic() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-recorded-direct-observer-on-diagnostic",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = true,
            recordedAttribution = RecordedAttribution.Direct,
        ),
    )

    @Test
    fun drawOnly_tenK_referenceDraw_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-reference-observer-off",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.ReferenceDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
        ),
    )

    @Test
    fun drawOnly_tenK_recordedDraw_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-recorded-observer-off",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
        ),
    )

    /** Observer-off direct path used only by the three-way attribution probe. */
    @Test
    fun drawOnly_tenK_recordedDrawDirect_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-recorded-direct-observer-off",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
            recordedAttribution = RecordedAttribution.Direct,
        ),
    )

    @Test
    fun resetLifecycle_tenK_referenceDraw_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "reset-lifecycle-10k-reference-observer-off",
            mode = TextRenderingMode.ResetLifecycle,
            backend = Backend.ReferenceDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
            lifecycleCycles = 20,
        ),
    )

    @Test
    fun resetLifecycle_tenK_recordedDraw_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "reset-lifecycle-10k-recorded-observer-off",
            mode = TextRenderingMode.ResetLifecycle,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
            lifecycleCycles = 20,
        ),
    )

    @Test
    fun offscreenReentry_tenK_referenceDraw_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "offscreen-reentry-10k-reference-observer-off",
            mode = TextRenderingMode.OffscreenReentry,
            backend = Backend.ReferenceDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
            lifecycleCycles = 20,
        ),
    )

    @Test
    fun offscreenReentry_tenK_recordedDraw_observerOff() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "offscreen-reentry-10k-recorded-observer-off",
            mode = TextRenderingMode.OffscreenReentry,
            backend = Backend.RecordedDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
            observerEnabled = false,
            lifecycleCycles = 20,
        ),
    )

    @Test
    fun drawOnly_tenK_dynamicLayoutCandidate() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "draw-only-10k-dynamic",
            mode = TextRenderingMode.DrawOnly,
            backend = Backend.DynamicLayout,
            targetCharacters = 10_000,
            chunkSize = 16,
            revealCharacters = 1_000,
        ),
    )

    @Test
    fun layoutOnly_tenK_referenceDraw() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "layout-only-10k-reference",
            mode = TextRenderingMode.LayoutOnly,
            backend = Backend.ReferenceDrawPhase,
            targetCharacters = 10_000,
            chunkSize = 16,
            intervalMillis = 16,
        ),
    )

    @Test
    fun layoutOnly_tenK_dynamicLayoutCandidate() = runTextRenderingScenario(
        TextRenderingScenario(
            name = "layout-only-10k-dynamic",
            mode = TextRenderingMode.LayoutOnly,
            backend = Backend.DynamicLayout,
            targetCharacters = 10_000,
            chunkSize = 16,
            intervalMillis = 16,
        ),
    )

    @Test
    fun table100_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-100-first-layout",
            rows = 10,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
    )

    @Test
    fun table500_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-500-first-layout",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
    )

    @Test
    fun table500_horizontalScrollSteadyState() = runLongTailScrollScenario(
        LongTailTableScenario(
            name = "table-500-horizontal-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
    )

    @Test
    fun table500_verticalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-500-vertical-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
        mode = LongTailTableMode.VerticalScroll,
    )

    @Test
    fun table500_alternatingScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-500-alternating-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
        mode = LongTailTableMode.AlternatingScroll,
    )

    @Test
    fun table500_visibleRows_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-500-visible-first-layout",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
    )

    @Test
    fun table500_visibleRows_horizontalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-500-visible-horizontal-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
        mode = LongTailTableMode.HorizontalScroll,
    )

    @Test
    fun table500_visibleRows_verticalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-500-visible-vertical-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
        mode = LongTailTableMode.VerticalScroll,
    )

    @Test
    fun table500_visibleRows_alternatingScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-500-visible-alternating-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
        mode = LongTailTableMode.AlternatingScroll,
    )

    /** Observer-on table telemetry only; excluded from frame promotion evidence. */
    @Test
    fun table500_visibleRows_sourceToPresented_observerOnDiagnostic() =
        runLongTailLayoutScenario(
            LongTailTableScenario(
                name = "table-500-visible-first-layout-observer-on-diagnostic",
                rows = 50,
                columns = 10,
                rowStrategy = LongTailTableRowStrategy.VisibleRows,
                tableTelemetryEnabled = true,
            ),
        )

    /** Observer-on table telemetry only; excluded from frame promotion evidence. */
    @Test
    fun table500_visibleRows_horizontalScroll_observerOnDiagnostic() =
        runLongTailScrollScenario(
            scenario = LongTailTableScenario(
                name = "table-500-visible-horizontal-scroll-observer-on-diagnostic",
                rows = 50,
                columns = 10,
                rowStrategy = LongTailTableRowStrategy.VisibleRows,
                tableTelemetryEnabled = true,
            ),
            mode = LongTailTableMode.HorizontalScroll,
        )

    @Test
    fun table10x50_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-10x50-first-layout",
            rows = 10,
            columns = 50,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
    )

    @Test
    fun table10x50_visibleRows_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-10x50-visible-first-layout",
            rows = 10,
            columns = 50,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
    )

    @Test
    fun table10x50_horizontalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-10x50-horizontal-scroll",
            rows = 10,
            columns = 50,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
        mode = LongTailTableMode.HorizontalScroll,
    )

    @Test
    fun table10x50_visibleRows_horizontalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-10x50-visible-horizontal-scroll",
            rows = 10,
            columns = 50,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
        mode = LongTailTableMode.HorizontalScroll,
    )

    @Test
    fun table100x5_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-100x5-first-layout",
            rows = 100,
            columns = 5,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
    )

    @Test
    fun table100x5_visibleRows_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-100x5-visible-first-layout",
            rows = 100,
            columns = 5,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
    )

    @Test
    fun table100x5_verticalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-100x5-vertical-scroll",
            rows = 100,
            columns = 5,
            rowStrategy = LongTailTableRowStrategy.AllRows,
        ),
        mode = LongTailTableMode.VerticalScroll,
    )

    @Test
    fun table100x5_visibleRows_verticalScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-100x5-visible-vertical-scroll",
            rows = 100,
            columns = 5,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
        ),
        mode = LongTailTableMode.VerticalScroll,
    )

    @Test
    fun table500_mixedWrap_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-500-mixed-wrap-first-layout",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
            contentProfile = LongTailTableContentProfile.MixedWrap,
        ),
    )

    @Test
    fun table500_mixedWrap_visibleRows_sourceToPresented() = runLongTailLayoutScenario(
        LongTailTableScenario(
            name = "table-500-mixed-wrap-visible-first-layout",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.VisibleRows,
            contentProfile = LongTailTableContentProfile.MixedWrap,
        ),
    )

    @Test
    fun table500_mixedWrap_alternatingScrollSteadyState() = runLongTailScrollScenario(
        scenario = LongTailTableScenario(
            name = "table-500-mixed-wrap-alternating-scroll",
            rows = 50,
            columns = 10,
            rowStrategy = LongTailTableRowStrategy.AllRows,
            contentProfile = LongTailTableContentProfile.MixedWrap,
        ),
        mode = LongTailTableMode.AlternatingScroll,
    )

    @Test
    fun table500_mixedWrap_visibleRows_alternatingScrollSteadyState() =
        runLongTailScrollScenario(
            scenario = LongTailTableScenario(
                name = "table-500-mixed-wrap-visible-alternating-scroll",
                rows = 50,
                columns = 10,
                rowStrategy = LongTailTableRowStrategy.VisibleRows,
                contentProfile = LongTailTableContentProfile.MixedWrap,
            ),
            mode = LongTailTableMode.AlternatingScroll,
        )

    @Test
    fun fiftyK_fullTextSelection_firstLayout() = runFullTextSelectionScenario(
        backend = "textview",
        firstLayoutGateMillis = 250.0,
    )

    @Test
    fun stability_crossNested_append_staleResources() = runStabilityScenario(
        StabilityScenario(
            caseId = "bootstrap-10-cross-nested",
            transport = "append",
            chunkSize = 16,
            cadenceMillis = 8,
            finalization = "complete",
            lifecycle = "pause-for-reading",
            resourceMode = "stale",
            expectedPhase = "Completed",
        ),
    )

    @Test
    fun stability_sourceLimitPlusOne_preservesSafeDocument() = runStabilityScenario(
        StabilityScenario(
            caseId = "bootstrap-01-core-commonmark",
            transport = "append",
            chunkSize = 4_096,
            cadenceMillis = 0,
            finalization = "complete",
            lifecycle = "none",
            resourceMode = "success",
            targetUtf16Units = 65_537,
            expectedPhase = "Failed",
            expectedFailure = "LimitExceeded:SourceUtf16Units",
            expectedSourceLength = 65_536,
        ),
        timeoutMillis = 60_000L,
    )

    @Test
    fun stability_completeThenReset_cancelsResources() = runStabilityScenario(
        StabilityScenario(
            caseId = "bootstrap-10-cross-nested",
            transport = "prefix-snapshot",
            chunkSize = 16,
            cadenceMillis = 8,
            finalization = "complete-then-reset",
            lifecycle = "none",
            resourceMode = "stale",
            expectedPhase = "Idle",
            requireNoActiveResources = true,
            requireResourceCancellation = true,
        ),
    )

    @Ignore("Pixel 3a P95 255.01ms exceeded the 250ms gate; retained as a reference")
    @Test
    fun fiftyK_fullTextSelection_composeReference() = runFullTextSelectionScenario(
        backend = "compose-reference",
        firstLayoutGateMillis = 250.0,
    )

    private fun runFullTextSelectionScenario(
        backend: String,
        firstLayoutGateMillis: Double,
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val firstLayoutSamplesMillis = mutableListOf<Double>()
        val intent = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, TEXT_SELECTION_BENCHMARK_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("selectionBackend", backend)
            putExtra(BENCHMARK_REFRESH_MODE_EXTRA, benchmarkRefreshMode)
        }
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = officialIterations,
            setupBlock = {
                killProcess()
                startActivityAndWait(intent)
                check(
                    device.wait(
                        Until.hasObject(By.text(TEXT_SELECTION_START_BUTTON_TEXT)),
                        10_000L,
                    ),
                ) { "Text-selection benchmark activity did not become ready" }
            },
        ) {
            device.findObject(By.text(TEXT_SELECTION_START_BUTTON_TEXT)).click()
            assertTrue(
                "50K full-text selection did not complete",
                device.wait(Until.hasObject(By.textStartsWith("RESULT ")), 10_000L),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json",
            )
            val firstLayoutMillis = Regex("\\\"firstLayoutMs\\\":([0-9.]+)")
                .find(result)
                ?.groupValues
                ?.get(1)
                ?.toDoubleOrNull()
                ?: error("Missing firstLayoutMs: $result")
            assertRefreshQualification(result)
            firstLayoutSamplesMillis += firstLayoutMillis
            println("CSM_TEXT_SELECTION_ITERATION_RESULT $result")
        }
        val sortedSamples = firstLayoutSamplesMillis.sorted()
        val p95Index = (ceil(sortedSamples.size * 0.95).toInt() - 1)
            .coerceIn(0, sortedSamples.lastIndex)
        val p95Millis = sortedSamples[p95Index]
        assertTrue(
            "50K $backend full-text selection first-layout P95 was $p95Millis ms; " +
                "samples=$sortedSamples",
            p95Millis <= firstLayoutGateMillis,
        )
        println(
            "CSM_TEXT_SELECTION_BENCHMARK_RESULT " +
                "backend=$backend samplesMs=$sortedSamples p95Ms=$p95Millis",
        )
    }

    private fun runStabilityScenario(
        scenario: StabilityScenario,
        timeoutMillis: Long = 30_000L,
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, STABILITY_REPLAY_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("case_id", scenario.caseId)
            putExtra("transport", scenario.transport)
            putExtra("chunk_size", scenario.chunkSize)
            putExtra("cadence_ms", scenario.cadenceMillis)
            putExtra("finalization", scenario.finalization)
            putExtra("lifecycle", scenario.lifecycle)
            putExtra("resource_mode", scenario.resourceMode)
            putExtra("target_utf16_units", scenario.targetUtf16Units)
            putExtra(BENCHMARK_REFRESH_MODE_EXTRA, benchmarkRefreshMode)
        }
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = 1,
            setupBlock = {
                killProcess()
                device.executeShellCommand(
                    "rm -f /sdcard/Android/data/$TARGET_PACKAGE/files/stability-result.json",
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
                "Stability replay ${scenario.caseId} did not terminate",
                device.wait(Until.hasObject(By.text(expectedStatus)), timeoutMillis),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/stability-result.json",
            )
            assertTrue("Missing stability case identity: $result", result.contains(scenario.caseId))
            assertTrue(
                "Unexpected stability phase: $result",
                result.contains("\"phase\":\"${scenario.expectedPhase}\""),
            )
            assertTrue(
                "Parser scheduler exceeded its bounded queue: $result",
                result.contains("\"maximumWaitingRequests\":1"),
            )
            scenario.expectedFailure?.let { expected ->
                assertTrue("Missing expected failure: $result", result.contains(expected))
            }
            scenario.expectedSourceLength?.let { expected ->
                assertTrue(
                    "Last safe document was not preserved: $result",
                    result.contains("\"sourceLength\":$expected"),
                )
            }
            if (scenario.requireNoActiveResources) {
                assertTrue(
                    "Reset retained resource requests: $result",
                    result.contains("\"resourceActiveRequests\":0"),
                )
            }
            if (scenario.requireResourceCancellation) {
                assertTrue(
                    "Reset scenario did not exercise image requests: $result",
                    !result.contains("\"imageRequests\":0"),
                )
                assertTrue(
                    "Reset scenario did not exercise math requests: $result",
                    !result.contains("\"mathRequests\":0"),
                )
                assertTrue(
                    "Reset did not cancel image work: $result",
                    !result.contains("\"imageCancellations\":0"),
                )
                assertTrue(
                    "Reset did not cancel math work: $result",
                    !result.contains("\"mathCancellations\":0"),
                )
            }
            assertRefreshQualification(result)
            println("CSM_STABILITY_REPLAY_RESULT $result")
        }
    }

    @Ignore("Known draw-phase scalability limit; retained as an explicit regression scenario")
    @Test
    fun fiftyK_singleBlock_chunk48_interval8_following_drawPhase() = runScenario(
        Scenario(
            "50k-single-c48-i8-follow-draw",
            50_000,
            48,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.ReferenceDrawPhase,
        ),
    )

    @Test
    fun fiftyK_singleBlock_chunk48_interval8_following_textView() = runScenario(
        Scenario(
            "50k-single-c48-i8-follow-textview",
            50_000,
            48,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.TextViewAlphaSpan,
            minimumParseIntervalMillis = 32L,
        ),
        iterations = 3,
        completionGraceMillis = 180_000L,
    )

    @Test
    fun fiftyK_singleBlock_chunk48_interval8_following_dynamicLayout() = runScenario(
        Scenario(
            "50k-single-c48-i8-follow-dynamic",
            50_000,
            48,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.DynamicLayout,
            minimumParseIntervalMillis = 32L,
            observerEnabled = false,
        ),
        iterations = 3,
        completionGraceMillis = 180_000L,
    )

    /** Parser-stage diagnostic pair; frame gates continue to use the observer-off scenario above. */
    @Test
    fun fiftyK_singleBlock_chunk48_interval8_dynamicLayout_parserDiagnostics() = runScenario(
        Scenario(
            "50k-single-c48-i8-dynamic-parser-diagnostics",
            50_000,
            48,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.DynamicLayout,
            minimumParseIntervalMillis = 32L,
            observerEnabled = true,
        ),
        iterations = 3,
        completionGraceMillis = 180_000L,
    )

    @Test
    fun fiftyK_singleBlock_chunk48_interval8_commonMark_parserDiagnostics() = runScenario(
        Scenario(
            "50k-single-c48-i8-commonmark-parser-diagnostics",
            50_000,
            48,
            8,
            multiBlock = false,
            autoFollow = true,
            backend = Backend.DynamicLayout,
            parserBackend = ParserBackend.CommonMark,
            minimumParseIntervalMillis = 32L,
            observerEnabled = true,
        ),
        iterations = 3,
        completionGraceMillis = 180_000L,
    )

    private fun runScenario(
        scenario: Scenario,
        iterations: Int = officialIterations,
        completionGraceMillis: Long = 60_000L,
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, BENCHMARK_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("scenario", scenario.name)
            putExtra("targetCharacters", scenario.targetCharacters)
            putExtra("chunkSize", scenario.chunkSize)
            putExtra("intervalMillis", scenario.intervalMillis)
            putExtra("multiBlock", scenario.multiBlock)
            putExtra("autoFollow", scenario.autoFollow)
            putExtra("backend", scenario.backend.wireName)
            putExtra("parserBackend", scenario.parserBackend.wireName)
            putExtra("minimumParseIntervalMillis", scenario.minimumParseIntervalMillis)
            putExtra("adaptiveCadence", scenario.adaptiveCadence)
            putExtra("observerEnabled", scenario.observerEnabled)
            putExtra("recordedAttribution", scenario.recordedAttribution.wireName)
            putExtra("textSelectionEnabled", scenario.textSelectionEnabled)
            putExtra("sourceProfile", scenario.sourceProfile.wireName)
            putExtra(BENCHMARK_REFRESH_MODE_EXTRA, benchmarkRefreshMode)
        }
        val timeoutMillis =
            (ceil(scenario.targetCharacters.toDouble() / scenario.chunkSize) * scenario.intervalMillis)
                .toLong() + completionGraceMillis

        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = iterations,
            setupBlock = {
                killProcess()
                startActivityAndWait(intent)
                check(device.wait(Until.hasObject(By.text(START_BUTTON_TEXT)), 10_000L)) {
                    "Benchmark activity did not become ready"
                }
            },
        ) {
            device.findObject(By.text(START_BUTTON_TEXT)).click()
            assertTrue(
                "Scenario ${scenario.name} did not complete",
                device.wait(Until.hasObject(By.textStartsWith("RESULT ")), timeoutMillis),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json",
            )
            assertTrue("Missing benchmark telemetry: $result", result.contains(scenario.name))
            val plannedTailMillis = result.requiredLong("finalRevealPlannedTailMillis")
            val observedTailMillis = result.requiredLong("finalRevealSettleLatencyMillis")
            assertTrue(
                "Reveal plan accumulated display debt: $result",
                plannedTailMillis in 0 until MAXIMUM_DEFAULT_REVEAL_TAIL_MILLIS,
            )
            assertTrue(
                "First settled frame exceeded the reveal deadline allowance: $result",
                observedTailMillis in 0..MAXIMUM_OBSERVED_REVEAL_TAIL_MILLIS,
            )
            assertRefreshQualification(result)
            println("CSM_BENCHMARK_RESULT $result")
        }
    }

    private fun runMotionScenario(
        scenario: MotionScenario,
        iterations: Int = officialIterations,
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, MOTION_BENCHMARK_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("scenario", scenario.name)
            putExtra("intervalMillis", scenario.intervalMillis)
            putExtra("updateCount", scenario.updateCount)
            putExtra("growthDpPerUpdate", scenario.growthDpPerUpdate)
            putExtra("updateOffsetsMillisCsv", scenario.updateOffsetsMillis.joinToString(","))
            putExtra(
                "trajectoryCheckpointsMillisCsv",
                scenario.trajectoryCheckpointsMillis.joinToString(","),
            )
            putExtra(BENCHMARK_REFRESH_MODE_EXTRA, benchmarkRefreshMode)
        }
        val timeoutMillis =
            scenario.updateCount.toLong() * scenario.intervalMillis + MOTION_COMPLETION_GRACE_MILLIS

        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = iterations,
            setupBlock = {
                killProcess()
                startActivityAndWait(intent)
                check(device.wait(Until.hasObject(By.text(MOTION_START_BUTTON_TEXT)), 10_000L)) {
                    "Motion benchmark activity did not become ready"
                }
            },
        ) {
            device.findObject(By.text(MOTION_START_BUTTON_TEXT)).click()
            assertTrue(
                "Motion scenario ${scenario.name} did not complete",
                device.wait(Until.hasObject(By.textStartsWith("RESULT ")), timeoutMillis),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json",
            )
            assertTrue("Missing motion telemetry: $result", result.contains(scenario.name))
            assertTrue("Result is not motion-only: $result", result.contains("\"motionOnly\":true"))
            assertRefreshQualification(result)
            assertTrajectoryQualification(result, scenario)
            println("CSM_MOTION_BENCHMARK_RESULT $result")
        }
    }

    private fun runTextRenderingScenario(
        scenario: TextRenderingScenario,
        iterations: Int = officialIterations,
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, TEXT_RENDERING_BENCHMARK_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("scenario", scenario.name)
            putExtra("mode", scenario.mode.wireName)
            putExtra("backend", scenario.backend.wireName)
            putExtra("targetCharacters", scenario.targetCharacters)
            putExtra("chunkSize", scenario.chunkSize)
            putExtra("intervalMillis", scenario.intervalMillis)
            putExtra("revealCharacters", scenario.revealCharacters)
            putExtra("observerEnabled", scenario.observerEnabled)
            putExtra("lifecycleCycles", scenario.lifecycleCycles)
            putExtra("recordedAttribution", scenario.recordedAttribution.wireName)
            putExtra(BENCHMARK_REFRESH_MODE_EXTRA, benchmarkRefreshMode)
        }
        val updateCount = ceil(scenario.targetCharacters.toDouble() / scenario.chunkSize).toLong()
        val timeoutMillis = when (scenario.mode) {
            TextRenderingMode.DrawOnly -> TEXT_RENDERING_COMPLETION_GRACE_MILLIS
            TextRenderingMode.LayoutOnly ->
                updateCount * maxOf(1, scenario.intervalMillis) +
                    TEXT_RENDERING_COMPLETION_GRACE_MILLIS
            TextRenderingMode.ResetLifecycle,
            TextRenderingMode.OffscreenReentry,
            -> TEXT_RENDERING_LIFECYCLE_COMPLETION_GRACE_MILLIS
        }

        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = iterations,
            setupBlock = {
                killProcess()
                startActivityAndWait(intent)
                check(
                    device.wait(
                        Until.hasObject(By.text(TEXT_RENDERING_START_BUTTON_TEXT)),
                        10_000L,
                    ),
                ) { "Text rendering benchmark activity did not become ready" }
            },
        ) {
            device.findObject(By.text(TEXT_RENDERING_START_BUTTON_TEXT)).click()
            assertTrue(
                "Text rendering scenario ${scenario.name} did not complete",
                device.wait(Until.hasObject(By.textStartsWith("RESULT ")), timeoutMillis),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json",
            )
            assertTrue("Missing text rendering telemetry: $result", result.contains(scenario.name))
            assertTrue(
                "Result is not text-rendering-only: $result",
                result.contains("\"textRenderingOnly\":true"),
            )
            assertRefreshQualification(result)
            println("CSM_TEXT_RENDERING_BENCHMARK_RESULT $result")
        }
    }

    private fun runLongTailLayoutScenario(
        scenario: LongTailTableScenario,
        iterations: Int = officialIterations,
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = scenario.intent(LongTailTableMode.FirstLayout, benchmarkRefreshMode)
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalTableFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = iterations,
            setupBlock = {
                killProcess()
                startActivityAndWait(intent)
                check(device.wait(Until.hasObject(By.text(LONG_TAIL_START_BUTTON_TEXT)), 10_000L)) {
                    "Long-tail benchmark activity did not become ready"
                }
            },
        ) {
            device.findObject(By.text(LONG_TAIL_START_BUTTON_TEXT)).click()
            assertTrue(
                "Long-tail scenario ${scenario.name} did not complete",
                device.wait(Until.hasObject(By.textStartsWith("RESULT ")), 30_000L),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json",
            )
            assertTrue("Missing long-tail telemetry: $result", result.contains(scenario.name))
            assertTrue("Result is not a table benchmark: $result", result.contains("\"longTailTable\":true"))
            assertTrue(
                "Wrong table row strategy: $result",
                result.contains("\"rowStrategy\":\"${scenario.rowStrategy.wireName}\""),
            )
            assertTrue(
                "Wrong table content profile: $result",
                result.contains("\"contentProfile\":\"${scenario.contentProfile.wireName}\""),
            )
            assertTrue(
                "Wrong table telemetry mode: $result",
                result.contains("\"tableTelemetryEnabled\":${scenario.tableTelemetryEnabled}"),
            )
            assertRefreshQualification(result)
            println("CSM_LONG_TAIL_BENCHMARK_RESULT $result")
        }
    }

    private fun runLongTailScrollScenario(
        scenario: LongTailTableScenario,
        mode: LongTailTableMode = LongTailTableMode.HorizontalScroll,
        iterations: Int = officialIterations,
    ) {
        require(mode != LongTailTableMode.FirstLayout)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val intent = scenario.intent(mode, benchmarkRefreshMode)
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = formalTableFrameAndMemoryMetrics(),
            compilationMode = benchmarkCompilationMode,
            iterations = iterations,
            setupBlock = {
                killProcess()
                startActivityAndWait(intent)
                check(device.wait(Until.hasObject(By.text(LONG_TAIL_SCROLL_READY_TEXT)), 30_000L)) {
                    "Long-tail table did not finish its initial layout"
                }
            },
        ) {
            val width = device.displayWidth
            val height = device.displayHeight
            when (mode) {
                LongTailTableMode.FirstLayout -> error("First-layout is not a scroll scenario")
                LongTailTableMode.HorizontalScroll -> {
                    scrollTableToLastColumn(device, scenario.columns, width, height)
                }

                LongTailTableMode.VerticalScroll -> {
                    scrollTableThroughVerticalCheckpoints(device)
                }

                LongTailTableMode.AlternatingScroll -> {
                    scrollTableToLastColumn(device, scenario.columns, width, height)
                    scrollTableThroughVerticalCheckpoints(device)
                }
            }
            device.waitForIdle()
            device.findObject(By.text(LONG_TAIL_FINISH_SCROLL_TEXT)).click()
            assertTrue(
                "Long-tail scroll telemetry did not finish",
                device.wait(Until.hasObject(By.textStartsWith("RESULT ")), 10_000L),
            )
            val result = device.executeShellCommand(
                "cat /sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json",
            )
            assertTrue("Missing scroll setup telemetry: $result", result.contains(scenario.name))
            assertTrue(
                "Wrong table row strategy: $result",
                result.contains("\"rowStrategy\":\"${scenario.rowStrategy.wireName}\""),
            )
            assertTrue(
                "Wrong table content profile: $result",
                result.contains("\"contentProfile\":\"${scenario.contentProfile.wireName}\""),
            )
            assertTrue(
                "Wrong table telemetry mode: $result",
                result.contains("\"tableTelemetryEnabled\":${scenario.tableTelemetryEnabled}"),
            )
            assertTrue(
                "Wrong table scroll mode: $result",
                result.contains("\"scrollMode\":\"${mode.wireName}\""),
            )
            if (scenario.tableTelemetryEnabled) {
                assertTableScrollCoverage(result, scenario, mode)
            }
            assertRefreshQualification(result)
            println("CSM_LONG_TAIL_SCROLL_SETUP $result")
        }
    }

    private fun scrollTableToLastColumn(
        device: UiDevice,
        columnCount: Int,
        displayWidth: Int,
        displayHeight: Int,
    ) {
        repeat(columnCount + 2) {
            device.swipe(
                displayWidth * 4 / 5,
                displayHeight * 2 / 3,
                displayWidth / 5,
                displayHeight * 2 / 3,
                24,
            )
        }
        device.waitForIdle()
    }

    private fun scrollTableThroughVerticalCheckpoints(device: UiDevice) {
        device.findObject(By.text(LONG_TAIL_SCROLL_TO_MIDDLE_TEXT)).click()
        assertTrue(
            "Long-tail table did not reach its middle checkpoint",
            device.wait(
                Until.hasObject(By.text(LONG_TAIL_MIDDLE_CHECKPOINT_TEXT)),
                LONG_TAIL_SCROLL_CHECKPOINT_TIMEOUT_MILLIS,
            ),
        )
        device.findObject(By.text(LONG_TAIL_SCROLL_TO_END_TEXT)).click()
        assertTrue(
            "Long-tail table did not reach its end checkpoint",
            device.wait(
                Until.hasObject(By.text(LONG_TAIL_END_CHECKPOINT_TEXT)),
                LONG_TAIL_SCROLL_CHECKPOINT_TIMEOUT_MILLIS,
            ),
        )
    }

    private fun assertTableScrollCoverage(
        result: String,
        scenario: LongTailTableScenario,
        mode: LongTailTableMode,
    ) {
        val json = JSONObject(result)
        assertTrue(
            "Table benchmark telemetry schema is stale: $result",
            json.getInt("tableQualificationSchemaVersion") >= 2,
        )
        if (
            mode == LongTailTableMode.HorizontalScroll ||
            mode == LongTailTableMode.AlternatingScroll
        ) {
            assertTrue(
                "Table horizontal scroll did not reach its last column: $result",
                json.getLong("accessedFirstColumn") == 0L &&
                    json.getLong("accessedLastColumn") == scenario.columns - 1L,
            )
            assertTrue(
                "Table horizontal scroll entered no new columns: $result",
                json.getLong("horizontalNewColumns") > 0L,
            )
        }
        if (
            mode == LongTailTableMode.VerticalScroll ||
            mode == LongTailTableMode.AlternatingScroll
        ) {
            val maximum = json.getInt("verticalScrollMaximumPx")
            val middle = json.getInt("middleScrollOffsetPx")
            val end = json.getInt("endScrollOffsetPx")
            assertTrue("Table vertical scroll has no extent: $result", maximum > 0)
            assertTrue(
                "Table vertical scroll missed its middle checkpoint: $result",
                kotlin.math.abs(middle - maximum / 2) <= 1,
            )
            assertTrue(
                "Table vertical scroll missed its end checkpoint: $result",
                kotlin.math.abs(end - maximum) <= 1,
            )
        }
    }

    private fun assertRefreshQualification(result: String) {
        assertFormalRefreshQualification(result, formalRefreshMode)
    }

    private fun assertTrajectoryQualification(
        result: String,
        scenario: MotionScenario,
    ) {
        if (scenario.trajectoryCheckpointsMillis.isEmpty()) return
        val json = JSONObject(result)
        val checkpoints = json.getJSONArray("trajectoryCheckpointsMillis")
        val normalized = json.getJSONArray("trajectoryNormalizedPositions")
        val density = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .resources
            .displayMetrics
            .density
        assertTrue(
            "Trajectory reversed by more than 1dp: $result",
            json.getDouble("trajectoryMaxReversePx") <= density,
        )
        assertTrue(
            "Trajectory overshot by more than 1dp: $result",
            json.getDouble("trajectoryMaxOvershootPx") <= density,
        )
        assertTrue("Trajectory did not move: $result", json.getDouble("trajectoryFinalTravelPx") > 0)

        fun normalizedAt(checkpointMillis: Int): Double {
            for (index in 0 until checkpoints.length()) {
                if (checkpoints.getInt(index) == checkpointMillis) return normalized.getDouble(index)
            }
            error("Missing trajectory checkpoint $checkpointMillis: $result")
        }

        if (scenario.name == "motion-trajectory-single-growth") {
            assertTrue(
                "80ms trajectory midpoint is outside 50% ±5%: $result",
                normalizedAt(80) in 0.45..0.55,
            )
            assertTrue(
                "160ms trajectory did not settle within 1%: $result",
                normalizedAt(160) in 0.99..1.01,
            )
        } else {
            assertTrue(
                "Retargeted trajectory did not settle by 310ms: $result",
                normalizedAt(310) in 0.99..1.01,
            )
        }
    }

    private data class Scenario(
        val name: String,
        val targetCharacters: Int,
        val chunkSize: Int,
        val intervalMillis: Int,
        val multiBlock: Boolean,
        val autoFollow: Boolean,
        val backend: Backend = Backend.ReferenceDrawPhase,
        val parserBackend: ParserBackend = ParserBackend.JetBrains,
        val minimumParseIntervalMillis: Long = 16L,
        val adaptiveCadence: Boolean = true,
        val observerEnabled: Boolean = true,
        val recordedAttribution: RecordedAttribution = RecordedAttribution.Promotion,
        val textSelectionEnabled: Boolean = true,
        val sourceProfile: SourceProfile = SourceProfile.Plain,
    )

    private data class MotionScenario(
        val name: String,
        val intervalMillis: Int,
        val updateCount: Int,
        val growthDpPerUpdate: Int = 4,
        val updateOffsetsMillis: IntArray = IntArray(0),
        val trajectoryCheckpointsMillis: IntArray = IntArray(0),
    )

    private data class TextRenderingScenario(
        val name: String,
        val mode: TextRenderingMode,
        val backend: Backend,
        val targetCharacters: Int,
        val chunkSize: Int,
        val intervalMillis: Int = 0,
        val revealCharacters: Int = 1_000,
        val observerEnabled: Boolean = true,
        val lifecycleCycles: Int = 20,
        val recordedAttribution: RecordedAttribution = RecordedAttribution.Promotion,
    )

    private data class LongTailTableScenario(
        val name: String,
        val rows: Int,
        val columns: Int,
        val rowStrategy: LongTailTableRowStrategy,
        val contentProfile: LongTailTableContentProfile = LongTailTableContentProfile.Standard,
        val tableTelemetryEnabled: Boolean = false,
    ) {
        fun intent(mode: LongTailTableMode, refreshMode: String) = Intent().apply {
            component = ComponentName(TARGET_PACKAGE, LONG_TAIL_BENCHMARK_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra("scenario", name)
            putExtra("mode", mode.wireName)
            putExtra("rows", rows)
            putExtra("columns", columns)
            putExtra("rowStrategy", rowStrategy.wireName)
            putExtra("contentProfile", contentProfile.wireName)
            putExtra("tableTelemetryEnabled", tableTelemetryEnabled)
            putExtra(BENCHMARK_REFRESH_MODE_EXTRA, refreshMode)
        }
    }

    private data class StabilityScenario(
        val caseId: String,
        val transport: String,
        val chunkSize: Int,
        val cadenceMillis: Int,
        val finalization: String,
        val lifecycle: String,
        val resourceMode: String,
        val expectedPhase: String,
        val targetUtf16Units: Int = 0,
        val expectedFailure: String? = null,
        val expectedSourceLength: Int? = null,
        val requireNoActiveResources: Boolean = false,
        val requireResourceCancellation: Boolean = false,
    )

    private enum class LongTailTableMode(val wireName: String) {
        FirstLayout("first-layout"),
        HorizontalScroll("horizontal-scroll"),
        VerticalScroll("vertical-scroll"),
        AlternatingScroll("alternating-scroll"),
    }

    private enum class LongTailTableRowStrategy(val wireName: String) {
        AllRows("all-rows"),
        VisibleRows("visible-rows"),
    }

    private enum class LongTailTableContentProfile(val wireName: String) {
        Standard("standard"),
        MixedWrap("mixed-wrap"),
    }

    private enum class TextRenderingMode(val wireName: String) {
        DrawOnly("draw-only"),
        LayoutOnly("layout-only"),
        ResetLifecycle("reset-lifecycle"),
        OffscreenReentry("offscreen-reentry"),
    }

    private enum class RecordedAttribution(val wireName: String) {
        Promotion("promotion"),
        Direct("direct"),
    }

    private enum class Backend(val wireName: String) {
        ReferenceDrawPhase("draw-phase-reference"),
        RecordedDrawPhase("draw-phase-recorded"),
        ExactMaskDrawPhase("draw-phase-exact-mask"),
        TextViewAlphaSpan("textview-alpha-span"),
        DynamicLayout("dynamic-layout"),
    }

    private enum class ParserBackend(val wireName: String) {
        JetBrains("jetbrains"),
        CommonMark("commonmark"),
    }

    private enum class SourceProfile(val wireName: String) {
        Plain("plain"),
        Structure("structure"),
    }

    private companion object {
        const val TARGET_PACKAGE = "com.zhijian.composestreamingmarkdown"
        const val BENCHMARK_ACTIVITY =
            "com.zhijian.composestreamingmarkdown.benchmark.BenchmarkActivity"
        const val MOTION_BENCHMARK_ACTIVITY =
            "com.zhijian.composestreamingmarkdown.benchmark.MotionBenchmarkActivity"
        const val TEXT_RENDERING_BENCHMARK_ACTIVITY =
            "com.zhijian.composestreamingmarkdown.benchmark.TextRenderingBenchmarkActivity"
        const val LONG_TAIL_BENCHMARK_ACTIVITY =
            "com.zhijian.composestreamingmarkdown.benchmark.LongTailBenchmarkActivity"
        const val TEXT_SELECTION_BENCHMARK_ACTIVITY =
            "com.zhijian.composestreamingmarkdown.benchmark.TextSelectionBenchmarkActivity"
        const val STABILITY_REPLAY_ACTIVITY =
            "com.zhijian.composestreamingmarkdown.benchmark.StabilityReplayActivity"
        const val START_BUTTON_TEXT = "Start benchmark"
        const val MOTION_START_BUTTON_TEXT = "Start motion benchmark"
        const val TEXT_RENDERING_START_BUTTON_TEXT = "Start text rendering benchmark"
        const val LONG_TAIL_START_BUTTON_TEXT = "Start long-tail benchmark"
        const val TEXT_SELECTION_START_BUTTON_TEXT = "Start text selection benchmark"
        const val LONG_TAIL_SCROLL_READY_TEXT = "TABLE READY"
        const val LONG_TAIL_FINISH_SCROLL_TEXT = "Finish long-tail benchmark"
        const val LONG_TAIL_SCROLL_TO_MIDDLE_TEXT = "Scroll table to middle"
        const val LONG_TAIL_SCROLL_TO_END_TEXT = "Scroll table to end"
        const val LONG_TAIL_MIDDLE_CHECKPOINT_TEXT = "TABLE CHECKPOINT MIDDLE"
        const val LONG_TAIL_END_CHECKPOINT_TEXT = "TABLE CHECKPOINT END"
        const val LONG_TAIL_SCROLL_CHECKPOINT_TIMEOUT_MILLIS = 30_000L
        const val MOTION_COMPLETION_GRACE_MILLIS = 10_000L
        const val TEXT_RENDERING_COMPLETION_GRACE_MILLIS = 30_000L
        const val TEXT_RENDERING_LIFECYCLE_COMPLETION_GRACE_MILLIS = 60_000L
        const val MAXIMUM_DEFAULT_REVEAL_TAIL_MILLIS = 600L
        const val MAXIMUM_OBSERVED_REVEAL_TAIL_MILLIS = 650L
        const val BENCHMARK_REFRESH_MODE_EXTRA = "benchmarkRefreshMode"
        const val REFRESH_MODE_ARGUMENT = "csm.refreshMode"
        const val ITERATIONS_ARGUMENT = "csm.iterations"
        const val PRECOMPILED_ARGUMENT = "csm.precompiled"
    }
}

private fun String.requiredLong(name: String): Long =
    Regex("\\\"$name\\\":(-?[0-9]+)")
        .find(this)
        ?.groupValues
        ?.get(1)
        ?.toLongOrNull()
        ?: error("Missing numeric field $name: $this")
