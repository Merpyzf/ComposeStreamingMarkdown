#!/usr/bin/env python3
"""Create a self-contained source, APK, device, and PNG identity manifest."""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import struct
import subprocess
from typing import Any


EXPECTED_SCENARIO_CHECKPOINTS: dict[str, tuple[int, ...]] = {
    "text-append-full-fidelity": (0, 50, 100, 250, 500, 600),
    "image-resource": (0, 80, 160),
    "math-resource": (0, 60, 120),
    "highlight-resource": (0, 60, 120),
}


def run(repository: pathlib.Path, *arguments: str) -> str:
    completed = subprocess.run(
        arguments,
        cwd=repository,
        check=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    return completed.stdout.decode("utf-8", errors="replace")


def sha256(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def png_size(path: pathlib.Path) -> dict[str, int]:
    with path.open("rb") as stream:
        signature = stream.read(24)
    if len(signature) != 24 or signature[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"Invalid PNG: {path}")
    width, height = struct.unpack(">II", signature[16:24])
    return {"width": width, "height": height}


def relative_file_record(root: pathlib.Path, path: pathlib.Path) -> dict[str, Any]:
    record: dict[str, Any] = {
        "path": path.relative_to(root).as_posix(),
        "bytes": path.stat().st_size,
        "sha256": sha256(path),
    }
    if path.suffix.lower() == ".png":
        record.update(png_size(path))
    return record


def untracked_records(repository: pathlib.Path) -> list[dict[str, Any]]:
    raw = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard", "-z"],
        cwd=repository,
        check=True,
        stdout=subprocess.PIPE,
    ).stdout
    records: list[dict[str, Any]] = []
    for encoded_path in raw.split(b"\0"):
        if not encoded_path:
            continue
        relative = encoded_path.decode("utf-8", errors="surrogateescape")
        path = repository / relative
        if path.is_file():
            records.append(
                {
                    "path": relative,
                    "bytes": path.stat().st_size,
                    "sha256": sha256(path),
                }
            )
    return records


def validate_capture(artifacts: pathlib.Path) -> dict[str, dict[str, Any]]:
    expected_files = {"device.json"}
    for scenario, checkpoints in EXPECTED_SCENARIO_CHECKPOINTS.items():
        expected_files.add(f"{scenario}/scenario.json")
        for checkpoint in checkpoints:
            stem = f"{scenario}/{checkpoint:04d}ms"
            expected_files.add(f"{stem}.png")
            expected_files.add(f"{stem}.sha256")

    artifact_files = sorted(path for path in artifacts.rglob("*") if path.is_file())
    artifact_paths = {path.relative_to(artifacts).as_posix() for path in artifact_files}
    missing = sorted(expected_files - artifact_paths)
    if missing:
        raise SystemExit(f"Incomplete Motion Reference v2 capture; missing: {missing}")

    scenarios: dict[str, dict[str, Any]] = {}
    for scenario, checkpoints in EXPECTED_SCENARIO_CHECKPOINTS.items():
        scenario_path = artifacts / scenario / "scenario.json"
        try:
            metadata = json.loads(scenario_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as error:
            raise SystemExit(f"Invalid scenario manifest {scenario_path}: {error}") from error
        if metadata.get("scenario") != scenario:
            raise SystemExit(
                f"Scenario manifest name mismatch in {scenario_path}: "
                f"expected {scenario!r}, got {metadata.get('scenario')!r}"
            )
        actual_checkpoints = metadata.get("checkpointsMillis")
        if actual_checkpoints != list(checkpoints):
            raise SystemExit(
                f"Scenario checkpoint mismatch in {scenario_path}: "
                f"expected {list(checkpoints)}, got {actual_checkpoints!r}"
            )
        scenarios[scenario] = metadata

        scenario_dimensions: set[tuple[int, int]] = set()
        scenario_hashes: list[str] = []
        for checkpoint in checkpoints:
            png = artifacts / scenario / f"{checkpoint:04d}ms.png"
            expected_sha = (artifacts / scenario / f"{checkpoint:04d}ms.sha256").read_text(
                encoding="utf-8"
            ).strip()
            actual_sha = sha256(png)
            if expected_sha != actual_sha:
                raise SystemExit(
                    f"PNG checksum mismatch for {png}: "
                    f"expected {expected_sha!r}, got {actual_sha}"
                )
            size = png_size(png)
            if size["width"] <= 0 or size["height"] <= 0:
                raise SystemExit(f"PNG has invalid dimensions: {png}: {size}")
            scenario_dimensions.add((size["width"], size["height"]))
            scenario_hashes.append(actual_sha)
        if len(scenario_dimensions) != 1:
            raise SystemExit(
                f"Checkpoint layout changed within {scenario}: {sorted(scenario_dimensions)}"
            )
        if scenario_hashes[0] == scenario_hashes[-1]:
            raise SystemExit(
                f"Scenario has identical 0 ms and final checkpoint images: {scenario}"
            )
    return scenarios


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repository", required=True, type=pathlib.Path)
    parser.add_argument("--artifacts", required=True, type=pathlib.Path)
    parser.add_argument("--output", required=True, type=pathlib.Path)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--animator-duration-scale", required=True)
    parser.add_argument("--apk", required=True, action="append", type=pathlib.Path)
    arguments = parser.parse_args()

    repository = arguments.repository.resolve()
    artifacts = arguments.artifacts.resolve()
    if not artifacts.is_dir():
        raise SystemExit(f"Missing device artifacts: {artifacts}")
    try:
        animator_duration_scale = float(arguments.animator_duration_scale)
    except ValueError as error:
        raise SystemExit(
            f"Invalid animator duration scale: {arguments.animator_duration_scale!r}"
        ) from error
    if animator_duration_scale != 1.0:
        raise SystemExit(
            "Motion Reference v2 requires animator duration scale 1.0; "
            f"got {arguments.animator_duration_scale!r}"
        )

    scenarios = validate_capture(artifacts)
    artifact_files = sorted(path for path in artifacts.rglob("*") if path.is_file())

    device_path = artifacts / "device.json"
    try:
        device = json.loads(device_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise SystemExit(f"Invalid device manifest {device_path}: {error}") from error

    apk_files = [path.resolve() for path in arguments.apk]
    for path in apk_files:
        if not path.is_file():
            raise SystemExit(f"Capture APK does not exist: {path}")
        try:
            path.relative_to(repository)
        except ValueError as error:
            raise SystemExit(f"Capture APK must be inside the repository: {path}") from error

    manifest = {
        "schemaVersion": 2,
        "reference": "Android Motion Reference v2",
        "captureSerial": arguments.serial,
        "source": {
            "head": run(repository, "git", "rev-parse", "HEAD").strip(),
            "branch": run(repository, "git", "branch", "--show-current").strip(),
            "statusPorcelainV2": run(
                repository,
                "git",
                "status",
                "--porcelain=v2",
                "--branch",
                "--untracked-files=all",
            ),
            # This deliberately stores the complete tracked diff rather than only a hash. A dirty
            # capture can therefore be reconstructed without pretending it came from HEAD.
            "dirtyDiffAgainstHead": run(
                repository,
                "git",
                "diff",
                "--binary",
                "--no-ext-diff",
                "HEAD",
                "--",
            ),
            "untrackedFiles": untracked_records(repository),
        },
        "apks": [
            {
                "path": path.relative_to(repository).as_posix(),
                "bytes": path.stat().st_size,
                "sha256": sha256(path),
            }
            for path in apk_files
        ],
        "device": device,
        "deviceSettings": {
            "animatorDurationScale": animator_duration_scale,
        },
        "testParameters": {
            "rawArgbComparison": "any unequal ARGB value is a changed pixel",
            "maximumChannelDifference": 0,
            "textReference": {
                "motionSpec": "FullFidelity",
                "updateProtocol": "ReplaceSnapshot",
                "graphemesPerUpdate": 48,
                "cadenceMillis": 200,
            },
            "scenarioCheckpointsMillis": {
                scenario: list(checkpoints)
                for scenario, checkpoints in EXPECTED_SCENARIO_CHECKPOINTS.items()
            },
        },
        "scenarios": scenarios,
        "artifacts": [relative_file_record(artifacts, path) for path in artifact_files],
    }
    arguments.output.parent.mkdir(parents=True, exist_ok=True)
    arguments.output.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
