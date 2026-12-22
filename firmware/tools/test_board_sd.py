#!/usr/bin/env python3
"""Build and run the host-only board_sd state-machine tests."""

from __future__ import annotations

import argparse
import os
import shutil
import pathlib
import subprocess
import sys


DEFAULT_ZIG = pathlib.Path(os.environ.get("STUDYPAL_ZIG") or shutil.which("zig") or "zig")
DEFAULT_BUILD_DIR = pathlib.Path("build-host/StudyPal-StarV3-board-sd-host")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Compile and execute the board_sd host tests without touching hardware."
    )
    parser.add_argument(
        "--host",
        action="store_true",
        help="run isolated native tests (never opens a disk, serial port, or SD card)",
    )
    parser.add_argument("--zig", type=pathlib.Path, default=DEFAULT_ZIG)
    parser.add_argument("--build-dir", type=pathlib.Path, default=DEFAULT_BUILD_DIR)
    args = parser.parse_args()
    if not args.host:
        parser.error("--host is required; hardware access is intentionally unsupported")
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
    executable = build_dir / "board_sd_test.exe"
    command = [
        str(zig),
        "cc",
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-DBOARD_SD_HOST_TEST",
        "-I",
        str(repository / "main"),
        str(repository / "main" / "board_sd.c"),
        str(repository / "tests" / "host" / "board_sd_test.c"),
        "-o",
        str(executable),
    ]
    run(command, repository)
    run([str(executable)], repository)
    print("host binary:", executable)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
