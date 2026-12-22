#!/usr/bin/env python3
"""Render the real Star Home LVGL tree to deterministic 800x480 PNGs.

This host-only tool compiles the repository's LVGL, generated assets, fonts,
and UI sources. Its tiny ESP/runtime stand-ins exist only in the build folder.
It never opens a serial port, flashes a device, or reads device storage.
"""

from __future__ import annotations

import argparse
import os
import shutil
import hashlib
import json
import pathlib
import struct
import subprocess
import zlib


ROOT = pathlib.Path(__file__).resolve().parents[1]
DEFAULT_ZIG = pathlib.Path(os.environ.get("STUDYPAL_ZIG") or shutil.which("zig") or "zig")
DEFAULT_BUILD = pathlib.Path("build-host/StudyPal-StarV3-ui-preview")
DEFAULT_OUTPUT = ROOT / "evidence" / "offline-ui-preview"
WIDTH, HEIGHT = 800, 480

HEADERS = {
    "esp_err.h": ("#pragma once\ntypedef int esp_err_t;\n#define ESP_OK 0\n"
                  "#define ESP_ERR_NO_MEM 0x101\n"
                  "#define ESP_ERR_INVALID_STATE 0x103\n"
                  "#define ESP_ERR_NOT_FOUND 0x105\n"
                  "#define ESP_ERR_NOT_SUPPORTED 0x106\n"),
    "nvs.h": "#pragma once\n#include <stdint.h>\ntypedef uint32_t nvs_handle_t;\n",
    "esp_timer.h": "#pragma once\n#include <stdint.h>\nint64_t esp_timer_get_time(void);\n",
}

HARNESS = r'''
#include "lvgl.h"
#include "board.h"
#include "focus_runtime.h"
#include "focus_archive.h"
#include "ui.h"
#include "esp_timer.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

_Static_assert(LV_COLOR_DEPTH == 16, "preview must match device RGB565");
_Static_assert(LV_COLOR_16_SWAP == 0, "preview must match device byte order");
_Static_assert(LV_COLOR_MIX_ROUND_OFS == 128, "preview must match device blending");
_Static_assert(LV_FONT_FMT_TXT_LARGE == 1, "preview must match generated fonts");

enum { W = 800, H = 480, DRAW_ROWS = 40 };
static lv_color_t draw_pixels[W * DRAW_ROWS];
static uint16_t frame[W * H];
static focus_runtime_state_t state;
static lv_indev_t *pointer;
static lv_point_t pointer_position;
static bool pointer_pressed;
static bool client_capable;
static unsigned accepted_completion_calls;

int board_width(void) { return W; }
int board_height(void) { return H; }
int64_t esp_timer_get_time(void) { return 0; }
bool relay_is_on(void) { return state.relay_on; }

const focus_runtime_state_t *focus_runtime_state(void) { return &state; }
bool focus_runtime_task_display_completed(size_t index) {
    return index < state.task_count && state.tasks[index].completed;
}
focus_completion_overlay_t focus_runtime_task_completion_overlay(size_t index) {
    (void)index;
    return FOCUS_COMPLETION_OVERLAY_NONE;
}
bool focus_runtime_can_complete_task(size_t index) {
    return client_capable && index < state.task_count &&
        !state.tasks[index].completed;
}
bool focus_runtime_completion_client_capable(void) { return client_capable; }
size_t focus_runtime_pending_completion_count(void) { return 0; }
bool focus_runtime_can_control_relay(bool on) {
    (void)on;
    return !state.has_active_session;
}
esp_err_t focus_runtime_select_mode(focus_mode_t mode) { (void)mode; return ESP_OK; }
esp_err_t focus_runtime_return_to_setup(void) { return ESP_OK; }
esp_err_t focus_runtime_confirm_setup(void) { return ESP_OK; }
esp_err_t focus_runtime_select_task(size_t index) { (void)index; return ESP_OK; }
esp_err_t focus_runtime_set_minutes(uint16_t minutes) { (void)minutes; return ESP_OK; }
esp_err_t focus_runtime_prepare_start(void) { return ESP_OK; }
esp_err_t focus_runtime_cancel_countdown(void) { return ESP_OK; }
esp_err_t focus_runtime_request_end(void) { return ESP_OK; }
esp_err_t focus_runtime_confirm_end(bool confirmed) { (void)confirmed; return ESP_OK; }
esp_err_t focus_runtime_retry_save(void) { return ESP_OK; }
esp_err_t focus_runtime_set_relay(bool on) { (void)on; return ESP_OK; }
esp_err_t focus_runtime_complete_task(size_t index) {
    (void)index;
    if (!client_capable) return ESP_ERR_NOT_SUPPORTED;
    ++accepted_completion_calls;
    return ESP_OK;
}

void focus_archive_get_state(focus_archive_state_t *archive) {
    memset(archive, 0, sizeof(*archive));
    archive->ready = true;
    archive->last_status = FOCUS_ARCHIVE_OK;
}
bool focus_archive_can_start(void) { return true; }
const char *focus_archive_user_hint(focus_archive_status_t status,
                                    bool blocked, bool retry, size_t pending) {
    (void)status; (void)blocked; (void)retry; (void)pending;
    return NULL;
}

static void flush(lv_disp_drv_t *driver, const lv_area_t *area, lv_color_t *colors) {
    int x1 = area->x1 < 0 ? 0 : area->x1;
    int y1 = area->y1 < 0 ? 0 : area->y1;
    int x2 = area->x2 >= W ? W - 1 : area->x2;
    int y2 = area->y2 >= H ? H - 1 : area->y2;
    int stride = area->x2 - area->x1 + 1;
    for (int y = y1; y <= y2; ++y) {
        for (int x = x1; x <= x2; ++x) {
            frame[y * W + x] = colors[(y - area->y1) * stride + x - area->x1].full;
        }
    }
    lv_disp_flush_ready(driver);
}

static void read_pointer(lv_indev_drv_t *driver, lv_indev_data_t *data) {
    (void)driver;
    data->point = pointer_position;
    data->state = pointer_pressed ? LV_INDEV_STATE_PRESSED : LV_INDEV_STATE_RELEASED;
}

static void pointer_sample(int x, int y, bool pressed) {
    pointer_position.x = x;
    pointer_position.y = y;
    pointer_pressed = pressed;
    lv_tick_inc(40);
    lv_timer_ready(pointer->driver->read_timer);
    lv_timer_handler();
}

static void pointer_click(int x, int y) {
    pointer_sample(x, y, true);
    pointer_sample(x, y, false);
}

static void open_first_task(void) {
    pointer_sample(620, 150, true);
    pointer_sample(660, 150, true);
    pointer_sample(690, 150, true);
    pointer_sample(690, 150, false);
}

static int save_frame(const char *path, lv_disp_t *display) {
    lv_obj_update_layout(lv_scr_act());
    lv_refr_now(display);
    FILE *file = fopen(path, "wb");
    if (!file) { perror(path); return 1; }
    size_t count = fwrite(frame, sizeof(frame[0]), W * H, file);
    if (fclose(file) || count != W * H) { perror(path); return 1; }
    return 0;
}

static void seed_ready(void) {
    memset(&state, 0, sizeof(state));
    state.ui_state = FOCUS_STATE_SETUP;
    state.mode = FOCUS_MODE_TIMED;
    state.phase = FOCUS_PHASE_READY;
    state.minutes = 25;
    state.selected_task = 0;
    state.task_count = 3;
    strcpy(state.tasks[0].occurrence_id, "preview-task-1");
    strcpy(state.tasks[0].task_id, "task-1");
    strcpy(state.tasks[0].title, "复习数学错题");
    strcpy(state.tasks[1].occurrence_id, "preview-task-2");
    strcpy(state.tasks[1].task_id, "task-2");
    strcpy(state.tasks[1].title, "整理英语笔记");
    strcpy(state.tasks[2].occurrence_id, "preview-task-3");
    strcpy(state.tasks[2].task_id, "task-3");
    strcpy(state.tasks[2].title, "阅读一章教材");
    strcpy(state.message, "请选择一个任务开始专注");
}

int main(int argc, char **argv) {
    if (argc != 7) return 2;
    lv_init();
    lv_disp_draw_buf_t draw;
    lv_disp_draw_buf_init(&draw, draw_pixels, NULL, W * DRAW_ROWS);
    lv_disp_drv_t driver;
    lv_disp_drv_init(&driver);
    driver.hor_res = W;
    driver.ver_res = H;
    driver.flush_cb = flush;
    driver.draw_buf = &draw;
    lv_disp_t *display = lv_disp_drv_register(&driver);
    if (!display) return 3;
    lv_indev_drv_t pointer_driver;
    lv_indev_drv_init(&pointer_driver);
    pointer_driver.type = LV_INDEV_TYPE_POINTER;
    pointer_driver.read_cb = read_pointer;
    pointer = lv_indev_drv_register(&pointer_driver);
    if (!pointer) return 3;

    seed_ready();
    ui_init();
    ui_render(&state);
    if (save_frame(argv[1], display)) return 4;

    client_capable = true;
    ui_render(&state);
    open_first_task();
    if (save_frame(argv[2], display)) return 5;

    state.ui_state = FOCUS_STATE_FOCUSING;
    state.phase = FOCUS_PHASE_RUNNING;
    state.has_active_session = true;
    state.planned_seconds = 1500;
    state.effective_seconds = 318;
    state.remaining_seconds = 1182;
    strcpy(state.message, "专注进行中；有效时间按单调时钟计算");
    ui_render(&state);
    if (save_frame(argv[3], display)) return 6;
    pointer_click(150, 330);
    if (save_frame(argv[4], display)) return 7;

    seed_ready();
    client_capable = false;
    ui_render(&state);
    open_first_task();
    ui_render(&state);
    if (save_frame(argv[5], display)) return 8;
    pointer_click(588, 150);
    if (accepted_completion_calls != 0) return 9;
    if (save_frame(argv[6], display)) return 10;
    return 0;
}
'''


def write_png(raw_path: pathlib.Path, png_path: pathlib.Path) -> dict[str, str | int]:
    raw = raw_path.read_bytes()
    if len(raw) != WIDTH * HEIGHT * 2:
        raise RuntimeError(f"unexpected framebuffer size: {raw_path}: {len(raw)}")
    scanlines = bytearray()
    for y in range(HEIGHT):
        scanlines.append(0)
        for x in range(WIDTH):
            offset = (y * WIDTH + x) * 2
            pixel = raw[offset] | (raw[offset + 1] << 8)
            red = (pixel >> 11) & 0x1F
            green = (pixel >> 5) & 0x3F
            blue = pixel & 0x1F
            scanlines.extend((red * 255 // 31, green * 255 // 63, blue * 255 // 31))

    def chunk(kind: bytes, content: bytes) -> bytes:
        return (struct.pack(">I", len(content)) + kind + content +
                struct.pack(">I", zlib.crc32(kind + content) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n" +
           chunk(b"IHDR", struct.pack(">IIBBBBB", WIDTH, HEIGHT, 8, 2, 0, 0, 0)) +
           chunk(b"IDAT", zlib.compress(scanlines, level=9)) +
           chunk(b"IEND", b""))
    png_path.write_bytes(png)
    return {"path": str(png_path), "bytes": len(png),
            "sha256": hashlib.sha256(png).hexdigest()}


def host_sdkconfig() -> str:
    """Pass the firmware's LVGL Kconfig choices into the native C build."""
    lines = ["#pragma once", "#define CONFIG_FOCUS_PROTOCOL_TEST_UART 0"]
    for line in (ROOT / "sdkconfig").read_text(encoding="utf-8").splitlines():
        if not line.startswith("CONFIG_LV") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        if value == "y":
            value = "1"
        elif value == "n":
            value = "0"
        lines.append(f"#define {key} {value}")
    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zig", type=pathlib.Path, default=DEFAULT_ZIG)
    parser.add_argument("--build-dir", type=pathlib.Path, default=DEFAULT_BUILD)
    parser.add_argument("--output-dir", type=pathlib.Path, default=DEFAULT_OUTPUT)
    args = parser.parse_args()
    if not args.zig.is_file():
        parser.error(f"Zig C compiler not found: {args.zig}")
    args.build_dir.mkdir(parents=True, exist_ok=True)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    for name, body in HEADERS.items():
        (args.build_dir / name).write_text(body, encoding="utf-8")
    (args.build_dir / "sdkconfig.h").write_text(host_sdkconfig(), encoding="utf-8")
    (args.build_dir / "render_ui_host.c").write_text(HARNESS, encoding="utf-8")

    lvgl = ROOT / "components" / "lvgl"
    source_paths = [
        *sorted((lvgl / "src").rglob("*.c")),
        *(ROOT / "main" / name for name in (
            "ui.c", "ui_home_animation.c", "ui_home_animation_core.c",
            "ui_home_assets.c", "font_cn_18.c", "font_cn_24.c",
            "font_digits_64.c", "focus_model.c")),
        args.build_dir / "render_ui_host.c",
    ]
    def relative_or_absolute(path: pathlib.Path) -> str:
        try:
            return str(path.relative_to(ROOT))
        except ValueError:
            return str(path)

    executable = args.build_dir / "render_ui_host.exe"
    command = [str(args.zig), "cc", "-std=c11", "-O0",
               "-Wno-bitfield-constant-conversion",
               "-DLV_LVGL_H_INCLUDE_SIMPLE=1", "-include",
               str(args.build_dir / "sdkconfig.h"), "-I", str(args.build_dir),
               "-I", str(ROOT / "main"), "-I", str(ROOT / "components"),
               "-I", str(lvgl),
               *(relative_or_absolute(path) for path in source_paths),
               "-o", str(executable)]
    print(f"Compiling {len(source_paths)} C files with Zig...", flush=True)
    build_log = args.build_dir / "build.log"
    with build_log.open("w", encoding="utf-8", errors="replace") as log:
        completed = subprocess.run(command, cwd=ROOT, stdout=log,
                                   stderr=subprocess.STDOUT, check=False)
    if completed.returncode:
        lines = build_log.read_text(encoding="utf-8", errors="replace").splitlines()
        findings = [line for line in lines if "error:" in line or "undefined symbol" in line]
        print("Host compile failed; diagnostics:")
        print("\n".join(findings[:40] or lines[-40:]))
        print(f"Full log: {build_log}")
        return completed.returncode

    ready_raw = args.build_dir / "ready.rgb565"
    task_open_raw = args.build_dir / "task_open.rgb565"
    compact_raw = args.build_dir / "focus_compact.rgb565"
    expanded_raw = args.build_dir / "focus_expanded.rgb565"
    limited_raw = args.build_dir / "task_open_limited.rgb565"
    tapped_raw = args.build_dir / "task_limited_tapped.rgb565"
    subprocess.run([str(executable), str(ready_raw), str(task_open_raw),
                    str(compact_raw), str(expanded_raw), str(limited_raw),
                    str(tapped_raw)],
                   cwd=ROOT, check=True)
    results = {
        "renderer": "LVGL 8.3 repository sources; RGB565 software draw",
        "resolution": [WIDTH, HEIGHT],
        "state": "fixed host preview fixture; no physical hardware",
        "sdkconfig_sha256": hashlib.sha256((ROOT / "sdkconfig").read_bytes()).hexdigest(),
        "source_sha256": {
            str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in source_paths if path.name in
            {"ui.c", "ui_home_animation.c", "ui_home_assets.c"}
        },
        "ready": write_png(ready_raw, args.output_dir / "READY.png"),
        "task_open": write_png(task_open_raw, args.output_dir / "TASK_OPEN.png"),
        "focus_compact": write_png(compact_raw, args.output_dir / "FOCUS_COMPACT.png"),
        "focus_expanded": write_png(expanded_raw, args.output_dir / "FOCUS_EXPANDED.png"),
        "task_open_limited": write_png(
            limited_raw, args.output_dir / "TASK_OPEN_LIMITED.png"),
        "task_limited_tapped": write_png(
            tapped_raw, args.output_dir / "TASK_LIMITED_TAPPED.png"),
    }
    if results["ready"]["sha256"] == results["task_open"]["sha256"]:
        raise RuntimeError("task swipe did not change the rendered screen")
    if results["focus_compact"]["sha256"] == results["focus_expanded"]["sha256"]:
        raise RuntimeError("robot click did not change the rendered screen")
    if results["task_open_limited"]["sha256"] == results["task_limited_tapped"]["sha256"]:
        raise RuntimeError("limited completion tap did not show feedback")
    (args.output_dir / "manifest.json").write_text(
        json.dumps(results, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(results, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
