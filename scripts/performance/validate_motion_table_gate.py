#!/usr/bin/env python3
"""Fail-closed validation for the Motion/Table release-like Macrobenchmark gate."""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import os
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterable, Sequence


class EvidenceError(RuntimeError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise EvidenceError(message)


def number(value: Any, label: str) -> float:
    require(isinstance(value, (int, float)) and not isinstance(value, bool), f"{label} is not numeric")
    result = float(value)
    require(math.isfinite(result), f"{label} is not finite")
    return result


def integer(value: Any, label: str) -> int:
    result = number(value, label)
    require(result.is_integer(), f"{label} is not an integer")
    return int(result)


def load_json(path: Path) -> dict[str, Any]:
    require(path.is_file(), f"missing JSON evidence: {path}")
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise EvidenceError(f"invalid JSON evidence {path}: {error}") from error
    require(isinstance(value, dict), f"JSON evidence is not an object: {path}")
    return value


def load_json_array(path: Path, label: str) -> list[Any]:
    require(path.is_file(), f"missing JSON evidence: {path}")
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise EvidenceError(f"invalid {label} {path}: {error}") from error
    require(isinstance(value, list), f"{label} is not an array: {path}")
    return value


def exactly_one(paths: Iterable[Path], label: str) -> Path:
    matches = sorted(set(paths))
    require(len(matches) == 1, f"expected exactly one {label}, found {len(matches)}: {matches}")
    return matches[0]


def percentile(values: Sequence[float], fraction: float) -> float:
    require(bool(values), "cannot calculate a percentile from an empty sample")
    ordered = sorted(values)
    index = math.ceil((len(ordered) - 1) * fraction)
    return ordered[index]


def git_bytes(repo: Path, *arguments: str) -> bytes:
    try:
        return subprocess.run(
            ("git", "-C", str(repo), *arguments),
            check=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        ).stdout
    except subprocess.CalledProcessError as error:
        stderr = error.stderr.decode("utf-8", errors="replace")
        raise EvidenceError(f"git {' '.join(arguments)} failed: {stderr}") from error


def source_pathspec(repo: Path, exclude: Path | None) -> list[str]:
    pathspec = ["."]
    if exclude is None:
        return pathspec
    try:
        relative = exclude.resolve().relative_to(repo.resolve())
    except ValueError:
        return pathspec
    relative_text = relative.as_posix()
    if relative_text and relative_text != ".":
        pathspec.extend((f":(exclude){relative_text}", f":(exclude){relative_text}/**"))
    return pathspec


def hash_file(path: Path) -> str:
    digest = hashlib.sha256()
    if path.is_symlink():
        digest.update(b"symlink\0")
        digest.update(os.readlink(path).encode("utf-8", errors="surrogateescape"))
    else:
        with path.open("rb") as stream:
            while chunk := stream.read(1024 * 1024):
                digest.update(chunk)
    return digest.hexdigest()


def capture_source_identity(repo: Path, exclude: Path | None = None) -> dict[str, Any]:
    repo = repo.resolve()
    require((repo / ".git").exists(), f"not a git worktree: {repo}")
    pathspec = source_pathspec(repo, exclude)
    head = git_bytes(repo, "rev-parse", "HEAD").strip()
    status = git_bytes(repo, "status", "--porcelain=v1", "--untracked-files=all", "--", *pathspec)
    diff = git_bytes(repo, "diff", "--binary", "HEAD", "--", *pathspec)
    untracked_raw = git_bytes(repo, "ls-files", "--others", "--exclude-standard", "-z", "--", *pathspec)
    untracked_paths = [
        value.decode("utf-8", errors="surrogateescape")
        for value in untracked_raw.split(b"\0")
        if value
    ]
    untracked: list[dict[str, Any]] = []
    for relative_text in sorted(untracked_paths):
        path = repo / relative_text
        stat = path.lstat()
        untracked.append(
            {
                "path": relative_text,
                "size": stat.st_size,
                "sha256": hash_file(path),
            }
        )
    untracked_json = json.dumps(untracked, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode("utf-8")
    digest = hashlib.sha256()
    for component in (head, status, diff, untracked_json):
        digest.update(len(component).to_bytes(8, byteorder="big"))
        digest.update(component)
    return {
        "sourceIdentity": digest.hexdigest(),
        "head": head.decode("ascii"),
        "status": status,
        "diff": diff,
        "untracked": untracked,
    }


def write_source_identity(snapshot: dict[str, Any], output_dir: Path) -> None:
    output_dir.mkdir(parents=True, exist_ok=True)
    (output_dir / "head.txt").write_text(str(snapshot["head"]) + "\n", encoding="ascii")
    (output_dir / "git-status.txt").write_bytes(snapshot["status"])
    (output_dir / "git-diff-binary.patch").write_bytes(snapshot["diff"])
    (output_dir / "untracked-files.json").write_text(
        json.dumps(snapshot["untracked"], indent=2, ensure_ascii=False, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    (output_dir / "source-identity.sha256").write_text(
        str(snapshot["sourceIdentity"]) + "\n",
        encoding="ascii",
    )


@dataclass(frozen=True)
class ManifestRecord:
    sequence: int
    batch: str
    round: int
    pair: str
    gate: str
    variant: str
    method: str
    run_dir: Path
    git_commit: str
    source_identity: str
    protocol: str = "formal"
    evidence_class: str = "formal"


@dataclass(frozen=True)
class RunEvidence:
    record: ManifestRecord
    frame_cpu_ms: tuple[float, ...]
    frame_overrun_ms: tuple[float, ...]
    memory: dict[str, float]
    source_to_render_p95_ms: float | None
    source_to_presented_ms: float | None
    ui_pipeline: dict[str, float]


REQUIRED_SINGLE_METRICS = (
    "frameCount",
    "frameTimelineActualSliceCount",
    "frameTimelineExpectedSliceCount",
    "frameTimelineSliceCoverage",
    "drawFramesSliceCount",
    "drawFramesP95Ms",
    "drawFramesP99Ms",
    "dequeueBufferSliceCount",
    "dequeueBufferP95Ms",
    "dequeueBufferP99Ms",
    "viewRootSliceCount",
    "viewRootP95Ms",
    "viewRootP99Ms",
    "memoryRssAnonMaxKb",
    "memoryHeapSizeMaxKb",
    "memoryRssAnonLastKb",
    "memoryHeapSizeLastKb",
)
REQUIRED_SAMPLED_METRICS = ("frameDurationCpuMs", "frameOverrunMs")
UI_PIPELINE_METRICS = REQUIRED_SINGLE_METRICS[4:13]
MEMORY_METRICS = REQUIRED_SINGLE_METRICS[13:]
TABLE_LAYOUT_METRICS = (
    "textLayoutInitLayoutSliceCount",
    "measureAndLayoutSliceCount",
    "measureAndLayoutMaxMs",
)
EXPECTED_VARIANT_ORDER = {
    "A": ("reference", "candidate"),
    "B": ("candidate", "reference"),
}
PROTOCOL_ROUNDS = {"formal": 5, "probe": 3}
PROTOCOL_EVIDENCE_CLASS = {"formal": "formal", "probe": "probe-only"}
ATTRIBUTION_VARIANT_ORDER = {
    "A": ("reference", "promotion", "direct"),
    "B": ("direct", "promotion", "reference"),
}
ACTIVE_BAND_PAIRS = {
    "active-band-integrated-1k",
    "active-band-integrated-10k",
    "active-band-draw-10k",
    "active-band-reset-20",
    "active-band-offscreen-reentry-20",
}
PROBE_ACTIVE_BAND_PAIRS = {
    "active-band-integrated-1k",
    "active-band-integrated-10k",
    "active-band-draw-10k",
}
TABLE_PAIRS = {
    "table-500-first",
    "table-500-horizontal",
    "table-500-vertical",
    "table-500-alternating",
    "table-10x50-first",
    "table-10x50-horizontal",
    "table-100x5-first",
    "table-100x5-vertical",
    "table-500-mixed-wrap-first",
    "table-500-mixed-wrap-alternating",
}
PROBE_TABLE_PAIRS = {
    "table-500-first",
    "table-500-horizontal",
    "table-100x5-vertical",
    "table-500-mixed-wrap-first",
}
EXPECTED_PAIR_GATES = {
    "active-band-integrated-1k": "integrated",
    "active-band-integrated-10k": "integrated",
    "active-band-draw-10k": "draw-only",
    "active-band-reset-20": "lifecycle-reset",
    "active-band-offscreen-reentry-20": "lifecycle-reentry",
    "table-500-first": "table-first",
    "table-500-horizontal": "table-horizontal",
    "table-500-vertical": "table-vertical",
    "table-500-alternating": "table-alternating",
    "table-10x50-first": "table-first",
    "table-10x50-horizontal": "table-horizontal",
    "table-100x5-first": "table-first",
    "table-100x5-vertical": "table-vertical",
    "table-500-mixed-wrap-first": "table-first",
    "table-500-mixed-wrap-alternating": "table-alternating",
}


def single_metric(test: dict[str, Any], name: str) -> float:
    metrics = test.get("metrics")
    require(isinstance(metrics, dict), "benchmarkData.metrics is missing")
    metric = metrics.get(name)
    require(isinstance(metric, dict), f"single metric {name} is missing")
    runs = metric.get("runs")
    require(isinstance(runs, list) and len(runs) == 1, f"{name}.runs must contain exactly one iteration")
    return number(runs[0], f"{name}.runs[0]")


def sampled_metric(test: dict[str, Any], name: str) -> tuple[float, ...]:
    metrics = test.get("sampledMetrics")
    require(isinstance(metrics, dict), "benchmarkData.sampledMetrics is missing")
    metric = metrics.get(name)
    require(isinstance(metric, dict), f"sampled metric {name} is missing")
    runs = metric.get("runs")
    require(isinstance(runs, list) and len(runs) == 1, f"{name}.runs must contain exactly one iteration")
    samples = runs[0]
    require(isinstance(samples, list) and samples, f"{name} has no raw samples")
    result = tuple(number(value, f"{name} sample") for value in samples)
    for key in ("P50", "P90", "P95", "P99"):
        number(metric.get(key), f"{name}.{key}")
    return result


def validate_refresh(app: dict[str, Any], refresh: str) -> None:
    require(refresh in ("fixed60", "fixed120"), f"formal refresh mode required, got {refresh}")
    require(integer(app.get("qualificationSchemaVersion"), "qualificationSchemaVersion") >= 2, "stale refresh qualification schema")
    require(app.get("requestedRefreshMode") == refresh, "app refresh mode does not match the run manifest")
    require(app.get("requestedDisplayModeMatched") is True, "requested same-resolution display mode did not match")
    require(app.get("measuredRefreshRateMatchedRequestedMode") is True, "measured refresh rate left requested mode")
    require(integer(app.get("requestedDisplayModeId"), "requestedDisplayModeId") > 0, "requested display mode id is missing")
    require(integer(app.get("virtualDisplayCount"), "virtualDisplayCount") == 0, "virtual display present at measurement end")
    require(integer(app.get("maximumVirtualDisplayCount"), "maximumVirtualDisplayCount") == 0, "virtual display appeared during measurement")
    require(integer(app.get("recordedRefreshFrameCount"), "recordedRefreshFrameCount") > 0, "refresh monitor captured no frames")
    require(integer(app.get("activeRefreshRateSwitchCount"), "activeRefreshRateSwitchCount") == 0, "refresh rate switched during measurement")
    requested_rate = number(app.get("requestedDisplayModeRefreshRateHz"), "requestedDisplayModeRefreshRateHz")
    minimum = number(app.get("activeRefreshRateMinimumHz"), "activeRefreshRateMinimumHz")
    maximum = number(app.get("activeRefreshRateMaximumHz"), "activeRefreshRateMaximumHz")
    last = number(app.get("activeRefreshRateLastHz"), "activeRefreshRateLastHz")
    # Callback cadence remains mandatory diagnostic evidence, but it is not a pass signal.
    # Short/idle scenarios may capture sparse callbacks; exact FrameTimeline coverage and raw
    # frameOverrunMs are the formal frame evidence.
    number(app.get("frameIntervalP50Millis"), "frameIntervalP50Millis")
    if refresh == "fixed60":
        require(all(59.0 <= value <= 61.0 for value in (requested_rate, minimum, maximum, last)), "fixed60 active/requested rate is outside 59..61Hz")
    else:
        require(number(app.get("supportedMaximumRefreshRateHz"), "supportedMaximumRefreshRateHz") >= 118.0, "device has no 120Hz physical mode")
        require(all(118.0 <= value <= 122.0 for value in (requested_rate, minimum, maximum, last)), "fixed120 active/requested rate is outside 118..122Hz")
        high_refresh_fraction = number(app.get("highRefreshFrameFraction"), "highRefreshFrameFraction")
        require(0.95 <= high_refresh_fraction <= 1.0, "fixed120 high-refresh coverage is outside 0.95..1.0")


def validate_display_preflight(path: Path, refresh: str) -> None:
    require(path.is_file(), f"missing display dump: {path}")
    text = path.read_text(encoding="utf-8", errors="replace")
    require(
        not re.search(r"\btype\s*(?:=|:)?\s*VIRTUAL\b", text, re.IGNORECASE),
        "display dump contains a virtual display",
    )
    rates = [
        float(value)
        for groups in re.findall(
            r"(?:fps|refreshRate)\s*[=:]\s*([0-9]+(?:\.[0-9]+)?)|@\s*([0-9]+(?:\.[0-9]+)?)\s*(?:Hz)?",
            text,
            re.IGNORECASE,
        )
        for value in groups
        if value
    ]
    target = 60.0 if refresh == "fixed60" else 120.0
    require(any(abs(rate - target) <= 1.0 for rate in rates), f"display dump exposes no physical mode near {target}Hz")


RECORDED_ATTRIBUTION_COUNTERS = (
    "recordedEligibleFrameCount",
    "recordedFirstFrameDirectCount",
    "recordedDirectAttributionFrameCount",
    "recordedPromotedGenerationCount",
    "recordedPromotionRecordPasses",
    "recordedPostPromotionRecordPasses",
    "recordedSingleUseGenerationCount",
    "recordedReplayAttributedFrameCount",
    "maxRecordedPromotionsPerGeneration",
)


def validate_recorded_attribution(
    app: dict[str, Any],
    expected_mode: str,
    *,
    strict_observer_diagnostic: bool,
) -> dict[str, int]:
    require(
        integer(
            app.get("recordedAttributionSchemaVersion"),
            "recordedAttributionSchemaVersion",
        ) >= 4,
        "Recorded attribution telemetry schema is stale",
    )
    require(
        app.get("recordedAttributionMode") == expected_mode,
        f"Recorded attribution mode is not {expected_mode}",
    )
    counters = {
        name: integer(app.get(name), name)
        for name in RECORDED_ATTRIBUTION_COUNTERS
    }
    require(all(value >= 0 for value in counters.values()), "Recorded attribution counters are negative")
    has_exact_generation_telemetry = app.get(
        "recordedAttributionExactGenerationTelemetry"
    ) is True
    if not strict_observer_diagnostic:
        require(
            not has_exact_generation_telemetry,
            "observer-off frame evidence unexpectedly installed exact generation telemetry",
        )
        return counters
    require(
        has_exact_generation_telemetry,
        "observer-on diagnostic is missing exact backend generation telemetry",
    )
    require(
        integer(
            app.get("totalDisplayListRecordPasses"),
            "totalDisplayListRecordPasses",
        )
        == counters["recordedPromotionRecordPasses"]
        + counters["recordedPostPromotionRecordPasses"],
        "exact generation record counters do not match actual display-list records",
    )

    eligible = counters["recordedEligibleFrameCount"]
    require(eligible > 0, "Recorded attribution diagnostic observed no eligible frames")
    if expected_mode == "promotion":
        promoted = counters["recordedPromotedGenerationCount"]
        require(counters["recordedFirstFrameDirectCount"] > 0, "promotion diagnostic observed no direct first frame")
        require(promoted > 0, "promotion diagnostic promoted no generation")
        require(
            counters["recordedPromotionRecordPasses"] == promoted,
            "promotion diagnostic did not record exactly once per promoted generation",
        )
        require(counters["recordedPostPromotionRecordPasses"] == 0, "promotion diagnostic recorded after promotion")
        require(counters["recordedSingleUseGenerationCount"] == 0, "promotion diagnostic recorded a single-use generation")
        require(counters["recordedReplayAttributedFrameCount"] > 0, "promotion diagnostic replayed no attributed frame")
        require(counters["maxRecordedPromotionsPerGeneration"] <= 1, "promotion diagnostic promoted one generation more than once")
    elif expected_mode == "direct":
        require(
            counters["recordedDirectAttributionFrameCount"] == eligible,
            "direct diagnostic did not attribute every eligible frame directly",
        )
        zero_fields = (
            "recordedPromotedGenerationCount",
            "recordedPromotionRecordPasses",
            "recordedPostPromotionRecordPasses",
            "recordedSingleUseGenerationCount",
            "recordedReplayAttributedFrameCount",
            "maxRecordedPromotionsPerGeneration",
        )
        require(
            all(counters[name] == 0 for name in zero_fields),
            "direct diagnostic unexpectedly recorded, promoted, or replayed",
        )
    else:
        raise EvidenceError(f"unknown Recorded attribution mode: {expected_mode}")
    return counters


def validate_app_result(
    app: dict[str, Any],
    record: ManifestRecord,
    refresh: str,
    *,
    table_telemetry_required: bool = False,
) -> tuple[float | None, float | None]:
    validate_refresh(app, refresh)
    require(app.get("observerEnabled") is False or record.gate.startswith("table-"), "formal frame run must be observer-off")
    expected_backend = "draw-phase-reference" if record.variant == "reference" else "draw-phase-recorded"
    if "backend" in app:
        require(app.get("backend") == expected_backend, f"wrong backend for {record.variant}")
        if expected_backend == "draw-phase-recorded":
            validate_recorded_attribution(
                app,
                "direct" if record.variant == "direct" else "promotion",
                strict_observer_diagnostic=False,
            )

    source_to_render: float | None = None
    source_to_presented: float | None = None
    if record.gate == "integrated":
        target = integer(app.get("targetCharacters"), "targetCharacters")
        expected_target = 1_000 if record.pair.endswith("integrated-1k") else 10_000
        expected_chunk = 1 if expected_target == 1_000 else 16
        expected_interval = 8 if expected_target == 1_000 else 16
        require(target == expected_target, f"wrong integrated target size for {record.pair}")
        require(integer(app.get("chunkSize"), "chunkSize") == expected_chunk, f"wrong integrated chunk size for {record.pair}")
        require(integer(app.get("intervalMillis"), "intervalMillis") == expected_interval, f"wrong integrated interval for {record.pair}")
        require(app.get("autoFollow") is True, "integrated formal scenario must enable Follow")
        require(integer(app.get("receivedSourceLength"), "receivedSourceLength") == target, "stream input lost characters")
        require(integer(app.get("finalSourceLength"), "finalSourceLength") == target, "rendered source lost characters")
        require(integer(app.get("maximumWaitingRequests"), "maximumWaitingRequests") <= 1, "parser wait queue exceeded latest-only bound")
        require(integer(app.get("failedParses"), "failedParses") == 0, "streaming parser reported a failure")
        source_to_render = number(app.get("sourceToRenderP95Ms"), "sourceToRenderP95Ms")
        require(0.0 <= source_to_render <= 100.0, "source-to-render P95 is outside 0..100ms")
        planned_tail = integer(app.get("finalRevealPlannedTailMillis"), "finalRevealPlannedTailMillis")
        require(0 < planned_tail < 600, "planned reveal tail is outside 1..599ms")
        settle_latency = integer(app.get("finalRevealSettleLatencyMillis"), "finalRevealSettleLatencyMillis")
        require(0 <= settle_latency <= 650, "observed reveal settle is outside 0..650ms")
        require(app.get("revealSettledAtResult") is True, "result published before reveal settled")
        require(app.get("finalPhase") == "Completed", "integrated benchmark did not reach Complete")
        final_distance = number(app.get("finalDistanceToEndPx"), "finalDistanceToEndPx")
        require(0.0 <= final_distance <= 1.0, "Follow finished outside the 1px end bound")
        complete_latency = number(
            app.get("completePresentationLatencyMillis"),
            "completePresentationLatencyMillis",
        )
        require(0.0 <= complete_latency <= 100.0, "Complete presentation latency exceeds 100ms")
        require(app.get("completePresentedWhileRevealActive") is True, "Complete was not observed while reveal work remained")
        require(app.get("completeDidNotWaitForReveal") is True, "Complete presentation waited for reveal settlement")
    elif record.gate == "draw-only":
        require(app.get("textRenderingOnly") is True, "draw-only app evidence is missing")
        require(app.get("mode") == "draw-only", "wrong isolated text-rendering mode")
        require(integer(app.get("targetCharacters"), "targetCharacters") == 10_000, "draw-only target is not 10K")
        require(integer(app.get("chunkSize"), "chunkSize") == 16, "draw-only segment size is not 16")
        require(integer(app.get("revealCharacters"), "revealCharacters") == 1_000, "draw-only active tail is not 1K")
    elif record.gate in ("lifecycle-reset", "lifecycle-reentry"):
        require(app.get("textRenderingOnly") is True, "lifecycle app evidence is missing")
        expected_mode = "reset-lifecycle" if record.gate == "lifecycle-reset" else "offscreen-reentry"
        require(app.get("mode") == expected_mode, f"wrong lifecycle mode for {record.gate}")
        require(integer(app.get("targetCharacters"), "targetCharacters") == 10_000, "lifecycle target is not 10K")
        require(integer(app.get("chunkSize"), "chunkSize") == 16, "lifecycle segment size is not 16")
        require(integer(app.get("revealCharacters"), "revealCharacters") == 1_000, "lifecycle active tail is not 1K")
        cycles = integer(app.get("lifecycleCyclesRequested"), "lifecycleCyclesRequested")
        require(cycles == 20, "formal lifecycle scenario must request 20 cycles")
        require(integer(app.get("lifecycleCyclesCompleted"), "lifecycleCyclesCompleted") == cycles, "lifecycle scenario did not complete every cycle")
    elif record.gate.startswith("table-"):
        require(app.get("longTailTable") is True, "table app evidence is missing")
        rows = integer(app.get("rows"), "rows")
        columns = integer(app.get("columns"), "columns")
        if record.pair.startswith("table-10x50-"):
            expected_rows, expected_columns = 10, 50
        elif record.pair.startswith("table-100x5-"):
            expected_rows, expected_columns = 100, 5
        else:
            expected_rows, expected_columns = 50, 10
        require(
            (rows, columns) == (expected_rows, expected_columns),
            f"wrong table fixture for {record.pair}: {rows}x{columns}",
        )
        expected_content_profile = (
            "mixed-wrap" if "-mixed-wrap-" in record.pair else "standard"
        )
        require(
            app.get("contentProfile") == expected_content_profile,
            f"wrong table content profile for {record.pair}",
        )
        require(integer(app.get("cells"), "cells") == rows * columns, "table cell count is inconsistent")
        expected_strategy = "all-rows" if record.variant == "reference" else "visible-rows"
        require(app.get("rowStrategy") == expected_strategy, f"wrong table row strategy for {record.variant}")
        require(
            app.get("tableTelemetryEnabled") is table_telemetry_required,
            "table telemetry mode does not match the evidence role",
        )
        expected_scroll = {
            "table-first": "first-layout",
            "table-horizontal": "horizontal-scroll",
            "table-vertical": "vertical-scroll",
            "table-alternating": "alternating-scroll",
        }[record.gate]
        require(app.get("scrollMode") == expected_scroll, f"wrong table scroll mode for {record.gate}")
        if record.gate == "table-first":
            source_to_presented = number(app.get("sourceToPresentedMs"), "sourceToPresentedMs")
            require(source_to_presented > 0.0, "table first presentation was not measured")
        else:
            top_offset = integer(app.get("topScrollOffsetPx"), "topScrollOffsetPx")
            require(0 <= top_offset <= 1, "table scroll did not begin at the top checkpoint")

        if not table_telemetry_required:
            require(
                integer(
                    app.get("tableQualificationSchemaVersion"),
                    "tableQualificationSchemaVersion",
                ) == 0,
                "observer-off table frame evidence unexpectedly installed telemetry",
            )
            require(
                app.get("requestedRowStrategy") == "unobserved" and
                    app.get("effectiveRowStrategy") == "unobserved",
                "observer-off table frame evidence reported strategy telemetry",
            )
            zero_fields = (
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
            )
            require(
                all(integer(app.get(name), name) == 0 for name in zero_fields),
                "observer-off table frame evidence reported telemetry counters",
            )
            sentinel_fields = (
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
            )
            require(
                all(integer(app.get(name), name) == -1 for name in sentinel_fields),
                "observer-off table frame evidence reported per-cell telemetry",
            )
            if record.gate in ("table-vertical", "table-alternating"):
                maximum = integer(app.get("verticalScrollMaximumPx"), "verticalScrollMaximumPx")
                middle = integer(app.get("middleScrollOffsetPx"), "middleScrollOffsetPx")
                end = integer(app.get("endScrollOffsetPx"), "endScrollOffsetPx")
                require(maximum > 0, "table vertical scroll has no measured extent")
                require(abs(middle - maximum // 2) <= 1, "table vertical coverage missed the middle checkpoint")
                require(abs(end - maximum) <= 1, "table vertical coverage missed the end checkpoint")
            return source_to_render, source_to_presented

        require(
            integer(
                app.get("tableQualificationSchemaVersion"),
                "tableQualificationSchemaVersion",
            ) >= 2,
            "table qualification telemetry schema is stale",
        )
        expected_internal_strategy = "AllRows" if record.variant == "reference" else "VisibleRows"
        require(app.get("requestedRowStrategy") == expected_internal_strategy, "table requested strategy was not captured")
        require(app.get("effectiveRowStrategy") == expected_internal_strategy, "table strategy was not frozen for the measured session")
        total_compositions = integer(app.get("tableCellCompositionCount"), "tableCellCompositionCount")
        total_layouts = integer(app.get("tableCellLayoutCount"), "tableCellLayoutCount")
        require(total_compositions > 0, "table composed no cells")
        require(total_layouts > 0, "table laid out no cells")
        first_compositions = integer(
            app.get("tableCellFirstCompositionCount"),
            "tableCellFirstCompositionCount",
        )
        repeat_compositions = integer(
            app.get("tableCellRepeatCompositionCount"),
            "tableCellRepeatCompositionCount",
        )
        first_layouts = integer(
            app.get("tableCellFirstLayoutCount"),
            "tableCellFirstLayoutCount",
        )
        relayouts = integer(app.get("tableCellRelayoutCount"), "tableCellRelayoutCount")
        require(first_compositions > 0 and repeat_compositions >= 0, "table composition attribution is invalid")
        require(first_layouts > 0 and relayouts >= 0, "table layout attribution is invalid")
        require(
            first_compositions + repeat_compositions == total_compositions,
            "table composition attribution does not reconcile with the total",
        )
        require(
            first_layouts + relayouts == total_layouts,
            "table layout attribution does not reconcile with the total",
        )
        batch_measures = integer(app.get("tableBatchMeasureCount"), "tableBatchMeasureCount")
        batched_cells = integer(
            app.get("tableBatchedCellMeasureCount"),
            "tableBatchedCellMeasureCount",
        )
        batch_verifications = integer(
            app.get("tableBatchVerificationCount"),
            "tableBatchVerificationCount",
        )
        batch_mismatches = integer(
            app.get("tableBatchExactMismatchCount"),
            "tableBatchExactMismatchCount",
        )
        fallback_measures = integer(
            app.get("tableFallbackCellMeasureCount"),
            "tableFallbackCellMeasureCount",
        )
        require(batch_measures > 0, "VisibleRows diagnostic observed no batched table measure")
        require(batched_cells > 0, "VisibleRows diagnostic measured no batched cells")
        require(batch_verifications > 0, "VisibleRows diagnostic performed no exact verification")
        require(batch_mismatches == 0, "VisibleRows diagnostic found an exact measure mismatch")
        require(fallback_measures >= 0, "VisibleRows fallback measure count is negative")
        first_row = integer(app.get("accessedFirstRow"), "accessedFirstRow")
        last_row = integer(app.get("accessedLastRow"), "accessedLastRow")
        first_column = integer(app.get("accessedFirstColumn"), "accessedFirstColumn")
        last_column = integer(app.get("accessedLastColumn"), "accessedLastColumn")
        require(0 <= first_row <= last_row < rows, "table accessed row bounds are invalid")
        require(0 <= first_column <= last_column < columns, "table accessed column bounds are invalid")
        if record.variant == "candidate":
            require(integer(app.get("rowWindowFallbackFrames"), "rowWindowFallbackFrames") >= 1, "VisibleRows did not exercise safe first-frame fallback")
            require(integer(app.get("rowWindowFallbackCount"), "rowWindowFallbackCount") >= 1, "VisibleRows fallback transition was not recorded")
            peak_rows = integer(app.get("rowWindowPeakRows"), "rowWindowPeakRows")
            require(0 < peak_rows <= rows, "VisibleRows peak materialized row count is invalid")
        if record.gate in ("table-horizontal", "table-alternating"):
            require(first_column == 0, "table horizontal coverage did not include the first column")
            require(
                last_column == columns - 1,
                "table horizontal coverage did not reach the last column",
            )
            start_last_column = integer(
                app.get("horizontalStartLastColumn"),
                "horizontalStartLastColumn",
            )
            new_columns = integer(app.get("horizontalNewColumns"), "horizontalNewColumns")
            composition_delta = integer(
                app.get("horizontalCellCompositionDelta"),
                "horizontalCellCompositionDelta",
            )
            layout_delta = integer(
                app.get("horizontalCellLayoutDelta"),
                "horizontalCellLayoutDelta",
            )
            materialized_rows = integer(
                app.get("horizontalMaterializedRowsPerNewColumn"),
                "horizontalMaterializedRowsPerNewColumn",
            )
            require(
                0 <= start_last_column < last_column,
                "table horizontal baseline column is invalid",
            )
            require(
                new_columns == last_column - start_last_column,
                "table horizontal new-column count is inconsistent",
            )
            require(composition_delta > 0, "new columns composed no table cells")
            require(layout_delta > 0, "new columns laid out no table cells")
            require(
                materialized_rows == math.ceil(composition_delta / new_columns),
                "materialized row count does not match the new-column composition delta",
            )
            new_first_compositions = integer(
                app.get("horizontalNewCellFirstCompositionCount"),
                "horizontalNewCellFirstCompositionCount",
            )
            new_first_layouts = integer(
                app.get("horizontalNewCellFirstLayoutCount"),
                "horizontalNewCellFirstLayoutCount",
            )
            new_cell_relayouts = integer(
                app.get("horizontalNewCellRelayoutCount"),
                "horizontalNewCellRelayoutCount",
            )
            existing_cell_relayouts = integer(
                app.get("horizontalExistingCellRelayoutCount"),
                "horizontalExistingCellRelayoutCount",
            )
            retained_cells = integer(
                app.get("horizontalRetainedCellCountAfterScroll"),
                "horizontalRetainedCellCountAfterScroll",
            )
            require(new_first_compositions > 0, "horizontal scroll observed no first composition for new cells")
            require(new_first_layouts > 0, "horizontal scroll observed no first layout for new cells")
            require(new_cell_relayouts >= 0 and existing_cell_relayouts >= 0, "horizontal relayout attribution is negative")
            require(0 <= retained_cells <= rows * columns, "horizontal retained-cell count is invalid")
            require(
                retained_cells <= integer(app.get("tableCellActiveCount"), "tableCellActiveCount"),
                "horizontal retained-cell count exceeds the final active window",
            )
            require(
                new_first_compositions <= new_columns * materialized_rows,
                "new-cell first composition exceeded the materialized row window",
            )
            require(
                new_first_layouts <= new_columns * materialized_rows,
                "new-cell first layout exceeded the materialized row window",
            )
            require(
                new_first_layouts <= new_first_compositions,
                "new-cell first layout exceeded first composition attribution",
            )
            require(
                layout_delta ==
                    new_first_layouts + new_cell_relayouts + existing_cell_relayouts,
                "horizontal relayout attribution does not reconcile with the layout delta",
            )
            if record.variant == "candidate" and rows > 10:
                require(
                    materialized_rows < rows,
                    "VisibleRows horizontally materialized every table row",
                )
        else:
            horizontal_v2_fields = (
                "horizontalNewCellFirstCompositionCount",
                "horizontalNewCellFirstLayoutCount",
                "horizontalNewCellRelayoutCount",
                "horizontalExistingCellRelayoutCount",
                "horizontalRetainedCellCountAfterScroll",
            )
            require(
                all(integer(app.get(name), name) == -1 for name in horizontal_v2_fields),
                "non-horizontal table scenario reported horizontal telemetry",
            )

        if record.gate in ("table-vertical", "table-alternating"):
            maximum = integer(
                app.get("verticalScrollMaximumPx"),
                "verticalScrollMaximumPx",
            )
            middle = integer(app.get("middleScrollOffsetPx"), "middleScrollOffsetPx")
            end = integer(app.get("endScrollOffsetPx"), "endScrollOffsetPx")
            require(maximum > 0, "table vertical scroll has no measured extent")
            require(
                abs(middle - maximum // 2) <= 1,
                "table vertical coverage missed the middle checkpoint",
            )
            require(
                abs(end - maximum) <= 1,
                "table vertical coverage missed the end checkpoint",
            )
            require(first_row == 0, "table vertical coverage did not include the first row")
            require(
                last_row == rows - 1,
                "table vertical coverage did not reach the last row",
            )
    else:
        raise EvidenceError(f"unknown gate type: {record.gate}")
    return source_to_render, source_to_presented


def validate_instrumentation_output(run_dir: Path) -> None:
    stdout_path = run_dir / "instrumentation.txt"
    require(stdout_path.is_file(), f"missing instrumentation output: {stdout_path}")
    stdout = stdout_path.read_text(encoding="utf-8", errors="replace")
    require(
        "OK (1 test)" in stdout and "INSTRUMENTATION_CODE: -1" in stdout,
        f"instrumentation did not finish cleanly: {stdout_path}",
    )
    require(
        "FAILURES!!!" not in stdout and "INSTRUMENTATION_FAILED" not in stdout,
        f"instrumentation reported a failure: {stdout_path}",
    )


def validate_run(root: Path, record: ManifestRecord, refresh: str) -> RunEvidence:
    run_dir = record.run_dir
    require(run_dir.is_dir(), f"missing run directory: {run_dir}")
    source_after_path = run_dir / "source-identity-after.txt"
    require(source_after_path.is_file(), f"missing per-run source identity check: {source_after_path}")
    require(
        source_after_path.read_text(encoding="utf-8").strip() == record.source_identity,
        f"per-run source identity mismatch: {run_dir}",
    )
    validate_instrumentation_output(run_dir)

    app = load_json(run_dir / "app-result.json")
    source_to_render, source_to_presented = validate_app_result(app, record, refresh)
    benchmark_path = exactly_one(run_dir.rglob("*benchmarkData.json"), "benchmarkData JSON")
    benchmark = load_json(benchmark_path)
    tests = benchmark.get("benchmarks")
    require(isinstance(tests, list) and len(tests) == 1 and isinstance(tests[0], dict), "benchmarkData must contain exactly one test")
    test = tests[0]
    require(record.method in str(test.get("name", "")), "benchmarkData test does not match the requested method")
    require(integer(test.get("repeatIterations"), "repeatIterations") == 1, "each invocation must contain exactly one iteration")

    context = benchmark.get("context")
    require(isinstance(context, dict), "benchmarkData context is missing")
    build = context.get("build")
    require(isinstance(build, dict), "benchmarkData build context is missing")
    version = build.get("version")
    require(isinstance(version, dict) and integer(version.get("sdk"), "device SDK") >= 31, "exact FrameTimeline gate requires API 31+")
    require(context.get("cpuLocked") is True, "AndroidX benchmark did not confirm a locked CPU clock")
    payload = context.get("payload")
    require(isinstance(payload, dict), "benchmarkData payload is missing")
    expected_payload = {
        "batch": record.batch,
        "round": str(record.round),
        "pair": record.pair,
        "gate": record.gate,
        "variant": record.variant,
        "method": record.method,
        "refresh": refresh,
        "gitCommit": record.git_commit,
        "sourceIdentity": record.source_identity,
        "protocol": record.protocol,
        "evidenceClass": record.evidence_class,
    }
    for key, value in expected_payload.items():
        require(payload.get(key) == value, f"benchmark payload mismatch for {key}")

    for metric_name in REQUIRED_SINGLE_METRICS:
        single_metric(test, metric_name)
    frame_cpu = sampled_metric(test, "frameDurationCpuMs")
    frame_overrun = sampled_metric(test, "frameOverrunMs")
    frame_count = integer(single_metric(test, "frameCount"), "frameCount")
    require(frame_count > 0, "FrameTimingMetric produced zero matched frames")
    require(len(frame_cpu) == frame_count, "frameDurationCpuMs raw coverage does not match frameCount")
    require(len(frame_overrun) == frame_count, "frameOverrunMs raw coverage does not match frameCount")
    actual_count = integer(single_metric(test, "frameTimelineActualSliceCount"), "frameTimelineActualSliceCount")
    expected_count = integer(single_metric(test, "frameTimelineExpectedSliceCount"), "frameTimelineExpectedSliceCount")
    require(actual_count >= frame_count and expected_count >= frame_count, "FrameTimeline slices do not cover every exact FrameTiming sample")
    coverage = single_metric(test, "frameTimelineSliceCoverage")
    require(0.95 <= coverage <= 1.0, "actual/expected FrameTimeline slice coverage is outside 0.95..1.0")
    ui_pipeline = {name: single_metric(test, name) for name in UI_PIPELINE_METRICS}
    for prefix in ("drawFrames", "dequeueBuffer", "viewRoot"):
        count = integer(ui_pipeline[f"{prefix}SliceCount"], f"{prefix}SliceCount")
        p95 = ui_pipeline[f"{prefix}P95Ms"]
        p99 = ui_pipeline[f"{prefix}P99Ms"]
        require(count >= 3, f"{prefix} Perfetto slice samples are insufficient")
        require(0.0 <= p95 <= p99, f"{prefix} Perfetto percentiles are invalid")
    if record.gate.startswith("table-"):
        ui_pipeline.update({name: single_metric(test, name) for name in TABLE_LAYOUT_METRICS})
        init_layout_count = integer(
            ui_pipeline["textLayoutInitLayoutSliceCount"],
            "textLayoutInitLayoutSliceCount",
        )
        measure_count = integer(
            ui_pipeline["measureAndLayoutSliceCount"],
            "measureAndLayoutSliceCount",
        )
        require(init_layout_count >= 0, "TextLayout:initLayout slice count is negative")
        require(measure_count > 0, "measureAndLayout Perfetto slices are missing")
        require(ui_pipeline["measureAndLayoutMaxMs"] > 0.0, "measureAndLayout maximum is missing")
        if record.gate in ("table-first", "table-horizontal"):
            require(init_layout_count > 0, "TextLayout:initLayout Perfetto slices are missing")

    profiler_outputs = test.get("profilerOutputs")
    require(isinstance(profiler_outputs, list), "benchmarkData profilerOutputs is missing")
    perfetto_names = [
        str(output.get("filename"))
        for output in profiler_outputs
        if isinstance(output, dict) and output.get("type") == "PerfettoTrace"
    ]
    require(bool(perfetto_names), "benchmarkData does not reference a Perfetto trace")
    evidence_files = {path.name for path in run_dir.rglob("*") if path.is_file()}
    require(all(Path(name).name in evidence_files for name in perfetto_names), "referenced Perfetto trace was not pulled")

    memory = {name: single_metric(test, name) for name in MEMORY_METRICS}
    require(all(value > 0.0 for value in memory.values()), "memory Max/Last evidence must be positive")
    return RunEvidence(
        record=record,
        frame_cpu_ms=frame_cpu,
        frame_overrun_ms=frame_overrun,
        memory=memory,
        source_to_render_p95_ms=source_to_render,
        source_to_presented_ms=source_to_presented,
        ui_pipeline=ui_pipeline,
    )


def validate_recorded_diagnostic(
    run_dir: Path,
    refresh: str,
    method: str,
    git_commit: str,
    source_identity: str,
    protocol: str = "formal",
    evidence_class: str = "formal",
    attribution_mode: str = "promotion",
) -> dict[str, Any]:
    require(run_dir.is_dir(), f"missing diagnostic run directory: {run_dir}")
    source_after_path = run_dir / "source-identity-after.txt"
    require(source_after_path.is_file(), f"missing diagnostic source identity check: {source_after_path}")
    require(
        source_after_path.read_text(encoding="utf-8").strip() == source_identity,
        "diagnostic source identity mismatch",
    )
    validate_instrumentation_output(run_dir)
    app = load_json(run_dir / "app-result.json")
    validate_refresh(app, refresh)
    require(app.get("textRenderingOnly") is True, "diagnostic is not text-rendering-only")
    require(app.get("mode") == "draw-only", "diagnostic did not use draw-only mode")
    require(app.get("backend") == "draw-phase-recorded", "diagnostic did not use Recorded backend")
    require(app.get("observerEnabled") is True, "diagnostic observer was not enabled")
    attribution = validate_recorded_attribution(
        app,
        attribution_mode,
        strict_observer_diagnostic=True,
    )
    require(integer(app.get("recordedTelemetrySchemaVersion"), "recordedTelemetrySchemaVersion") >= 1, "recorded telemetry schema is stale")

    total_records = integer(app.get("totalDisplayListRecordPasses"), "totalDisplayListRecordPasses")
    total_replays = integer(app.get("totalDisplayListReplayPasses"), "totalDisplayListReplayPasses")
    total_clears = integer(app.get("totalDisplayListClearPasses"), "totalDisplayListClearPasses")
    if attribution_mode == "promotion":
        require(total_records > 0, "Recorded backend produced no display-list record")
        require(total_replays > 0, "Recorded backend produced no display-list replay")
        require(total_clears == 1, "Recorded backend did not clear its completed display list exactly once")
        require(integer(app.get("maxDisplayListClearPasses"), "maxDisplayListClearPasses") == 1, "completion clear was not a single pass")
    else:
        require(total_records == 0, "direct attribution unexpectedly recorded a display list")
        require(total_replays == 0, "direct attribution unexpectedly replayed a display list")
        require(total_clears == 0, "direct attribution unexpectedly cleared a display list")
        require(integer(app.get("maxDisplayListClearPasses"), "maxDisplayListClearPasses") == 0, "direct attribution reported a display-list clear")
    require(integer(app.get("alphaOnlyCompositionCount"), "alphaOnlyCompositionCount") == 0, "alpha-only frames caused composition")
    require(integer(app.get("alphaOnlyLayoutCount"), "alphaOnlyLayoutCount") == 0, "alpha-only frames caused layout")
    require(
        integer(
            app.get("recordedUnattributedReplayPasses"),
            "recordedUnattributedReplayPasses",
        ) == 0,
        "Recorded backend replayed an unattributed or stale display list",
    )
    layouts_with_records = integer(app.get("layoutsWithDisplayListRecords"), "layoutsWithDisplayListRecords")
    max_band_area = integer(app.get("maxRecordedBandAreaPx"), "maxRecordedBandAreaPx")
    max_layout_area = integer(app.get("maxRecordedLayoutAreaPx"), "maxRecordedLayoutAreaPx")
    total_band_area = integer(app.get("totalRecordedBandAreaPx"), "totalRecordedBandAreaPx")
    total_layout_area = integer(app.get("totalRecordedLayoutAreaPx"), "totalRecordedLayoutAreaPx")
    max_band_ratio = number(app.get("maxRecordedBandToLayoutRatio"), "maxRecordedBandToLayoutRatio")
    aggregate_band_ratio = number(app.get("recordedBandToLayoutAreaRatio"), "recordedBandToLayoutAreaRatio")
    if attribution_mode == "promotion":
        require(layouts_with_records > 0, "diagnostic observed no recorded layout")
        require(0 < max_band_area <= max_layout_area, "recorded band maximum area is invalid")
        require(0 < total_band_area <= total_layout_area, "recorded band total area is invalid")
        require(0.0 < max_band_ratio <= 1.0, "recorded band maximum ratio is invalid")
        require(0.0 < aggregate_band_ratio <= 1.0, "recorded band aggregate ratio is invalid")
    else:
        require(layouts_with_records == 0, "direct attribution reported a recorded layout")
        require(max_band_area == 0 and total_band_area == 0, "direct attribution reported a recorded band")
        require(max_band_ratio == 0.0 and aggregate_band_ratio == 0.0, "direct attribution reported a recorded-band ratio")
    require(app.get("revealSettledAtResult") is True, "diagnostic ended before reveal settled")

    benchmark_path = exactly_one(run_dir.rglob("*benchmarkData.json"), "diagnostic benchmarkData JSON")
    benchmark = load_json(benchmark_path)
    tests = benchmark.get("benchmarks")
    require(isinstance(tests, list) and len(tests) == 1 and isinstance(tests[0], dict), "diagnostic benchmarkData must contain exactly one test")
    test = tests[0]
    require(method in str(test.get("name", "")), "diagnostic benchmarkData test does not match the requested method")
    require(integer(test.get("repeatIterations"), "repeatIterations") == 1, "diagnostic must contain exactly one iteration")
    context = benchmark.get("context")
    require(isinstance(context, dict), "diagnostic benchmarkData context is missing")
    require(context.get("cpuLocked") is True, "diagnostic benchmark did not confirm a locked CPU clock")
    payload = context.get("payload")
    require(isinstance(payload, dict), "diagnostic benchmarkData payload is missing")
    expected_payload = {
        "diagnostic": f"active-band-recorded-10k-{attribution_mode}-observer-on",
        "method": method,
        "refresh": refresh,
        "gitCommit": git_commit,
        "sourceIdentity": source_identity,
        "protocol": protocol,
        "evidenceClass": evidence_class,
    }
    for key, value in expected_payload.items():
        require(payload.get(key) == value, f"diagnostic benchmark payload mismatch for {key}")

    return {
        "status": "DIAGNOSTIC_VALIDATED",
        "refreshMode": refresh,
        "method": method,
        "gitCommit": git_commit,
        "sourceIdentity": source_identity,
        "protocol": protocol,
        "evidenceClass": evidence_class,
        "recordedAttributionMode": attribution_mode,
        "recordedEligibleFrameCount": attribution["recordedEligibleFrameCount"],
        "totalDisplayListRecordPasses": total_records,
        "totalDisplayListReplayPasses": total_replays,
        "totalDisplayListClearPasses": total_clears,
        "maxRecordedBandToLayoutRatio": max_band_ratio,
    }


def validate_required_diagnostic(
    root: Path,
    refresh: str,
    git_commit: str,
    source_identity: str,
    protocol: str,
    evidence_class: str,
) -> dict[str, Any]:
    manifest_path = root / "diagnostic-manifest.tsv"
    require(manifest_path.is_file(), f"missing required diagnostic manifest: {manifest_path}")
    with manifest_path.open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    expected_modes = {"promotion"} if protocol == "formal" else {"promotion", "direct"}
    require(len(rows) == len(expected_modes), "required diagnostic manifest has the wrong run count")
    required_fields = {
        "method", "run_dir", "summary_path", "attribution_mode", "git_commit",
        "source_identity", "protocol", "evidence_class",
    }
    require(all(required_fields.issubset(row) for row in rows), "required diagnostic manifest schema is incomplete")
    require({row["attribution_mode"] for row in rows} == expected_modes, "required diagnostic attribution modes are incomplete")
    root_resolved = root.resolve()
    summaries: dict[str, dict[str, Any]] = {}
    expected_methods = {
        "promotion": "drawOnly_tenK_recordedDraw_observerOnDiagnostic",
        "direct": "drawOnly_tenK_recordedDrawDirect_observerOnDiagnostic",
    }
    for row in rows:
        mode = row["attribution_mode"]
        method = row["method"]
        require(method == expected_methods[mode], f"required {mode} diagnostic uses the wrong method")
        require(row["git_commit"] == git_commit, "required diagnostic git commit mismatch")
        require(row["source_identity"] == source_identity, "required diagnostic source identity mismatch")
        require(row["protocol"] == protocol, "required diagnostic protocol mismatch")
        require(row["evidence_class"] == evidence_class, "required diagnostic evidence class mismatch")
        relative = Path(row["run_dir"])
        summary_relative = Path(row["summary_path"])
        require(not relative.is_absolute(), "diagnostic run_dir must be relative")
        require(not summary_relative.is_absolute(), "diagnostic summary_path must be relative")
        run_dir = (root / relative).resolve()
        summary_path = (root / summary_relative).resolve()
        require(run_dir == root_resolved or root_resolved in run_dir.parents, "diagnostic run_dir escapes evidence root")
        require(summary_path == root_resolved or root_resolved in summary_path.parents, "diagnostic summary_path escapes evidence root")
        summary = validate_recorded_diagnostic(
            run_dir=run_dir,
            refresh=refresh,
            method=method,
            git_commit=git_commit,
            source_identity=source_identity,
            protocol=protocol,
            evidence_class=evidence_class,
            attribution_mode=mode,
        )
        require(load_json(summary_path) == summary, "diagnostic summary does not match its raw manifest/artifacts")
        summaries[mode] = summary
    return {
        "status": "DIAGNOSTICS_VALIDATED",
        "protocol": protocol,
        "evidenceClass": evidence_class,
        "diagnostics": summaries,
    }


def validate_table_diagnostic(
    run_dir: Path,
    refresh: str,
    pair: str,
    gate: str,
    method: str,
    git_commit: str,
    source_identity: str,
    protocol: str,
    evidence_class: str,
) -> dict[str, Any]:
    require(run_dir.is_dir(), f"missing table diagnostic run directory: {run_dir}")
    source_after_path = run_dir / "source-identity-after.txt"
    require(source_after_path.is_file(), f"missing table diagnostic source identity check: {source_after_path}")
    require(
        source_after_path.read_text(encoding="utf-8").strip() == source_identity,
        "table diagnostic source identity mismatch",
    )
    validate_instrumentation_output(run_dir)
    record = ManifestRecord(
        sequence=0,
        batch="diagnostic",
        round=0,
        pair=pair,
        gate=gate,
        variant="candidate",
        method=method,
        run_dir=run_dir,
        git_commit=git_commit,
        source_identity=source_identity,
        protocol=protocol,
        evidence_class=evidence_class,
    )
    app = load_json(run_dir / "app-result.json")
    validate_app_result(
        app,
        record,
        refresh,
        table_telemetry_required=True,
    )

    benchmark_path = exactly_one(run_dir.rglob("*benchmarkData.json"), "table diagnostic benchmarkData JSON")
    benchmark = load_json(benchmark_path)
    tests = benchmark.get("benchmarks")
    require(isinstance(tests, list) and len(tests) == 1 and isinstance(tests[0], dict), "table diagnostic benchmarkData must contain exactly one test")
    test = tests[0]
    require(method in str(test.get("name", "")), "table diagnostic benchmarkData test does not match the requested method")
    require(integer(test.get("repeatIterations"), "repeatIterations") == 1, "table diagnostic must contain exactly one iteration")
    context = benchmark.get("context")
    require(isinstance(context, dict), "table diagnostic benchmarkData context is missing")
    require(context.get("cpuLocked") is True, "table diagnostic did not confirm a locked CPU clock")
    payload = context.get("payload")
    require(isinstance(payload, dict), "table diagnostic benchmarkData payload is missing")
    expected_payload = {
        "diagnostic": f"table-{pair}-telemetry-on",
        "pair": pair,
        "gate": gate,
        "method": method,
        "refresh": refresh,
        "gitCommit": git_commit,
        "sourceIdentity": source_identity,
        "protocol": protocol,
        "evidenceClass": evidence_class,
    }
    for key, value in expected_payload.items():
        require(payload.get(key) == value, f"table diagnostic payload mismatch for {key}")
    for metric_name in UI_PIPELINE_METRICS + TABLE_LAYOUT_METRICS:
        single_metric(test, metric_name)
    require(
        integer(single_metric(test, "measureAndLayoutSliceCount"), "measureAndLayoutSliceCount") > 0,
        "table diagnostic has no measureAndLayout slices",
    )
    profiler_outputs = test.get("profilerOutputs")
    require(isinstance(profiler_outputs, list), "table diagnostic profilerOutputs is missing")
    perfetto_names = [
        str(output.get("filename"))
        for output in profiler_outputs
        if isinstance(output, dict) and output.get("type") == "PerfettoTrace"
    ]
    require(bool(perfetto_names), "table diagnostic does not reference a Perfetto trace")
    evidence_files = {path.name for path in run_dir.rglob("*") if path.is_file()}
    require(all(Path(name).name in evidence_files for name in perfetto_names), "table diagnostic Perfetto trace was not pulled")
    return {
        "status": "TABLE_DIAGNOSTIC_VALIDATED",
        "pair": pair,
        "gate": gate,
        "method": method,
        "refreshMode": refresh,
        "gitCommit": git_commit,
        "sourceIdentity": source_identity,
        "protocol": protocol,
        "evidenceClass": evidence_class,
        "tableQualificationSchemaVersion": integer(
            app.get("tableQualificationSchemaVersion"),
            "tableQualificationSchemaVersion",
        ),
        "rowWindowPeakRows": integer(app.get("rowWindowPeakRows"), "rowWindowPeakRows"),
        "tableCellFirstLayoutCount": integer(
            app.get("tableCellFirstLayoutCount"),
            "tableCellFirstLayoutCount",
        ),
        "tableCellRelayoutCount": integer(app.get("tableCellRelayoutCount"), "tableCellRelayoutCount"),
        "horizontalNewCellFirstLayoutCount": integer(
            app.get("horizontalNewCellFirstLayoutCount"),
            "horizontalNewCellFirstLayoutCount",
        ),
        "horizontalNewCellRelayoutCount": integer(
            app.get("horizontalNewCellRelayoutCount"),
            "horizontalNewCellRelayoutCount",
        ),
        "horizontalExistingCellRelayoutCount": integer(
            app.get("horizontalExistingCellRelayoutCount"),
            "horizontalExistingCellRelayoutCount",
        ),
        "horizontalRetainedCellCountAfterScroll": integer(
            app.get("horizontalRetainedCellCountAfterScroll"),
            "horizontalRetainedCellCountAfterScroll",
        ),
        "tableBatchMeasureCount": integer(app.get("tableBatchMeasureCount"), "tableBatchMeasureCount"),
        "tableBatchedCellMeasureCount": integer(
            app.get("tableBatchedCellMeasureCount"),
            "tableBatchedCellMeasureCount",
        ),
        "tableBatchVerificationCount": integer(
            app.get("tableBatchVerificationCount"),
            "tableBatchVerificationCount",
        ),
        "tableBatchExactMismatchCount": integer(
            app.get("tableBatchExactMismatchCount"),
            "tableBatchExactMismatchCount",
        ),
        "tableFallbackCellMeasureCount": integer(
            app.get("tableFallbackCellMeasureCount"),
            "tableFallbackCellMeasureCount",
        ),
    }


def validate_required_table_diagnostics(
    root: Path,
    refresh: str,
    git_commit: str,
    source_identity: str,
    protocol: str,
    evidence_class: str,
) -> dict[str, Any]:
    manifest_path = root / "table-diagnostic-manifest.tsv"
    require(manifest_path.is_file(), f"missing required table diagnostic manifest: {manifest_path}")
    with manifest_path.open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    expected = {
        "table-500-first": (
            "table-first",
            "table500_visibleRows_sourceToPresented_observerOnDiagnostic",
        ),
        "table-500-horizontal": (
            "table-horizontal",
            "table500_visibleRows_horizontalScroll_observerOnDiagnostic",
        ),
    }
    require(len(rows) == len(expected), "required table diagnostic manifest has the wrong run count")
    required_fields = {
        "pair", "gate", "method", "run_dir", "summary_path", "git_commit",
        "source_identity", "protocol", "evidence_class",
    }
    require(all(required_fields.issubset(row) for row in rows), "required table diagnostic manifest schema is incomplete")
    require({row["pair"] for row in rows} == set(expected), "required table diagnostic pairs are incomplete")
    root_resolved = root.resolve()
    summaries: dict[str, dict[str, Any]] = {}
    for row in rows:
        pair = row["pair"]
        expected_gate, expected_method = expected[pair]
        require(row["gate"] == expected_gate and row["method"] == expected_method, f"required {pair} table diagnostic uses the wrong scenario")
        require(row["git_commit"] == git_commit, "required table diagnostic git commit mismatch")
        require(row["source_identity"] == source_identity, "required table diagnostic source identity mismatch")
        require(row["protocol"] == protocol, "required table diagnostic protocol mismatch")
        require(row["evidence_class"] == evidence_class, "required table diagnostic evidence class mismatch")
        relative = Path(row["run_dir"])
        summary_relative = Path(row["summary_path"])
        require(not relative.is_absolute() and not summary_relative.is_absolute(), "table diagnostic paths must be relative")
        run_dir = (root / relative).resolve()
        summary_path = (root / summary_relative).resolve()
        require(run_dir == root_resolved or root_resolved in run_dir.parents, "table diagnostic run_dir escapes evidence root")
        require(summary_path == root_resolved or root_resolved in summary_path.parents, "table diagnostic summary_path escapes evidence root")
        summary = validate_table_diagnostic(
            run_dir=run_dir,
            refresh=refresh,
            pair=pair,
            gate=row["gate"],
            method=row["method"],
            git_commit=git_commit,
            source_identity=source_identity,
            protocol=protocol,
            evidence_class=evidence_class,
        )
        require(load_json(summary_path) == summary, "table diagnostic summary does not match raw artifacts")
        summaries[pair] = summary
    return {
        "status": "TABLE_DIAGNOSTICS_VALIDATED",
        "protocol": protocol,
        "evidenceClass": evidence_class,
        "diagnostics": summaries,
    }


def validate_attribution_batch_metrics(
    pair: str,
    batch: str,
    variants: dict[str, Sequence[RunEvidence]],
) -> dict[str, Any]:
    require(
        all(len(variants.get(variant, ())) == 3 for variant in ("reference", "promotion", "direct")),
        f"{pair} attribution batch {batch} is incomplete",
    )

    def probe_percentile(variant: str, metric: str, fraction: float) -> float:
        return percentile([run.ui_pipeline[metric] for run in variants[variant]], fraction)

    reference_view_root_p95 = probe_percentile("reference", "viewRootP95Ms", 0.95)
    promotion_draw_frames_p95 = probe_percentile("promotion", "drawFramesP95Ms", 0.95)
    direct_draw_frames_p95 = probe_percentile("direct", "drawFramesP95Ms", 0.95)
    direct_view_root_p95 = probe_percentile("direct", "viewRootP95Ms", 0.95)
    require(
        direct_draw_frames_p95 <= promotion_draw_frames_p95 * 0.70,
        f"{pair} attribution batch {batch} direct DrawFrames P95 did not improve promotion by 30%",
    )
    require(
        direct_view_root_p95 <= reference_view_root_p95 + 1.0,
        f"{pair} attribution batch {batch} direct ViewRoot P95 exceeds Reference +1ms",
    )
    return {
        "referenceViewRootP95Ms": reference_view_root_p95,
        "promotionDrawFramesP95Ms": promotion_draw_frames_p95,
        "directDrawFramesP95Ms": direct_draw_frames_p95,
        "directViewRootP95Ms": direct_view_root_p95,
        "dequeueBufferDiagnostic": {
            variant: {
                "p95Ms": probe_percentile(variant, "dequeueBufferP95Ms", 0.95),
                "p99Ms": probe_percentile(variant, "dequeueBufferP99Ms", 0.99),
            }
            for variant in variants
        },
    }


def validate_attribution_probe(
    root: Path,
    refresh: str,
    git_commit: str,
    source_identity: str,
) -> dict[str, Any]:
    require(refresh == "fixed60", "Recorded attribution probe is fixed60-only")
    manifest_path = root / "attribution-manifest.tsv"
    require(manifest_path.is_file(), f"missing attribution probe manifest: {manifest_path}")
    with manifest_path.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream, delimiter="\t")
        required_fields = {
            "sequence", "batch", "round", "pair", "gate", "variant", "method",
            "run_dir", "git_commit", "source_identity", "protocol", "evidence_class",
        }
        require(reader.fieldnames is not None and required_fields.issubset(reader.fieldnames), "attribution manifest schema is incomplete")
        rows = list(reader)
    attribution_methods = {
        "recorded-attribution-integrated-1k": {
            "reference": "oneK_singleBlock_chunk1_interval8_referenceDraw_observerOff",
            "promotion": "oneK_singleBlock_chunk1_interval8_recordedDraw_observerOff",
            "direct": "oneK_singleBlock_chunk1_interval8_recordedDrawDirect_observerOff",
        },
        "recorded-attribution-integrated-10k": {
            "reference": "tenK_multiBlock_chunk16_interval16_referenceDraw_observerOff",
            "promotion": "tenK_multiBlock_chunk16_interval16_recordedDraw_observerOff",
            "direct": "tenK_multiBlock_chunk16_interval16_recordedDrawDirect_observerOff",
        },
    }
    require(len(rows) == 36, "attribution probe requires 36 integrated observer-off invocations")
    records: list[ManifestRecord] = []
    root_resolved = root.resolve()
    for row in rows:
        pair = row["pair"]
        require(pair in attribution_methods, f"unknown attribution probe pair: {pair}")
        variant = row["variant"]
        require(variant in attribution_methods[pair], f"unknown attribution probe variant: {variant}")
        require(row["gate"] == "integrated", "attribution probe must use integrated revision churn")
        require(row["method"] == attribution_methods[pair][variant], f"wrong attribution method for {pair}/{variant}")
        require(row["git_commit"] == git_commit, "attribution probe git commit mismatch")
        require(row["source_identity"] == source_identity, "attribution probe source identity mismatch")
        require(row["protocol"] == "probe" and row["evidence_class"] == "probe-only", "attribution evidence is mislabeled")
        relative = Path(row["run_dir"])
        require(not relative.is_absolute(), "attribution run_dir must be relative")
        run_dir = (root / relative).resolve()
        require(run_dir == root_resolved or root_resolved in run_dir.parents, "attribution run_dir escapes evidence root")
        records.append(
            ManifestRecord(
                sequence=int(row["sequence"]),
                batch=row["batch"],
                round=int(row["round"]),
                pair=pair,
                gate="integrated",
                variant=variant,
                method=row["method"],
                run_dir=run_dir,
                git_commit=git_commit,
                source_identity=source_identity,
                protocol="probe",
                evidence_class="probe-only",
            )
        )
    require([record.sequence for record in records] == list(range(1, 37)), "attribution sequence is not contiguous")
    for pair in attribution_methods:
        pair_records = [record for record in records if record.pair == pair]
        require(len(pair_records) == 18, f"{pair} attribution probe is incomplete")
        for batch, expected_order in ATTRIBUTION_VARIANT_ORDER.items():
            batch_records = [record for record in pair_records if record.batch == batch]
            require({record.round for record in batch_records} == {1, 2, 3}, f"{pair} attribution batch {batch} lacks rounds 1..3")
            for round_number in range(1, 4):
                observed_order = tuple(
                    record.variant
                    for record in sorted(
                        (record for record in batch_records if record.round == round_number),
                        key=lambda record: record.sequence,
                    )
                )
                require(observed_order == expected_order, f"{pair} attribution batch {batch} round {round_number} order mismatch")
    runs = [validate_run(root, record, refresh) for record in records]
    scenarios = {
        pair: {
            batch: validate_attribution_batch_metrics(
                pair,
                batch,
                {
                    variant: [
                        run
                        for run in runs
                        if run.record.pair == pair and
                            run.record.batch == batch and
                            run.record.variant == variant
                    ]
                    for variant in ("reference", "promotion", "direct")
                },
            )
            for batch in ("A", "B")
        }
        for pair in attribution_methods
    }
    summary = {
        "status": "PROBE_VALIDATED",
        "formalPromotionEvidence": False,
        "protocol": "probe",
        "evidenceClass": "probe-only",
        "refreshMode": refresh,
        "gitCommit": git_commit,
        "sourceIdentity": source_identity,
        "scenarios": scenarios,
    }
    persisted_path = root / "attribution-summary.json"
    if persisted_path.is_file():
        require(load_json(persisted_path) == summary, "attribution summary does not match raw artifacts")
    return summary


def read_manifest(root: Path) -> list[ManifestRecord]:
    path = root / "run-manifest.tsv"
    require(path.is_file(), f"missing run manifest: {path}")
    records: list[ManifestRecord] = []
    with path.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream, delimiter="\t")
        required_fields = {
            "sequence", "batch", "round", "pair", "gate", "variant", "method",
            "run_dir", "git_commit", "source_identity", "protocol", "evidence_class",
        }
        require(reader.fieldnames is not None and required_fields.issubset(reader.fieldnames), "run manifest schema is incomplete")
        root_resolved = root.resolve()
        for row in reader:
            relative = Path(row["run_dir"])
            require(not relative.is_absolute(), "manifest run_dir must be relative")
            resolved = (root / relative).resolve()
            require(resolved == root_resolved or root_resolved in resolved.parents, "manifest run_dir escapes evidence root")
            records.append(
                ManifestRecord(
                    sequence=int(row["sequence"]),
                    batch=row["batch"],
                    round=int(row["round"]),
                    pair=row["pair"],
                    gate=row["gate"],
                    variant=row["variant"],
                    method=row["method"],
                    run_dir=resolved,
                    git_commit=row["git_commit"],
                    source_identity=row["source_identity"],
                    protocol=row["protocol"],
                    evidence_class=row["evidence_class"],
                )
            )
    require(bool(records), "run manifest is empty")
    require(len({record.sequence for record in records}) == len(records), "manifest sequence values are not unique")
    require([record.sequence for record in records] == sorted(record.sequence for record in records), "manifest is not in execution order")
    require(len({record.git_commit for record in records}) == 1, "evidence mixes git commits")
    require(len({record.source_identity for record in records}) == 1, "evidence mixes source identities")
    require(len({record.protocol for record in records}) == 1, "evidence mixes protocols")
    require(len({record.evidence_class for record in records}) == 1, "evidence mixes evidence classes")
    return records


def validate_manifest_order(records: Sequence[ManifestRecord]) -> None:
    protocol = records[0].protocol
    require(protocol in PROTOCOL_ROUNDS, f"unknown evidence protocol: {protocol}")
    expected_rounds = PROTOCOL_ROUNDS[protocol]
    require(
        records[0].evidence_class == PROTOCOL_EVIDENCE_CLASS[protocol],
        f"protocol {protocol} is mislabeled as {records[0].evidence_class}",
    )
    pairs = sorted({record.pair for record in records})
    for pair in pairs:
        pair_records = [record for record in records if record.pair == pair]
        require(len({record.gate for record in pair_records}) == 1, f"pair {pair} mixes gate types")
        for batch, expected_order in EXPECTED_VARIANT_ORDER.items():
            batch_records = [record for record in pair_records if record.batch == batch]
            require(
                {record.round for record in batch_records} == set(range(1, expected_rounds + 1)),
                f"pair {pair} batch {batch} does not contain rounds 1..{expected_rounds}",
            )
            for round_number in range(1, expected_rounds + 1):
                run_order = tuple(
                    record.variant
                    for record in sorted(
                        (item for item in batch_records if item.round == round_number),
                        key=lambda item: item.sequence,
                    )
                )
                require(run_order == expected_order, f"pair {pair} batch {batch} round {round_number} order is {run_order}, expected {expected_order}")


def validate_source_identity_evidence(root: Path, records: Sequence[ManifestRecord]) -> None:
    expected_commit = records[0].git_commit
    expected_identity = records[0].source_identity
    require(re.fullmatch(r"[0-9a-f]{40,64}", expected_commit) is not None, "manifest git commit is invalid")
    require(re.fullmatch(r"[0-9a-f]{64}", expected_identity) is not None, "manifest source identity is invalid")
    environment_commit = root / "environment" / "git-commit.txt"
    environment_identity = root / "environment" / "source-identity.sha256"
    after_build_identity = root / "environment" / "source-identity-after-build.txt"
    require(environment_commit.is_file(), "missing environment git commit evidence")
    require(environment_identity.is_file(), "missing environment source identity evidence")
    require(after_build_identity.is_file(), "missing post-build source identity evidence")
    require(environment_commit.read_text(encoding="ascii").strip() == expected_commit, "environment git commit mismatch")
    require(environment_identity.read_text(encoding="ascii").strip() == expected_identity, "environment source identity mismatch")
    require(after_build_identity.read_text(encoding="ascii").strip() == expected_identity, "source identity changed during the benchmark build")

    before = root / "source-identity-before"
    after = root / "source-identity-after"
    required_snapshot_files = (
        "head.txt",
        "git-status.txt",
        "git-diff-binary.patch",
        "untracked-files.json",
        "source-identity.sha256",
    )
    for name in required_snapshot_files:
        before_path = before / name
        after_path = after / name
        require(before_path.is_file(), f"missing source identity evidence: {before_path}")
        require(after_path.is_file(), f"missing source identity evidence: {after_path}")
        require(before_path.read_bytes() == after_path.read_bytes(), f"source identity component changed: {name}")
    require((before / "head.txt").read_text(encoding="ascii").strip() == expected_commit, "source snapshot HEAD mismatch")
    require((before / "source-identity.sha256").read_text(encoding="ascii").strip() == expected_identity, "source snapshot digest mismatch")
    untracked = load_json_array(before / "untracked-files.json", "untracked source identity evidence")
    for index, item in enumerate(untracked):
        require(isinstance(item, dict), f"untracked entry {index} is not an object")
        require(isinstance(item.get("path"), str) and bool(item["path"]), f"untracked entry {index} path is invalid")
        require(integer(item.get("size"), f"untracked entry {index} size") >= 0, f"untracked entry {index} size is negative")
        require(re.fullmatch(r"[0-9a-f]{64}", str(item.get("sha256"))) is not None, f"untracked entry {index} SHA-256 is invalid")


def validate_run_configuration(
    root: Path,
    records: Sequence[ManifestRecord],
    refresh: str,
) -> str:
    config_path = root / "environment" / "run-config.tsv"
    require(config_path.is_file(), f"missing run configuration evidence: {config_path}")
    config: dict[str, str] = {}
    with config_path.open(encoding="utf-8", newline="") as stream:
        for row_number, row in enumerate(csv.reader(stream, delimiter="\t"), start=1):
            require(len(row) == 2 and row[0], f"invalid run-config row {row_number}")
            require(row[0] not in config, f"duplicate run-config key: {row[0]}")
            config[row[0]] = row[1]
    required = {
        "serial",
        "refresh",
        "suite",
        "api",
        "diagnosticsRequired",
        "tableDiagnosticsRequired",
        "protocol",
        "evidenceClass",
        "roundsPerBatch",
        "deviceBrand",
        "deviceModel",
        "gitCommit",
        "sourceIdentity",
    }
    require(required.issubset(config), "run configuration schema is incomplete")
    require(bool(config["serial"]), "run configuration device serial is missing")
    require(config["refresh"] == refresh, "run configuration refresh mode mismatch")
    require(integer(int(config["api"]), "run configuration API") >= 31, "run configuration API is below 31")
    require(config["gitCommit"] == records[0].git_commit, "run configuration git commit mismatch")
    require(config["sourceIdentity"] == records[0].source_identity, "run configuration source identity mismatch")
    protocol = config["protocol"]
    require(protocol in PROTOCOL_ROUNDS, f"unknown evidence protocol: {protocol}")
    require(protocol == records[0].protocol, "run configuration protocol mismatch")
    require(
        config["evidenceClass"] == PROTOCOL_EVIDENCE_CLASS[protocol] == records[0].evidence_class,
        "run configuration evidence class mismatch",
    )
    require(
        integer(int(config["roundsPerBatch"]), "roundsPerBatch") == PROTOCOL_ROUNDS[protocol],
        "run configuration round count does not match its protocol",
    )
    require(bool(config["deviceBrand"]) and bool(config["deviceModel"]), "run configuration device identity is missing")
    if protocol == "probe":
        require(refresh == "fixed60", "probe protocol is fixed60-only")
        require(
            config["deviceBrand"].lower() == "google" and config["deviceModel"].startswith("Pixel"),
            "probe protocol requires a physical Google Pixel",
        )
    suite = config["suite"]
    require(suite in ("active-band", "table", "all"), f"unknown formal suite: {suite}")
    expected_diagnostics = "true" if suite in ("active-band", "all") else "false"
    require(
        config["diagnosticsRequired"] == expected_diagnostics,
        f"suite {suite} has an invalid required-diagnostic policy",
    )
    expected_table_diagnostics = "true" if suite in ("table", "all") else "false"
    require(
        config["tableDiagnosticsRequired"] == expected_table_diagnostics,
        f"suite {suite} has an invalid table-diagnostic policy",
    )
    active_pairs = PROBE_ACTIVE_BAND_PAIRS if protocol == "probe" else ACTIVE_BAND_PAIRS
    table_pairs = PROBE_TABLE_PAIRS if protocol == "probe" else TABLE_PAIRS
    expected_pairs = {
        "active-band": active_pairs,
        "table": table_pairs,
        "all": active_pairs | table_pairs,
    }[suite]
    observed_pairs = {record.pair for record in records}
    require(observed_pairs == expected_pairs, f"suite {suite} pair set mismatch: expected {sorted(expected_pairs)}, observed {sorted(observed_pairs)}")
    for record in records:
        require(
            record.gate == EXPECTED_PAIR_GATES[record.pair],
            f"pair {record.pair} uses wrong gate {record.gate}",
        )
    return suite


def pooled(runs: Sequence[RunEvidence], attribute: str) -> list[float]:
    values: list[float] = []
    for run in runs:
        values.extend(getattr(run, attribute))
    return values


def validate_pair_batch(pair: str, batch: str, runs: Sequence[RunEvidence], refresh: str) -> dict[str, Any]:
    reference = [run for run in runs if run.record.variant == "reference"]
    candidate = [run for run in runs if run.record.variant == "candidate"]
    protocol = runs[0].record.protocol
    expected_runs = PROTOCOL_ROUNDS[protocol]
    require(
        len(reference) == expected_runs and len(candidate) == expected_runs,
        f"pair {pair} batch {batch} requires {expected_runs} runs per variant",
    )
    gate = runs[0].record.gate
    ref_cpu = pooled(reference, "frame_cpu_ms")
    candidate_cpu = pooled(candidate, "frame_cpu_ms")
    ref_overrun = pooled(reference, "frame_overrun_ms")
    candidate_overrun = pooled(candidate, "frame_overrun_ms")
    ref_cpu_p95, ref_cpu_p99 = percentile(ref_cpu, 0.95), percentile(ref_cpu, 0.99)
    candidate_cpu_p95, candidate_cpu_p99 = percentile(candidate_cpu, 0.95), percentile(candidate_cpu, 0.99)
    ref_overrun_p95, ref_overrun_p99 = percentile(ref_overrun, 0.95), percentile(ref_overrun, 0.99)
    candidate_overrun_p95 = percentile(candidate_overrun, 0.95)
    candidate_overrun_p99 = percentile(candidate_overrun, 0.99)
    overrun_p99_limit = 4.0 if refresh == "fixed60" else 2.0
    require(candidate_overrun_p95 <= 0.0, f"{pair} batch {batch} candidate frameOverrun P95 exceeds 0ms")
    require(candidate_overrun_p99 <= overrun_p99_limit, f"{pair} batch {batch} candidate frameOverrun P99 exceeds {overrun_p99_limit}ms")

    pipeline_summary: dict[str, dict[str, float]] = {}
    for prefix in ("drawFrames", "dequeueBuffer", "viewRoot"):
        ref_p95 = percentile([run.ui_pipeline[f"{prefix}P95Ms"] for run in reference], 0.95)
        candidate_p95 = percentile([run.ui_pipeline[f"{prefix}P95Ms"] for run in candidate], 0.95)
        ref_p99 = percentile([run.ui_pipeline[f"{prefix}P99Ms"] for run in reference], 0.99)
        candidate_p99 = percentile([run.ui_pipeline[f"{prefix}P99Ms"] for run in candidate], 0.99)
        pipeline_summary[prefix] = {
            "referenceP95Ms": ref_p95,
            "candidateP95Ms": candidate_p95,
            "referenceP99Ms": ref_p99,
            "candidateP99Ms": candidate_p99,
        }
    if pair in ACTIVE_BAND_PAIRS:
        require(
            pipeline_summary["drawFrames"]["candidateP95Ms"] <=
                pipeline_summary["drawFrames"]["referenceP95Ms"] + 1.0,
            f"{pair} batch {batch} candidate DrawFrames P95 exceeds Reference +1ms",
        )
        require(
            pipeline_summary["dequeueBuffer"]["candidateP95Ms"] <=
                pipeline_summary["dequeueBuffer"]["referenceP95Ms"] + 1.0,
            f"{pair} batch {batch} candidate dequeueBuffer P95 exceeds Reference +1ms",
        )

    gate_metrics: dict[str, float] = {}
    if gate == "draw-only":
        require(candidate_cpu_p95 <= ref_cpu_p95 * 0.80, f"{pair} batch {batch} CPU P95 improvement is below 20%")
        require(candidate_cpu_p99 <= ref_cpu_p99, f"{pair} batch {batch} CPU P99 regressed")
    elif gate == "integrated":
        require(candidate_overrun_p95 < ref_overrun_p95, f"{pair} batch {batch} integrated frameOverrun P95 did not improve")
        require(candidate_overrun_p99 < ref_overrun_p99, f"{pair} batch {batch} integrated frameOverrun P99 did not improve")
        reference_source_to_render = [run.source_to_render_p95_ms for run in reference]
        candidate_source_to_render = [run.source_to_render_p95_ms for run in candidate]
        require(
            all(value is not None for value in reference_source_to_render + candidate_source_to_render),
            f"{pair} is missing source-to-render samples",
        )
        gate_metrics = {
            "referenceSourceToRenderP95Ms": percentile(
                [float(value) for value in reference_source_to_render if value is not None],
                0.95,
            ),
            "candidateSourceToRenderP95Ms": percentile(
                [float(value) for value in candidate_source_to_render if value is not None],
                0.95,
            ),
        }
    elif gate == "table-first":
        ref_presented = [run.source_to_presented_ms for run in reference]
        candidate_presented = [run.source_to_presented_ms for run in candidate]
        require(all(value is not None for value in ref_presented + candidate_presented), f"{pair} is missing first-presentation samples")
        ref_presented_p95 = percentile([float(value) for value in ref_presented if value is not None], 0.95)
        candidate_presented_p95 = percentile([float(value) for value in candidate_presented if value is not None], 0.95)
        first_presentation_limit = (
            235.0
            if protocol == "probe" and pair == "table-500-first"
            else 250.0
        )
        require(
            candidate_presented_p95 <= first_presentation_limit,
            f"{pair} batch {batch} first presentation P95 exceeds {first_presentation_limit:g}ms",
        )
        require(candidate_presented_p95 <= ref_presented_p95 * 1.10, f"{pair} batch {batch} first presentation regressed by more than 10%")
        gate_metrics = {
            "referenceSourceToPresentedP95Ms": ref_presented_p95,
            "candidateSourceToPresentedP95Ms": candidate_presented_p95,
        }
    elif gate.startswith("table-"):
        require(candidate_overrun_p99 <= ref_overrun_p99, f"{pair} batch {batch} table frameOverrun P99 regressed")

    if protocol == "probe" and pair == "table-500-horizontal":
        require(
            candidate_overrun_p95 <= -0.5,
            f"{pair} batch {batch} probe frameOverrun P95 exceeds -0.5ms",
        )
        require(
            candidate_overrun_p99 <= 3.0,
            f"{pair} batch {batch} probe frameOverrun P99 exceeds 3ms",
        )
    if protocol == "probe" and pair in ("table-500-first", "table-500-horizontal"):
        maximum_text_init_count = max(
            run.ui_pipeline["textLayoutInitLayoutSliceCount"]
            for run in candidate
        )
        maximum_measure_and_layout_ms = max(
            run.ui_pipeline["measureAndLayoutMaxMs"]
            for run in candidate
        )
        require(
            maximum_text_init_count <= 200.0,
            f"{pair} batch {batch} TextLayout:initLayout count exceeds 200",
        )
        require(
            maximum_measure_and_layout_ms <= 100.0,
            f"{pair} batch {batch} measureAndLayout max exceeds 100ms",
        )
        gate_metrics.update(
            {
                "candidateTextLayoutInitLayoutMaxCount": maximum_text_init_count,
                "candidateMeasureAndLayoutMaxMs": maximum_measure_and_layout_ms,
            }
        )

    memory_summary: dict[str, dict[str, float]] = {}
    for metric_name in MEMORY_METRICS:
        ref_p95 = percentile([run.memory[metric_name] for run in reference], 0.95)
        candidate_p95 = percentile([run.memory[metric_name] for run in candidate], 0.95)
        has_retained_memory_delta_gate = gate in (
            "lifecycle-reset",
            "lifecycle-reentry",
            "table-horizontal",
            "table-vertical",
            "table-alternating",
        )
        if has_retained_memory_delta_gate and metric_name.endswith("LastKb"):
            require(candidate_p95 - ref_p95 <= 5_120.0, f"{pair} batch {batch} retained {metric_name} delta exceeds 5MiB")
        else:
            require(candidate_p95 <= ref_p95 * 1.05, f"{pair} batch {batch} {metric_name} regressed by more than 5%")
        memory_summary[metric_name] = {"referenceP95": ref_p95, "candidateP95": candidate_p95}

    return {
        "gate": gate,
        "reference": {
            "frameDurationCpuP95Ms": ref_cpu_p95,
            "frameDurationCpuP99Ms": ref_cpu_p99,
            "frameOverrunP95Ms": ref_overrun_p95,
            "frameOverrunP99Ms": ref_overrun_p99,
        },
        "candidate": {
            "frameDurationCpuP95Ms": candidate_cpu_p95,
            "frameDurationCpuP99Ms": candidate_cpu_p99,
            "frameOverrunP95Ms": candidate_overrun_p95,
            "frameOverrunP99Ms": candidate_overrun_p99,
        },
        "memory": memory_summary,
        "uiPipeline": pipeline_summary,
        "gateMetrics": gate_metrics,
    }


def validate_pair(pair: str, runs: Sequence[RunEvidence], refresh: str) -> dict[str, Any]:
    protocol = runs[0].record.protocol
    expected_count = PROTOCOL_ROUNDS[protocol] * 4
    require(len(runs) == expected_count, f"pair {pair} requires {expected_count} invocations for protocol {protocol}")
    gate = runs[0].record.gate
    batch_summaries = {
        batch: validate_pair_batch(
            pair,
            batch,
            [run for run in runs if run.record.batch == batch],
            refresh,
        )
        for batch in ("A", "B")
    }
    combined_candidate_overrun = pooled(
        [run for run in runs if run.record.variant == "candidate"],
        "frame_overrun_ms",
    )
    return {
        "gate": gate,
        "batches": batch_summaries,
        "combinedInformational": {
            "candidateFrameOverrunP95Ms": percentile(combined_candidate_overrun, 0.95),
            "candidateFrameOverrunP99Ms": percentile(combined_candidate_overrun, 0.99),
        },
    }


def validate_gate(root: Path, refresh: str) -> dict[str, Any]:
    records = read_manifest(root)
    validate_source_identity_evidence(root, records)
    suite = validate_run_configuration(root, records, refresh)
    validate_manifest_order(records)
    runs = [validate_run(root, record, refresh) for record in records]
    summaries = {
        pair: validate_pair(pair, [run for run in runs if run.record.pair == pair], refresh)
        for pair in sorted({record.pair for record in records})
    }
    diagnostic = None
    table_diagnostics = None
    attribution_probe = None
    protocol = records[0].protocol
    evidence_class = records[0].evidence_class
    if suite in ("active-band", "all"):
        diagnostic = validate_required_diagnostic(
            root=root,
            refresh=refresh,
            git_commit=records[0].git_commit,
            source_identity=records[0].source_identity,
            protocol=protocol,
            evidence_class=evidence_class,
        )
        if protocol == "probe":
            attribution_probe = validate_attribution_probe(
                root=root,
                refresh=refresh,
                git_commit=records[0].git_commit,
                source_identity=records[0].source_identity,
            )
    if suite in ("table", "all"):
        table_diagnostics = validate_required_table_diagnostics(
            root=root,
            refresh=refresh,
            git_commit=records[0].git_commit,
            source_identity=records[0].source_identity,
            protocol=protocol,
            evidence_class=evidence_class,
        )
    return {
        "status": "PASS" if protocol == "formal" else "PROBE_VALIDATED",
        "formalPromotionEvidence": protocol == "formal",
        "protocol": protocol,
        "evidenceClass": evidence_class,
        "refreshMode": refresh,
        "suite": suite,
        "runCount": len(runs),
        "gitCommit": records[0].git_commit,
        "sourceIdentity": records[0].source_identity,
        "requiredRecordedDiagnostic": diagnostic,
        "recordedAttributionProbe": attribution_probe,
        "requiredTableDiagnostics": table_diagnostics,
        "pairs": summaries,
    }


def parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)
    run_parser = subparsers.add_parser("validate-run", help="validate one immediately pulled invocation")
    run_parser.add_argument("--root", required=True, type=Path)
    run_parser.add_argument("--run-dir", required=True, type=Path)
    run_parser.add_argument("--refresh", required=True, choices=("fixed60", "fixed120"))
    for name in (
        "batch", "pair", "gate", "variant", "method", "git-commit",
        "source-identity", "protocol", "evidence-class",
    ):
        run_parser.add_argument(f"--{name}", required=True)
    run_parser.add_argument("--round", required=True, type=int)
    run_parser.add_argument("--sequence", required=True, type=int)

    gate_parser = subparsers.add_parser("validate-gate", help="validate the complete two-batch gate")
    gate_parser.add_argument("--root", required=True, type=Path)
    gate_parser.add_argument("--refresh", required=True, choices=("fixed60", "fixed120"))
    gate_parser.add_argument("--summary", type=Path)
    diagnostic_parser = subparsers.add_parser(
        "validate-diagnostic",
        help="validate the independent observer-on Recorded telemetry run",
    )
    diagnostic_parser.add_argument("--run-dir", required=True, type=Path)
    diagnostic_parser.add_argument("--refresh", required=True, choices=("fixed60", "fixed120"))
    diagnostic_parser.add_argument("--method", required=True)
    diagnostic_parser.add_argument("--git-commit", required=True)
    diagnostic_parser.add_argument("--source-identity", required=True)
    diagnostic_parser.add_argument("--protocol", required=True, choices=("formal", "probe"))
    diagnostic_parser.add_argument("--evidence-class", required=True, choices=("formal", "probe-only"))
    diagnostic_parser.add_argument("--attribution-mode", required=True, choices=("promotion", "direct"))
    diagnostic_parser.add_argument("--summary", required=True, type=Path)
    table_diagnostic_parser = subparsers.add_parser(
        "validate-table-diagnostic",
        help="validate independent table telemetry-on evidence",
    )
    table_diagnostic_parser.add_argument("--run-dir", required=True, type=Path)
    table_diagnostic_parser.add_argument("--refresh", required=True, choices=("fixed60", "fixed120"))
    table_diagnostic_parser.add_argument("--pair", required=True)
    table_diagnostic_parser.add_argument("--gate", required=True)
    table_diagnostic_parser.add_argument("--method", required=True)
    table_diagnostic_parser.add_argument("--git-commit", required=True)
    table_diagnostic_parser.add_argument("--source-identity", required=True)
    table_diagnostic_parser.add_argument("--protocol", required=True, choices=("formal", "probe"))
    table_diagnostic_parser.add_argument("--evidence-class", required=True, choices=("formal", "probe-only"))
    table_diagnostic_parser.add_argument("--summary", required=True, type=Path)
    attribution_parser = subparsers.add_parser(
        "validate-attribution",
        help="validate the independent three-way observer-off Recorded attribution probe",
    )
    attribution_parser.add_argument("--root", required=True, type=Path)
    attribution_parser.add_argument("--refresh", required=True, choices=("fixed60",))
    attribution_parser.add_argument("--git-commit", required=True)
    attribution_parser.add_argument("--source-identity", required=True)
    attribution_parser.add_argument("--summary", required=True, type=Path)
    display_parser = subparsers.add_parser("preflight-display", help="validate a dumpsys display snapshot")
    display_parser.add_argument("--display-dump", required=True, type=Path)
    display_parser.add_argument("--refresh", required=True, choices=("fixed60", "fixed120"))
    snapshot_parser = subparsers.add_parser("snapshot-source", help="freeze HEAD, status, binary diff, and untracked hashes")
    snapshot_parser.add_argument("--repo", required=True, type=Path)
    snapshot_parser.add_argument("--output-dir", required=True, type=Path)
    snapshot_parser.add_argument("--exclude", type=Path)
    check_parser = subparsers.add_parser("check-source", help="fail if the current source identity changed")
    check_parser.add_argument("--repo", required=True, type=Path)
    check_parser.add_argument("--expected", required=True)
    check_parser.add_argument("--exclude", type=Path)
    check_parser.add_argument("--output-dir", type=Path)
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = parse_args(argv or sys.argv[1:])
    try:
        if args.command == "snapshot-source":
            snapshot = capture_source_identity(args.repo, args.exclude)
            write_source_identity(snapshot, args.output_dir)
            print(snapshot["sourceIdentity"])
        elif args.command == "check-source":
            snapshot = capture_source_identity(args.repo, args.exclude)
            if args.output_dir is not None:
                write_source_identity(snapshot, args.output_dir)
            require(snapshot["sourceIdentity"] == args.expected, "source identity changed during evidence capture")
            print(snapshot["sourceIdentity"])
        elif args.command == "preflight-display":
            validate_display_preflight(args.display_dump, args.refresh)
            print(json.dumps({"status": "PASS", "refreshMode": args.refresh}, sort_keys=True))
        elif args.command == "validate-run":
            root = args.root.resolve()
            run_dir = args.run_dir.resolve()
            record = ManifestRecord(
                sequence=args.sequence,
                batch=args.batch,
                round=args.round,
                pair=args.pair,
                gate=args.gate,
                variant=args.variant,
                method=args.method,
                run_dir=run_dir,
                git_commit=args.git_commit,
                source_identity=args.source_identity,
                protocol=args.protocol,
                evidence_class=args.evidence_class,
            )
            evidence = validate_run(root, record, args.refresh)
            print(json.dumps({
                "status": "PASS" if record.protocol == "formal" else "PROBE_RUN_VALIDATED",
                "formalPromotionEvidence": record.protocol == "formal",
                "method": record.method,
                "frames": len(evidence.frame_overrun_ms),
            }, sort_keys=True))
        elif args.command == "validate-diagnostic":
            summary = validate_recorded_diagnostic(
                run_dir=args.run_dir.resolve(),
                refresh=args.refresh,
                method=args.method,
                git_commit=args.git_commit,
                source_identity=args.source_identity,
                protocol=args.protocol,
                evidence_class=args.evidence_class,
                attribution_mode=args.attribution_mode,
            )
            args.summary.resolve().write_text(
                json.dumps(summary, indent=2, sort_keys=True) + "\n",
                encoding="utf-8",
            )
            print(json.dumps(summary, indent=2, sort_keys=True))
        elif args.command == "validate-attribution":
            summary = validate_attribution_probe(
                root=args.root.resolve(),
                refresh=args.refresh,
                git_commit=args.git_commit,
                source_identity=args.source_identity,
            )
            args.summary.resolve().write_text(
                json.dumps(summary, indent=2, sort_keys=True) + "\n",
                encoding="utf-8",
            )
            print(json.dumps(summary, indent=2, sort_keys=True))
        elif args.command == "validate-table-diagnostic":
            summary = validate_table_diagnostic(
                run_dir=args.run_dir.resolve(),
                refresh=args.refresh,
                pair=args.pair,
                gate=args.gate,
                method=args.method,
                git_commit=args.git_commit,
                source_identity=args.source_identity,
                protocol=args.protocol,
                evidence_class=args.evidence_class,
            )
            args.summary.resolve().write_text(
                json.dumps(summary, indent=2, sort_keys=True) + "\n",
                encoding="utf-8",
            )
            print(json.dumps(summary, indent=2, sort_keys=True))
        else:
            root = args.root.resolve()
            summary = validate_gate(root, args.refresh)
            output_path = (args.summary or (root / "gate-summary.json")).resolve()
            output_path.write_text(json.dumps(summary, indent=2, sort_keys=True) + "\n", encoding="utf-8")
            print(json.dumps(summary, indent=2, sort_keys=True))
    except (EvidenceError, OSError, TypeError, ValueError, KeyError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
