#!/usr/bin/env python3
"""Compile and execute the Star Home animation scheduler on the host."""

from __future__ import annotations

import argparse
import os
import shutil
import pathlib
import subprocess
import sys


DEFAULT_ZIG = pathlib.Path(os.environ.get("STUDYPAL_ZIG") or shutil.which("zig") or "zig")
DEFAULT_BUILD_DIR = pathlib.Path("build-host/StudyPal-StarV3-animation-host")


def run(command: list[str], cwd: pathlib.Path) -> None:
    print("+", subprocess.list2cmdline(command), flush=True)
    completed = subprocess.run(command, cwd=cwd, check=False)
    if completed.returncode != 0:
        raise SystemExit(completed.returncode)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", action="store_true")
    parser.add_argument("--zig", type=pathlib.Path, default=DEFAULT_ZIG)
    parser.add_argument("--build-dir", type=pathlib.Path, default=DEFAULT_BUILD_DIR)
    args = parser.parse_args()
    if not args.host:
        parser.error("--host is required; this tool never opens hardware or a serial port")
    repository = pathlib.Path(__file__).resolve().parents[1]
    zig = args.zig.resolve()
    if not zig.is_file():
        print(f"error: Zig compiler not found: {zig}", file=sys.stderr)
        return 2
    build_dir = args.build_dir.resolve()
    build_dir.mkdir(parents=True, exist_ok=True)
    executable = build_dir / "star_home_animation_test.exe"
    run(
        [
            str(zig), "cc", "-std=c11", "-Wall", "-Wextra", "-Werror",
            "-I", str(repository / "main"),
            str(repository / "main" / "ui_home_animation_core.c"),
            str(repository / "tests" / "host" / "star_home_animation_test.c"),
            "-o", str(executable),
        ],
        repository,
    )
    run([str(executable)], repository)
    print(f"host binary: {executable}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
