#!/usr/bin/env python3
"""Unit tests for the fail-closed Motion/Table evidence validator."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path


SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import validate_motion_table_gate as validator  # noqa: E402


def fixed60_app() -> dict[str, object]:
    """Return refresh evidence that intentionally exposes no 120 Hz capability."""
    return {
        "qualificationSchemaVersion": 2,
        "requestedRefreshMode": "fixed60",
        "requestedDisplayModeMatched": True,
        "measuredRefreshRateMatchedRequestedMode": True,
        "requestedDisplayModeId": 7,
        "requestedDisplayModeRefreshRateHz": 60.0,
        "virtualDisplayCount": 0,
        "maximumVirtualDisplayCount": 0,
        "recordedRefreshFrameCount": 120,
        "activeRefreshRateSwitchCount": 0,
        "activeRefreshRateMinimumHz": 60.0,
        "activeRefreshRateMaximumHz": 60.0,
        "activeRefreshRateLastHz": 60.0,
        "frameIntervalP50Millis": 16.67,
    }


def visible_rows_horizontal_app() -> dict[str, object]:
    app = fixed60_app()
    app.update(
        {
            "longTailTable": True,
            "rows": 50,
            "columns": 10,
            "cells": 500,
            "contentProfile": "standard",
            "rowStrategy": "visible-rows",
            "tableTelemetryEnabled": True,
            "requestedRowStrategy": "VisibleRows",
            "effectiveRowStrategy": "VisibleRows",
            "rowWindowFallbackFrames": 1,
            "rowWindowFallbackCount": 1,
            "rowWindowPeakRows": 50,
            "tableCellCompositionCount": 570,
            "tableCellLayoutCount": 570,
            "accessedFirstRow": 0,
            "accessedLastRow": 49,
            "accessedFirstColumn": 0,
            "accessedLastColumn": 9,
            "scrollMode": "horizontal-scroll",
            "sourceToPresentedMs": 120.0,
            "tableQualificationSchemaVersion": 2,
            "tableCellFirstCompositionCount": 500,
            "tableCellRepeatCompositionCount": 70,
            "tableCellFirstLayoutCount": 500,
            "tableCellRelayoutCount": 70,
            "tableCellActiveCount": 30,
            "tableBatchMeasureCount": 10,
            "tableBatchedCellMeasureCount": 100,
            "tableBatchVerificationCount": 10,
            "tableBatchExactMismatchCount": 0,
            "tableFallbackCellMeasureCount": 0,
            "topScrollOffsetPx": 0,
            "middleScrollOffsetPx": -1,
            "endScrollOffsetPx": -1,
            "verticalScrollMaximumPx": 2_000,
            "horizontalStartLastColumn": 2,
            "horizontalNewColumns": 7,
            "horizontalCellCompositionDelta": 70,
            "horizontalCellLayoutDelta": 109,
            "horizontalMaterializedRowsPerNewColumn": 10,
            "horizontalNewCellFirstCompositionCount": 70,
            "horizontalNewCellFirstLayoutCount": 70,
            "horizontalNewCellRelayoutCount": 0,
            "horizontalExistingCellRelayoutCount": 39,
            "horizontalRetainedCellCountAfterScroll": 0,
        }
    )
    return app


def manifest_record(
    *,
    sequence: int = 1,
    batch: str = "A",
    round_number: int = 1,
    pair: str = "pair",
    gate: str = "draw-only",
    variant: str = "reference",
    method: str | None = None,
    run_dir: Path = Path("unused"),
    protocol: str = "formal",
    evidence_class: str | None = None,
) -> validator.ManifestRecord:
    return validator.ManifestRecord(
        sequence=sequence,
        batch=batch,
        round=round_number,
        pair=pair,
        gate=gate,
        variant=variant,
        method=method or f"{pair}_{variant}",
        run_dir=run_dir,
        git_commit="deadbeef",
        source_identity="source-id",
        protocol=protocol,
        evidence_class=evidence_class or validator.PROTOCOL_EVIDENCE_CLASS[protocol],
    )


def memory_values(
    *,
    maximum_kb: float = 100_000.0,
    last_kb: float = 100_000.0,
) -> dict[str, float]:
    return {
        "memoryRssAnonMaxKb": maximum_kb,
        "memoryHeapSizeMaxKb": maximum_kb,
        "memoryRssAnonLastKb": last_kb,
        "memoryHeapSizeLastKb": last_kb,
    }


def run_evidence(
    *,
    batch: str,
    round_number: int,
    variant: str,
    gate: str,
    cpu_ms: float = 10.0,
    overrun_ms: float = -1.0,
    maximum_kb: float = 100_000.0,
    last_kb: float = 100_000.0,
    source_to_presented_ms: float | None = None,
    pair: str = "pair",
    protocol: str = "formal",
) -> validator.RunEvidence:
    return validator.RunEvidence(
        record=manifest_record(
            batch=batch,
            round_number=round_number,
            pair=pair,
            gate=gate,
            variant=variant,
            protocol=protocol,
            evidence_class=validator.PROTOCOL_EVIDENCE_CLASS[protocol],
        ),
        frame_cpu_ms=(cpu_ms,),
        frame_overrun_ms=(overrun_ms,),
        memory=memory_values(maximum_kb=maximum_kb, last_kb=last_kb),
        source_to_render_p95_ms=None,
        source_to_presented_ms=source_to_presented_ms,
        ui_pipeline={
            "drawFramesSliceCount": 10.0,
            "drawFramesP95Ms": 5.0,
            "drawFramesP99Ms": 6.0,
            "dequeueBufferSliceCount": 20.0,
            "dequeueBufferP95Ms": 1.0,
            "dequeueBufferP99Ms": 2.0,
            "viewRootSliceCount": 10.0,
            "viewRootP95Ms": 4.0,
            "viewRootP99Ms": 5.0,
            "textLayoutInitLayoutSliceCount": 100.0,
            "measureAndLayoutSliceCount": 10.0,
            "measureAndLayoutMaxMs": 50.0,
        },
    )


def pair_runs(
    *,
    gate: str,
    candidate_cpu_by_batch: dict[str, float] | None = None,
    reference_presented_ms: float | None = None,
    candidate_presented_ms: float | None = None,
    protocol: str = "formal",
    pair: str = "pair",
) -> list[validator.RunEvidence]:
    candidate_cpu_by_batch = candidate_cpu_by_batch or {"A": 7.5, "B": 7.5}
    runs: list[validator.RunEvidence] = []
    for batch in ("A", "B"):
        for round_number in range(1, validator.PROTOCOL_ROUNDS[protocol] + 1):
            runs.append(
                run_evidence(
                    batch=batch,
                    round_number=round_number,
                    variant="reference",
                    gate=gate,
                    cpu_ms=10.0,
                    source_to_presented_ms=reference_presented_ms,
                    protocol=protocol,
                    pair=pair,
                )
            )
            runs.append(
                run_evidence(
                    batch=batch,
                    round_number=round_number,
                    variant="candidate",
                    gate=gate,
                    cpu_ms=candidate_cpu_by_batch[batch],
                    source_to_presented_ms=candidate_presented_ms,
                    protocol=protocol,
                    pair=pair,
                )
            )
    return runs


def ordered_manifest(protocol: str = "formal") -> list[validator.ManifestRecord]:
    records: list[validator.ManifestRecord] = []
    sequence = 1
    for batch, order in validator.EXPECTED_VARIANT_ORDER.items():
        for round_number in range(1, validator.PROTOCOL_ROUNDS[protocol] + 1):
            for variant in order:
                records.append(
                    manifest_record(
                        sequence=sequence,
                        batch=batch,
                        round_number=round_number,
                        variant=variant,
                        protocol=protocol,
                        evidence_class=validator.PROTOCOL_EVIDENCE_CLASS[protocol],
                    )
                )
                sequence += 1
    return records


class RefreshQualificationTest(unittest.TestCase):
    def test_automatic_refresh_mode_is_rejected(self) -> None:
        with self.assertRaisesRegex(validator.EvidenceError, "formal refresh mode required"):
            validator.validate_refresh({}, "automatic")

    def test_fixed60_does_not_require_a_120hz_physical_mode(self) -> None:
        app = fixed60_app()
        self.assertNotIn("supportedMaximumRefreshRateHz", app)

        validator.validate_refresh(app, "fixed60")

    def test_sparse_callback_cadence_is_diagnostic_only(self) -> None:
        app = fixed60_app()
        app["recordedRefreshFrameCount"] = 4
        app["frameIntervalP50Millis"] = 200.0

        validator.validate_refresh(app, "fixed60")


class ExactFrameTimelineTest(unittest.TestCase):
    def test_missing_frame_timeline_metric_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            root = Path(temporary_directory)
            run_dir = root / "run"
            run_dir.mkdir()
            record = manifest_record(run_dir=run_dir)
            (run_dir / "source-identity-after.txt").write_text(
                record.source_identity + "\n",
                encoding="utf-8",
            )
            (run_dir / "instrumentation.txt").write_text(
                "OK (1 test)\nINSTRUMENTATION_CODE: -1\n",
                encoding="utf-8",
            )
            app = fixed60_app()
            app.update(
                {
                    "observerEnabled": False,
                    "backend": "draw-phase-reference",
                    "textRenderingOnly": True,
                    "mode": "draw-only",
                    "targetCharacters": 10_000,
                    "chunkSize": 16,
                    "revealCharacters": 1_000,
                }
            )
            (run_dir / "app-result.json").write_text(json.dumps(app), encoding="utf-8")

            payload = {
                "batch": record.batch,
                "round": str(record.round),
                "pair": record.pair,
                "gate": record.gate,
                "variant": record.variant,
                "method": record.method,
                "refresh": "fixed60",
                "gitCommit": record.git_commit,
                "sourceIdentity": record.source_identity,
                "protocol": "formal",
                "evidenceClass": "formal",
            }
            single_metrics = {
                "frameCount": {"runs": [1]},
                # Deliberately omit frameTimelineActualSliceCount.
                "frameTimelineExpectedSliceCount": {"runs": [1]},
                "frameTimelineSliceCoverage": {"runs": [1.0]},
                "drawFramesSliceCount": {"runs": [3]},
                "drawFramesP95Ms": {"runs": [1.0]},
                "drawFramesP99Ms": {"runs": [2.0]},
                "dequeueBufferSliceCount": {"runs": [3]},
                "dequeueBufferP95Ms": {"runs": [1.0]},
                "dequeueBufferP99Ms": {"runs": [2.0]},
                "viewRootSliceCount": {"runs": [3]},
                "viewRootP95Ms": {"runs": [1.0]},
                "viewRootP99Ms": {"runs": [2.0]},
                **{name: {"runs": [100_000]} for name in validator.MEMORY_METRICS},
            }
            sampled_metrics = {
                name: {
                    "runs": [[-1.0 if name == "frameOverrunMs" else 1.0]],
                    "P50": 1.0,
                    "P90": 1.0,
                    "P95": 1.0,
                    "P99": 1.0,
                }
                for name in validator.REQUIRED_SAMPLED_METRICS
            }
            benchmark = {
                "context": {
                    "cpuLocked": True,
                    "build": {"version": {"sdk": 35}},
                    "payload": payload,
                },
                "benchmarks": [
                    {
                        "name": record.method,
                        "repeatIterations": 1,
                        "metrics": single_metrics,
                        "sampledMetrics": sampled_metrics,
                        "profilerOutputs": [],
                    }
                ],
            }
            (run_dir / "result-benchmarkData.json").write_text(
                json.dumps(benchmark),
                encoding="utf-8",
            )

            with self.assertRaisesRegex(
                validator.EvidenceError,
                "frameTimelineActualSliceCount",
            ):
                validator.validate_run(root, record, "fixed60")


class RequiredDiagnosticTest(unittest.TestCase):
    def test_missing_required_diagnostic_manifest_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            with self.assertRaisesRegex(
                validator.EvidenceError,
                "missing required diagnostic manifest",
            ):
                validator.validate_required_diagnostic(
                    root=Path(temporary_directory),
                    refresh="fixed60",
                    git_commit="a" * 40,
                    source_identity="b" * 64,
                    protocol="formal",
                    evidence_class="formal",
                )

    def test_missing_required_table_diagnostic_manifest_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            with self.assertRaisesRegex(
                validator.EvidenceError,
                "missing required table diagnostic manifest",
            ):
                validator.validate_required_table_diagnostics(
                    root=Path(temporary_directory),
                    refresh="fixed60",
                    git_commit="a" * 40,
                    source_identity="b" * 64,
                    protocol="formal",
                    evidence_class="formal",
                )

    def test_promotion_and_direct_attribution_contracts_are_distinct(self) -> None:
        base = {
            "recordedAttributionSchemaVersion": 4,
            "recordedAttributionExactGenerationTelemetry": True,
            "recordedEligibleFrameCount": 10,
            "recordedFirstFrameDirectCount": 2,
            "recordedDirectAttributionFrameCount": 0,
            "recordedPromotedGenerationCount": 2,
            "recordedPromotionRecordPasses": 2,
            "recordedPostPromotionRecordPasses": 0,
            "recordedSingleUseGenerationCount": 0,
            "recordedReplayAttributedFrameCount": 8,
            "maxRecordedPromotionsPerGeneration": 1,
            "totalDisplayListRecordPasses": 2,
        }
        promotion = {**base, "recordedAttributionMode": "promotion"}
        validator.validate_recorded_attribution(
            promotion,
            "promotion",
            strict_observer_diagnostic=True,
        )

        direct = {
            **base,
            "recordedAttributionMode": "direct",
            "recordedDirectAttributionFrameCount": 10,
            "recordedPromotedGenerationCount": 0,
            "recordedPromotionRecordPasses": 0,
            "recordedReplayAttributedFrameCount": 0,
            "maxRecordedPromotionsPerGeneration": 0,
            "totalDisplayListRecordPasses": 0,
        }
        validator.validate_recorded_attribution(
            direct,
            "direct",
            strict_observer_diagnostic=True,
        )
        direct["recordedReplayAttributedFrameCount"] = 1
        with self.assertRaisesRegex(
            validator.EvidenceError,
            "unexpectedly recorded, promoted, or replayed",
        ):
            validator.validate_recorded_attribution(
                direct,
                "direct",
                strict_observer_diagnostic=True,
            )

        mismatched_records = {**promotion, "totalDisplayListRecordPasses": 3}
        with self.assertRaisesRegex(
            validator.EvidenceError,
            "exact generation record counters do not match",
        ):
            validator.validate_recorded_attribution(
                mismatched_records,
                "promotion",
                strict_observer_diagnostic=True,
            )

    def test_integrated_attribution_probe_enforces_direct_drawframes_reduction(self) -> None:
        variants: dict[str, list[validator.RunEvidence]] = {}
        for variant, draw_p95 in (("reference", 8.0), ("promotion", 10.0), ("direct", 7.0)):
            variants[variant] = []
            for round_number in range(1, 4):
                run = run_evidence(
                    batch="A",
                    round_number=round_number,
                    variant=variant,
                    gate="integrated",
                    pair="recorded-attribution-integrated-1k",
                    protocol="probe",
                )
                pipeline = dict(run.ui_pipeline)
                pipeline["drawFramesP95Ms"] = draw_p95
                pipeline["drawFramesP99Ms"] = draw_p95 + 1.0
                pipeline["viewRootP95Ms"] = 5.0
                pipeline["viewRootP99Ms"] = 6.0
                variants[variant].append(replace(run, ui_pipeline=pipeline))

        validator.validate_attribution_batch_metrics(
            "recorded-attribution-integrated-1k",
            "A",
            variants,
        )
        direct = variants["direct"][0]
        regressed_pipeline = dict(direct.ui_pipeline)
        regressed_pipeline["drawFramesP95Ms"] = 7.01
        variants["direct"][0] = replace(direct, ui_pipeline=regressed_pipeline)
        with self.assertRaisesRegex(validator.EvidenceError, "did not improve promotion by 30%"):
            validator.validate_attribution_batch_metrics(
                "recorded-attribution-integrated-1k",
                "A",
                variants,
            )

    def test_attribution_manifest_cannot_omit_the_integrated_10k_scenario(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            root = Path(temporary_directory)
            header = (
                "sequence\tbatch\tround\tpair\tgate\tvariant\tmethod\trun_dir\t"
                "git_commit\tsource_identity\tprotocol\tevidence_class\n"
            )
            rows: list[str] = []
            sequence = 0
            methods = {
                "reference": "oneK_singleBlock_chunk1_interval8_referenceDraw_observerOff",
                "promotion": "oneK_singleBlock_chunk1_interval8_recordedDraw_observerOff",
                "direct": "oneK_singleBlock_chunk1_interval8_recordedDrawDirect_observerOff",
            }
            for batch, order in validator.ATTRIBUTION_VARIANT_ORDER.items():
                for round_number in range(1, 4):
                    for variant in order:
                        sequence += 1
                        rows.append(
                            "\t".join(
                                (
                                    str(sequence),
                                    batch,
                                    str(round_number),
                                    "recorded-attribution-integrated-1k",
                                    "integrated",
                                    variant,
                                    methods[variant],
                                    f"run-{sequence}",
                                    "a" * 40,
                                    "b" * 64,
                                    "probe",
                                    "probe-only",
                                )
                            )
                        )
            (root / "attribution-manifest.tsv").write_text(
                header + "\n".join(rows) + "\n",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(validator.EvidenceError, "requires 36 integrated"):
                validator.validate_attribution_probe(
                    root=root,
                    refresh="fixed60",
                    git_commit="a" * 40,
                    source_identity="b" * 64,
                )


class BatchAndOrderingTest(unittest.TestCase):
    def test_each_ab_batch_must_pass_independently(self) -> None:
        for failing_batch in ("A", "B"):
            with self.subTest(failing_batch=failing_batch):
                candidate_cpu = {"A": 7.5, "B": 7.5}
                candidate_cpu[failing_batch] = 9.0
                runs = pair_runs(
                    gate="draw-only",
                    candidate_cpu_by_batch=candidate_cpu,
                )

                with self.assertRaisesRegex(
                    validator.EvidenceError,
                    rf"batch {failing_batch} CPU P95 improvement is below 20%",
                ):
                    validator.validate_pair("pair", runs, "fixed60")

    def test_manifest_requires_ab_then_ba_order_in_every_round(self) -> None:
        records = ordered_manifest()
        validator.validate_manifest_order(records)

        first_b = next(
            index
            for index, record in enumerate(records)
            if record.batch == "B" and record.round == 1 and record.variant == "candidate"
        )
        second_b = first_b + 1
        wrong_order = list(records)
        wrong_order[first_b] = replace(wrong_order[first_b], sequence=records[second_b].sequence)
        wrong_order[second_b] = replace(wrong_order[second_b], sequence=records[first_b].sequence)

        with self.assertRaisesRegex(
            validator.EvidenceError,
            r"batch B round 1 order is \('reference', 'candidate'\)",
        ):
            validator.validate_manifest_order(wrong_order)

    def test_probe_is_exactly_three_rounds_and_remains_labeled_probe_only(self) -> None:
        records = ordered_manifest("probe")
        validator.validate_manifest_order(records)
        self.assertEqual(12, len(records))
        runs = pair_runs(gate="draw-only", protocol="probe")
        summary = validator.validate_pair("pair", runs, "fixed60")
        self.assertEqual("draw-only", summary["gate"])

        mislabeled = [replace(record, evidence_class="formal") for record in records]
        with self.assertRaisesRegex(validator.EvidenceError, "mislabeled"):
            validator.validate_manifest_order(mislabeled)

    def test_probe_active_suite_rejects_formal_only_lifecycle_pairs(self) -> None:
        with tempfile.TemporaryDirectory() as temporary_directory:
            root = Path(temporary_directory)
            environment = root / "environment"
            environment.mkdir()
            (environment / "run-config.tsv").write_text(
                "\n".join(
                    (
                        "serial\tdevice",
                        "refresh\tfixed60",
                        "suite\tactive-band",
                        "api\t32",
                        "diagnosticsRequired\ttrue",
                        "tableDiagnosticsRequired\tfalse",
                        "protocol\tprobe",
                        "evidenceClass\tprobe-only",
                        "roundsPerBatch\t3",
                        "deviceBrand\tGoogle",
                        "deviceModel\tPixel 3a",
                        "gitCommit\tdeadbeef",
                        "sourceIdentity\tsource-id",
                    )
                ) + "\n",
                encoding="utf-8",
            )
            records = [
                manifest_record(
                    pair=pair,
                    gate=validator.EXPECTED_PAIR_GATES[pair],
                    protocol="probe",
                )
                for pair in sorted(validator.PROBE_ACTIVE_BAND_PAIRS)
            ]
            self.assertEqual(
                "active-band",
                validator.validate_run_configuration(root, records, "fixed60"),
            )
            records.append(
                manifest_record(
                    pair="active-band-reset-20",
                    gate="lifecycle-reset",
                    protocol="probe",
                )
            )
            with self.assertRaisesRegex(validator.EvidenceError, "pair set mismatch"):
                validator.validate_run_configuration(root, records, "fixed60")

    def test_candidate_pipeline_p95_must_stay_within_reference_plus_one_ms(self) -> None:
        runs = pair_runs(gate="draw-only", pair="active-band-draw-10k")
        changed: list[validator.RunEvidence] = []
        for run in runs:
            if run.record.batch == "A" and run.record.variant == "candidate":
                pipeline = dict(run.ui_pipeline)
                pipeline["drawFramesP95Ms"] = 6.01
                changed.append(replace(run, ui_pipeline=pipeline))
            else:
                changed.append(run)
        with self.assertRaisesRegex(
            validator.EvidenceError,
            r"DrawFrames P95 exceeds Reference \+1ms",
        ):
            validator.validate_pair_batch(
                "active-band-draw-10k",
                "A",
                [run for run in changed if run.record.batch == "A"],
                "fixed60",
            )


class MemoryAndTableGateTest(unittest.TestCase):
    def test_observer_off_table_frames_reject_telemetry_schema(self) -> None:
        app = visible_rows_horizontal_app()
        app["tableTelemetryEnabled"] = False
        record = manifest_record(
            pair="table-500-horizontal",
            gate="table-horizontal",
            variant="candidate",
        )
        with self.assertRaisesRegex(validator.EvidenceError, "unexpectedly installed telemetry"):
            validator.validate_app_result(app, record, "fixed60")

    def test_observer_off_table_frames_accept_only_zero_and_sentinel_telemetry(self) -> None:
        app = visible_rows_horizontal_app()
        app.update(
            {
                "tableTelemetryEnabled": False,
                "tableQualificationSchemaVersion": 0,
                "requestedRowStrategy": "unobserved",
                "effectiveRowStrategy": "unobserved",
            }
        )
        for name in (
            "rowWindowFallbackFrames",
            "rowWindowFallbackCount",
            "rowWindowPeakRows",
            "tableCellCompositionCount",
            "tableCellLayoutCount",
            "tableCellFirstCompositionCount",
            "tableCellRepeatCompositionCount",
            "tableCellFirstLayoutCount",
            "tableCellRelayoutCount",
            "tableCellActiveCount",
            "tableBatchMeasureCount",
            "tableBatchedCellMeasureCount",
            "tableBatchVerificationCount",
            "tableBatchExactMismatchCount",
            "tableFallbackCellMeasureCount",
        ):
            app[name] = 0
        for name in (
            "accessedFirstRow",
            "accessedLastRow",
            "accessedFirstColumn",
            "accessedLastColumn",
            "horizontalStartLastColumn",
            "horizontalNewColumns",
            "horizontalCellCompositionDelta",
            "horizontalCellLayoutDelta",
            "horizontalMaterializedRowsPerNewColumn",
            "horizontalNewCellFirstCompositionCount",
            "horizontalNewCellFirstLayoutCount",
            "horizontalNewCellRelayoutCount",
            "horizontalExistingCellRelayoutCount",
            "horizontalRetainedCellCountAfterScroll",
        ):
            app[name] = -1
        record = manifest_record(
            pair="table-500-horizontal",
            gate="table-horizontal",
            variant="candidate",
        )
        validator.validate_app_result(app, record, "fixed60")

    def test_table_telemetry_diagnostic_accepts_schema2(self) -> None:
        record = manifest_record(
            pair="table-500-horizontal",
            gate="table-horizontal",
            variant="candidate",
        )
        validator.validate_app_result(
            visible_rows_horizontal_app(),
            record,
            "fixed60",
            table_telemetry_required=True,
        )

    def test_horizontal_table_requires_first_and_last_column_coverage(self) -> None:
        app = visible_rows_horizontal_app()
        app["accessedLastColumn"] = 8
        record = manifest_record(
            pair="table-500-horizontal",
            gate="table-horizontal",
            variant="candidate",
        )

        with self.assertRaisesRegex(
            validator.EvidenceError,
            "did not reach the last column",
        ):
            validator.validate_app_result(
                app,
                record,
                "fixed60",
                table_telemetry_required=True,
            )

    def test_new_column_layout_cannot_exceed_materialized_window(self) -> None:
        app = visible_rows_horizontal_app()
        app["horizontalNewCellFirstLayoutCount"] = 71
        app["horizontalCellLayoutDelta"] = 110
        record = manifest_record(
            pair="table-500-horizontal",
            gate="table-horizontal",
            variant="candidate",
        )

        with self.assertRaisesRegex(
            validator.EvidenceError,
            "layout exceeded the materialized row window",
        ):
            validator.validate_app_result(
                app,
                record,
                "fixed60",
                table_telemetry_required=True,
            )

    def test_lifecycle_last_memory_allows_exactly_5mib_and_rejects_more(self) -> None:
        def lifecycle_runs(candidate_delta_kb: float) -> list[validator.RunEvidence]:
            runs: list[validator.RunEvidence] = []
            for round_number in range(1, 6):
                runs.append(
                    run_evidence(
                        batch="A",
                        round_number=round_number,
                        variant="reference",
                        gate="lifecycle-reset",
                    )
                )
                runs.append(
                    run_evidence(
                        batch="A",
                        round_number=round_number,
                        variant="candidate",
                        gate="lifecycle-reset",
                        last_kb=100_000.0 + candidate_delta_kb,
                    )
                )
            return runs

        validator.validate_pair_batch(
            "lifecycle",
            "A",
            lifecycle_runs(5_120.0),
            "fixed60",
        )
        with self.assertRaisesRegex(
            validator.EvidenceError,
            "retained memoryRssAnonLastKb delta exceeds 5MiB",
        ):
            validator.validate_pair_batch(
                "lifecycle",
                "A",
                lifecycle_runs(5_121.0),
                "fixed60",
            )

    def test_complete_table_scroll_last_memory_uses_the_5mib_delta_gate(self) -> None:
        def table_scroll_runs(candidate_delta_kb: float) -> list[validator.RunEvidence]:
            runs: list[validator.RunEvidence] = []
            for round_number in range(1, 6):
                runs.append(
                    run_evidence(
                        batch="A",
                        round_number=round_number,
                        variant="reference",
                        gate="table-horizontal",
                        overrun_ms=-1.0,
                    )
                )
                runs.append(
                    run_evidence(
                        batch="A",
                        round_number=round_number,
                        variant="candidate",
                        gate="table-horizontal",
                        overrun_ms=-1.0,
                        last_kb=100_000.0 + candidate_delta_kb,
                    )
                )
            return runs

        validator.validate_pair_batch(
            "table-horizontal",
            "A",
            table_scroll_runs(5_120.0),
            "fixed60",
        )
        with self.assertRaisesRegex(
            validator.EvidenceError,
            "retained memoryRssAnonLastKb delta exceeds 5MiB",
        ):
            validator.validate_pair_batch(
                "table-horizontal",
                "A",
                table_scroll_runs(5_121.0),
                "fixed60",
            )

    def test_lifecycle_still_enforces_formal_frame_thresholds(self) -> None:
        runs: list[validator.RunEvidence] = []
        for round_number in range(1, 6):
            runs.append(
                run_evidence(
                    batch="A",
                    round_number=round_number,
                    variant="reference",
                    gate="lifecycle-reset",
                )
            )
            runs.append(
                run_evidence(
                    batch="A",
                    round_number=round_number,
                    variant="candidate",
                    gate="lifecycle-reset",
                    overrun_ms=5.0,
                )
            )

        with self.assertRaisesRegex(
            validator.EvidenceError,
            "candidate frameOverrun P95 exceeds 0ms",
        ):
            validator.validate_pair_batch("lifecycle", "A", runs, "fixed60")

    def test_table_first_enforces_250ms_absolute_limit(self) -> None:
        runs = pair_runs(
            gate="table-first",
            reference_presented_ms=300.0,
            candidate_presented_ms=251.0,
        )
        with self.assertRaisesRegex(
            validator.EvidenceError,
            "first presentation P95 exceeds 250ms",
        ):
            validator.validate_pair_batch(
                "table-first",
                "A",
                [run for run in runs if run.record.batch == "A"],
                "fixed60",
            )

    def test_table_first_enforces_110_percent_relative_limit(self) -> None:
        runs = pair_runs(
            gate="table-first",
            reference_presented_ms=200.0,
            candidate_presented_ms=221.0,
        )
        with self.assertRaisesRegex(
            validator.EvidenceError,
            "first presentation regressed by more than 10%",
        ):
            validator.validate_pair_batch(
                "table-first",
                "A",
                [run for run in runs if run.record.batch == "A"],
                "fixed60",
            )

    def test_table_first_accepts_both_gate_boundaries(self) -> None:
        runs = pair_runs(
            gate="table-first",
            reference_presented_ms=250.0 / 1.10,
            candidate_presented_ms=250.0,
        )
        validator.validate_pair_batch(
            "table-first",
            "A",
            [run for run in runs if run.record.batch == "A"],
            "fixed60",
        )

    def test_probe_500_first_uses_235ms_and_trace_slice_limits(self) -> None:
        runs = pair_runs(
            gate="table-first",
            reference_presented_ms=240.0,
            candidate_presented_ms=236.0,
            protocol="probe",
            pair="table-500-first",
        )
        with self.assertRaisesRegex(validator.EvidenceError, "exceeds 235ms"):
            validator.validate_pair_batch(
                "table-500-first",
                "A",
                [run for run in runs if run.record.batch == "A"],
                "fixed60",
            )

        within_first_limit = [
            replace(run, source_to_presented_ms=230.0)
            if run.record.variant == "candidate" else run
            for run in runs
        ]
        excessive_init: list[validator.RunEvidence] = []
        for run in within_first_limit:
            if run.record.variant == "candidate":
                pipeline = dict(run.ui_pipeline)
                pipeline["textLayoutInitLayoutSliceCount"] = 201.0
                excessive_init.append(replace(run, ui_pipeline=pipeline))
            else:
                excessive_init.append(run)
        with self.assertRaisesRegex(validator.EvidenceError, "count exceeds 200"):
            validator.validate_pair_batch(
                "table-500-first",
                "A",
                [run for run in excessive_init if run.record.batch == "A"],
                "fixed60",
            )

    def test_probe_500_horizontal_uses_negative_half_ms_p95(self) -> None:
        runs = pair_runs(
            gate="table-horizontal",
            protocol="probe",
            pair="table-500-horizontal",
        )
        changed = [
            replace(
                run,
                frame_overrun_ms=(-0.49,) if run.record.variant == "candidate" else (0.0,),
            )
            for run in runs
        ]
        with self.assertRaisesRegex(validator.EvidenceError, "probe frameOverrun P95 exceeds -0.5ms"):
            validator.validate_pair_batch(
                "table-500-horizontal",
                "A",
                [run for run in changed if run.record.batch == "A"],
                "fixed60",
            )


if __name__ == "__main__":
    unittest.main()
