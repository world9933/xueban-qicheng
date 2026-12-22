#!/usr/bin/env python3
"""Compile and execute the firmware-owned Stage05 archive core on the host."""

from __future__ import annotations

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
BUILD = Path(os.environ.get(
    "STUDYPAL_BUILD_ROOT",
    str(Path(tempfile.gettempdir()) / "StudyPal-StarV3-archive-host"),
))


def run(command: list[str], cwd: Path = ROOT) -> None:
    print("+", subprocess.list2cmdline(command), flush=True)
    subprocess.run(command, cwd=cwd, check=True)


def host() -> None:
    zig_value = os.environ.get("STUDYPAL_ZIG") or shutil.which("zig")
    if not zig_value:
        raise SystemExit("Zig compiler not found; set STUDYPAL_ZIG or add zig to PATH")
    zig = Path(zig_value)
    if not zig.is_file():
        raise SystemExit(f"Zig compiler not found: {zig}")
    idf_value = os.environ.get("IDF_PATH")
    if not idf_value:
        raise SystemExit("ESP-IDF not found; activate ESP-IDF or set IDF_PATH")
    idf = Path(idf_value)
    cjson = idf / "components" / "json" / "cJSON"
    if not (cjson / "cJSON.c").is_file():
        raise SystemExit(f"ESP-IDF cJSON source not found: {cjson}")
    BUILD.mkdir(parents=True, exist_ok=True)
    binary = BUILD / "star_archive_core_test.exe"
    run([
        str(zig), "cc", "-std=c11", "-Wall", "-Wextra", "-Werror",
        "-I", str(ROOT / "main"),
        "-I", str(cjson),
        str(cjson / "cJSON.c"),
        str(ROOT / "main" / "focus_archive_core.c"),
        str(ROOT / "main" / "focus_completion_core.c"),
        str(ROOT / "tests" / "host" / "star_archive_core_test.c"),
        "-o", str(binary),
    ])
    temp = Path(tempfile.mkdtemp(prefix="studypal-archive-", dir=BUILD))
    try:
        run([str(binary), str(temp)])
    finally:
        shutil.rmtree(temp, ignore_errors=True)
    print(f"archive host binary: {binary}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", action="store_true",
                        help="compile and run the same C archive core as firmware")
    args = parser.parse_args()
    if not args.host:
        parser.error("Stage05 requires --host")
    host()


if __name__ == "__main__":
    main()
