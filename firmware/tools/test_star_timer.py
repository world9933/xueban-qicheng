#!/usr/bin/env python3
"""Build and run the native C tests for the Star Home timer and storage core."""

from __future__ import annotations

import argparse
import os
import shutil
import pathlib
import subprocess
import sys


DEFAULT_ZIG = pathlib.Path(os.environ.get("STUDYPAL_ZIG") or shutil.which("zig") or "zig")
DEFAULT_BUILD_DIR = pathlib.Path("build-host/StudyPal-StarV3-host")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Compile and execute the firmware-shared timer and storage C tests."
    )
    parser.add_argument(
        "--host",
        action="store_true",
        help="run isolated native tests (never opens a serial port or NVS partition)",
    )
    parser.add_argument("--zig", type=pathlib.Path, default=DEFAULT_ZIG)
    parser.add_argument("--build-dir", type=pathlib.Path, default=DEFAULT_BUILD_DIR)
    args = parser.parse_args()
    if not args.host:
        parser.error("--host is required; hardware tests need a separate explicit tool")
    return args


def run(command: list[str], cwd: pathlib.Path) -> None:
    print("+", subprocess.list2cmdline(command), flush=True)
    completed = subprocess.run(command, cwd=cwd, check=False)
    if completed.returncode != 0:
        raise SystemExit(completed.returncode)


def main() -> int:
    args = parse_args()
    repository = pathlib.Path(__file__).resolve().parents[1]
    zig = args.zig.resolve()
    if not zig.is_file():
        print(f"error: Zig compiler not found: {zig}", file=sys.stderr)
        return 2

    build_dir = args.build_dir.resolve()
    build_dir.mkdir(parents=True, exist_ok=True)
    lock_executable = build_dir / "lock_auto_close_core_test.exe"
    lock_command = [
        str(zig),
        "cc",
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-I",
        str(repository / "main"),
        str(repository / "main" / "lock_auto_close_core.c"),
        str(repository / "tests" / "host" / "lock_auto_close_core_test.c"),
        "-o",
        str(lock_executable),
    ]
    run(lock_command, repository)
    run([str(lock_executable)], repository)

    relay_executable = build_dir / "focus_finish_relay_test.exe"
    relay_command = [
        str(zig),
        "cc",
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-I",
        str(repository / "main"),
        str(repository / "main" / "focus_runtime_engine.c"),
        str(repository / "tests" / "host" / "focus_finish_relay_test.c"),
        "-o",
        str(relay_executable),
    ]
    run(relay_command, repository)
    run([str(relay_executable)], repository)

    timer_executable = build_dir / "star_timer_engine_test.exe"
    timer_command = [
        str(zig),
        "cc",
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-I",
        str(repository / "main"),
        str(repository / "main" / "focus_runtime_engine.c"),
        str(repository / "main" / "focus_model.c"),
        str(repository / "main" / "focus_completion_core.c"),
        str(repository / "tests" / "host" / "star_timer_engine_test.c"),
        "-o",
        str(timer_executable),
    ]
    run(timer_command, repository)
    run([str(timer_executable)], repository)

    storage_executable = build_dir / "star_storage_lifecycle_test.exe"
    storage_command = [
        str(zig),
        "cc",
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-I",
        str(repository / "main"),
        str(repository / "tests" / "host" / "star_storage_lifecycle_test.c"),
        "-o",
        str(storage_executable),
    ]
    run(storage_command, repository)
    run([str(storage_executable)], repository)
    completion_executable = build_dir / "star_completion_core_test.exe"
    completion_command = [
        str(zig),
        "cc",
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-I",
        str(repository / "main"),
        str(repository / "main" / "focus_completion_core.c"),
        str(repository / "tests" / "host" / "star_completion_core_test.c"),
        "-o",
        str(completion_executable),
    ]
    run(completion_command, repository)
    run([str(completion_executable)], repository)
    print(
        "host binaries:",
        lock_executable,
        relay_executable,
        timer_executable,
        storage_executable,
        completion_executable,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
