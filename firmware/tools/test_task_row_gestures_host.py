#!/usr/bin/env python3
"""Exercise task-row gestures through the repository's actual LVGL pointer loop.

The matrix uses the native UI build inputs from render_ui_host.py. Each case
starts a fresh process and feeds touch samples 30 ms apart, including the
release sample. No device, serial port, firmware image, or device storage is
involved. The C harness inspects the touched LVGL row and counts real runtime
selection calls, rather than matching source text or synthesized UI events.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import subprocess
import sys
from dataclasses import dataclass

import render_ui_host as preview


DEFAULT_BUILD = pathlib.Path("build-host/StudyPal-StarV3-gesture-matrix")


@dataclass(frozen=True)
class Case:
    name: str
    row: int
    dx: int
    dy: int
    duration_ms: int
    preopen: bool = False
    start_on_button: bool = False
    expected_open: bool = False
    expected_scroll: bool = False
    expected_selection: int = 0
    expected_completion: int = 0


# A 60 ms gesture has one pressed move and one release; the release itself
# carries the final coordinate. This catches paths that require a long press
# or classify only during LV_EVENT_PRESSING.
CASES = tuple(
    case
    for duration in (60, 90, 120, 180)
    for case in (
        Case(f"right_horizontal_{duration}", 0, 48, 0, duration,
             expected_open=True),
        Case(f"right_diagonal_{duration}", 1, 48, 24, duration,
             expected_open=True),
        Case(f"left_horizontal_{duration}", 0, -48, 0, duration,
             preopen=True),
        Case(f"left_diagonal_{duration}", 1, -48, -24, duration,
             preopen=True),
    )
) + (
    Case("right_diagonal_up_120", 1, 48, -24, 120,
         expected_open=True),
    Case("left_diagonal_down_120", 1, -48, 24, 120,
         preopen=True),
    Case("vertical_scroll_120", 2, 0, -72, 120,
         expected_scroll=True),
    Case("tap_slop_x13_90", 0, 13, 0, 90),
    Case("tap_slop_diagonal_90", 0, 13, 13, 90),
    Case("tap_within_slop_x12_90", 0, 12, 0, 90,
         expected_selection=1),
    Case("button_left_fast_60", 0, -48, 0, 60,
         preopen=True, start_on_button=True),
    Case("button_left_diagonal_120", 1, -48, 12, 120,
         preopen=True, start_on_button=True),
    Case("button_right_drag_90", 0, 48, 0, 90,
         preopen=True, start_on_button=True, expected_open=True),
    Case("button_short_drag_not_tap_90", 0, -13, 0, 90,
         preopen=True, start_on_button=True, expected_open=True),
    Case("button_tap_90", 0, 0, 0, 90,
         preopen=True, start_on_button=True, expected_completion=1),
)


HARNESS_SUFFIX = r'''
static unsigned selection_calls;
static int last_selection = -1;

typedef struct {
    char events[128];
    unsigned used;
    unsigned scroll_begin;
    unsigned scroll_end;
} trace_t;

static void mark(trace_t *trace, char code) {
    if (trace->used + 1 < sizeof(trace->events)) {
        trace->events[trace->used++] = code;
        trace->events[trace->used] = '\0';
    }
}

static void face_event(lv_event_t *event) {
    trace_t *trace = lv_event_get_user_data(event);
    switch (lv_event_get_code(event)) {
        case LV_EVENT_PRESSING: mark(trace, 'p'); break;
        case LV_EVENT_RELEASED: mark(trace, 'R'); break;
        case LV_EVENT_CLICKED: mark(trace, 'C'); break;
        case LV_EVENT_PRESS_LOST: mark(trace, 'L'); break;
        case LV_EVENT_GESTURE: mark(trace, 'G'); break;
        default: break;
    }
}

static void list_event_trace(lv_event_t *event) {
    trace_t *trace = lv_event_get_user_data(event);
    if (lv_event_get_target(event) != lv_event_get_current_target(event)) return;
    if (lv_event_get_code(event) == LV_EVENT_SCROLL_BEGIN) {
        ++trace->scroll_begin;
        mark(trace, 'S');
    } else if (lv_event_get_code(event) == LV_EVENT_SCROLL_END) {
        ++trace->scroll_end;
        mark(trace, 'E');
    }
}

static void seed_tasks(void) {
    memset(&state, 0, sizeof(state));
    state.ui_state = FOCUS_STATE_SETUP;
    state.mode = FOCUS_MODE_TIMED;
    state.phase = FOCUS_PHASE_READY;
    state.minutes = 25;
    state.selected_task = -1;
    state.task_count = 8; /* Enough content for genuine list scrolling. */
    for (int i = 0; i < 8; ++i) {
        snprintf(state.tasks[i].occurrence_id,
                 sizeof(state.tasks[i].occurrence_id), "host-occurrence-%d", i);
        snprintf(state.tasks[i].task_id,
                 sizeof(state.tasks[i].task_id), "host-task-%d", i);
        snprintf(state.tasks[i].title,
                 sizeof(state.tasks[i].title), "Host gesture task %d", i);
    }
}

static int sample_gesture(int x, int y, int dx, int dy, int duration_ms,
                          bool expect_button,
                          lv_obj_t **out_face, lv_obj_t **out_list,
                          trace_t *trace) {
    int intervals = duration_ms / 30;
    pointer_sample(x, y, true);
    lv_obj_t *target = pointer->proc.types.pointer.act_obj;
    if (!target) return 10;
    lv_obj_t *slot = lv_obj_get_parent(target);
    lv_obj_t *list = slot ? lv_obj_get_parent(slot) : NULL;
    if (!list || !lv_obj_has_flag(list, LV_OBJ_FLAG_SCROLLABLE)) return 11;
    lv_obj_t *button = lv_obj_get_child(slot, 0);
    lv_obj_t *face = lv_obj_get_child(slot, 1);
    if (target != (expect_button ? button : face)) return 13;
    if (trace) {
        mark(trace, 'P');
        lv_obj_add_event_cb(target, face_event, LV_EVENT_ALL, trace);
        lv_obj_add_event_cb(list, list_event_trace, LV_EVENT_ALL, trace);
    }
    for (int step = 1; step < intervals; ++step) {
        pointer_sample(x + dx * step / intervals,
                       y + dy * step / intervals, true);
    }
    pointer_sample(x + dx, y + dy, false);
    *out_face = face;
    *out_list = list;
    return 0;
}

int main(int argc, char **argv) {
    if (argc != 8) return 2;
    int row = atoi(argv[1]);
    int dx = atoi(argv[2]);
    int dy = atoi(argv[3]);
    int duration_ms = atoi(argv[4]);
    bool preopen = atoi(argv[5]) != 0;
    bool start_on_button = atoi(argv[6]) != 0;
    const char *name = argv[7];
    if (row < 0 || row > 2 || duration_ms < 60 || duration_ms > 180 ||
        duration_ms % 30 != 0) return 2;

    lv_init();
    lv_disp_draw_buf_t draw;
    lv_disp_draw_buf_init(&draw, draw_pixels, NULL, W * DRAW_ROWS);
    lv_disp_drv_t driver;
    lv_disp_drv_init(&driver);
    driver.hor_res = W;
    driver.ver_res = H;
    driver.flush_cb = flush;
    driver.draw_buf = &draw;
    if (!lv_disp_drv_register(&driver)) return 3;
    lv_indev_drv_t pointer_driver;
    lv_indev_drv_init(&pointer_driver);
    pointer_driver.type = LV_INDEV_TYPE_POINTER;
    pointer_driver.read_cb = read_pointer;
    pointer = lv_indev_drv_register(&pointer_driver);
    if (!pointer) return 3;

    seed_tasks();
    client_capable = true;
    ui_init();
    ui_render(&state);
    lv_obj_update_layout(lv_scr_act());

    lv_obj_t *face = NULL;
    lv_obj_t *list = NULL;
    int y = 151 + row * 48;
    int start_x = start_on_button ? 588 : preopen ? 690 : 640;
    if (preopen) {
        int error = sample_gesture(640, y, 50, 0, 120,
                                   false, &face, &list, NULL);
        if (error) return error;
        if (lv_obj_get_x(face) <= 0) {
            fprintf(stderr, "preopen failed: face_x=%d\n", lv_obj_get_x(face));
            return 12;
        }
        lv_obj_update_layout(lv_scr_act());
    }

    trace_t trace = {0};
    int error = sample_gesture(start_x, y, dx, dy, duration_ms,
                               start_on_button, &face, &list, &trace);
    if (error) return error;
    int face_x = lv_obj_get_x(face);
    int scroll_y = lv_obj_get_scroll_y(list);
    int other_open = 0;
    for (int i = 0; i < 8; ++i) {
        if (i == row) continue;
        lv_obj_t *slot = lv_obj_get_child(list, i + 1);
        lv_obj_t *other_face = slot ? lv_obj_get_child(slot, 1) : NULL;
        if (other_face && lv_obj_get_x(other_face) > 0) ++other_open;
    }
    printf("{\"case\":\"%s\",\"row\":%d,\"from\":[%d,%d],"
           "\"to\":[%d,%d],\"duration_ms\":%d,\"face_x\":%d,"
           "\"scroll_y\":%d,\"other_open\":%d,"
           "\"selection_calls\":%u,\"last_selection\":%d,"
           "\"completion_calls\":%u,\"scroll_begin\":%u,"
           "\"scroll_end\":%u,\"events\":\"%s\"}\n",
           name, row, start_x, y, start_x + dx, y + dy, duration_ms,
           face_x, scroll_y, other_open, selection_calls, last_selection,
           accepted_completion_calls, trace.scroll_begin, trace.scroll_end,
           trace.events);
    return 0;
}
'''


def harness_source() -> str:
    base, separator, _ = preview.HARNESS.partition("static int save_frame(")
    if not separator:
        raise RuntimeError("render_ui_host.py harness structure changed")
    select_stub = "esp_err_t focus_runtime_select_task(size_t index) { (void)index; return ESP_OK; }"
    replacement = ("esp_err_t focus_runtime_select_task(size_t index) { "
                   "++selection_calls; last_selection = (int)index; return ESP_OK; }")
    # Place counters before the existing runtime stand-ins.
    anchor = "int board_width(void)"
    base = base.replace(anchor,
                        "static unsigned selection_calls;\n"
                        "static int last_selection = -1;\n\n" + anchor, 1)
    base = base.replace(select_stub, replacement, 1)
    base = base.replace("lv_tick_inc(40);", "lv_tick_inc(30);", 1)
    if select_stub in base or "lv_tick_inc(40);" in base:
        raise RuntimeError("render_ui_host.py runtime stand-ins changed")
    # The definitions above the seed are shared verbatim with the preview.
    return base + HARNESS_SUFFIX.replace(
        "static unsigned selection_calls;\nstatic int last_selection = -1;\n", "", 1)


def build(args: argparse.Namespace) -> pathlib.Path:
    args.build_dir.mkdir(parents=True, exist_ok=True)
    for name, body in preview.HEADERS.items():
        (args.build_dir / name).write_text(body, encoding="utf-8")
    (args.build_dir / "sdkconfig.h").write_text(
        preview.host_sdkconfig(), encoding="utf-8")
    c_source = args.build_dir / "task_row_gesture_matrix.c"
    c_source.write_text(harness_source(), encoding="utf-8")
    root = preview.ROOT
    lvgl = root / "components" / "lvgl"
    sources = [
        *sorted((lvgl / "src").rglob("*.c")),
        *(root / "main" / name for name in (
            "ui.c", "ui_home_animation.c", "ui_home_animation_core.c",
            "ui_home_assets.c", "font_cn_18.c", "font_cn_24.c",
            "font_digits_64.c", "focus_model.c")),
        c_source,
    ]
    def relative_or_absolute(path: pathlib.Path) -> str:
        try:
            return str(path.relative_to(root))
        except ValueError:
            return str(path)

    executable = args.build_dir / "task_row_gesture_matrix.exe"
    command = [str(args.zig), "cc", "-std=c11", "-O0",
               "-Wno-bitfield-constant-conversion",
               "-DLV_LVGL_H_INCLUDE_SIMPLE=1", "-include",
               str(args.build_dir / "sdkconfig.h"), "-I", str(args.build_dir),
               "-I", str(root / "main"), "-I", str(root / "components"),
               "-I", str(lvgl),
               *(relative_or_absolute(path) for path in sources),
               "-o", str(executable)]
    build_log = args.build_dir / "build.log"
    print(f"Compiling {len(sources)} real LVGL/UI C sources...", flush=True)
    with build_log.open("w", encoding="utf-8", errors="replace") as log:
        result = subprocess.run(command, cwd=root, stdout=log,
                                stderr=subprocess.STDOUT, timeout=300,
                                check=False)
    if result.returncode:
        lines = build_log.read_text(encoding="utf-8", errors="replace").splitlines()
        findings = [line for line in lines if "error:" in line or "undefined symbol" in line]
        raise RuntimeError("host compile failed:\n" +
                           "\n".join(findings[:30] or lines[-30:]) +
                           f"\nFull log: {build_log}")
    return executable


def evaluate(case: Case, actual: dict) -> list[str]:
    failures = []
    is_open = actual["face_x"] > 0
    if is_open != case.expected_open:
        failures.append(f"open={is_open}, expected {case.expected_open}")
    if actual["other_open"]:
        failures.append(f"{actual['other_open']} other row(s) opened")
    if (actual["scroll_y"] > 0) != case.expected_scroll:
        failures.append(f"scroll_y={actual['scroll_y']}, expected_scroll={case.expected_scroll}")
    if actual["selection_calls"] != case.expected_selection:
        failures.append("selection_calls=" + str(actual["selection_calls"]) +
                        f", expected {case.expected_selection}")
    if case.expected_selection and actual["last_selection"] != case.row:
        failures.append(f"selected row={actual['last_selection']}, expected {case.row}")
    if actual["completion_calls"] != case.expected_completion:
        failures.append("completion_calls=" + str(actual["completion_calls"]) +
                        f", expected {case.expected_completion}")
    if case.expected_scroll and not actual["scroll_begin"]:
        failures.append("LV_EVENT_SCROLL_BEGIN missing")
    return failures


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zig", type=pathlib.Path, default=preview.DEFAULT_ZIG)
    parser.add_argument("--build-dir", type=pathlib.Path, default=DEFAULT_BUILD)
    args = parser.parse_args()
    if not args.zig.is_file():
        parser.error(f"Zig C compiler not found: {args.zig}")
    try:
        executable = build(args)
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(f"BUILD FAIL: {error}", file=sys.stderr)
        return 2

    failed = 0
    for case in CASES:
        command = [str(executable), str(case.row), str(case.dx), str(case.dy),
                   str(case.duration_ms), str(int(case.preopen)),
                   str(int(case.start_on_button)), case.name]
        try:
            result = subprocess.run(command, cwd=preview.ROOT, text=True,
                                    capture_output=True, timeout=10, check=False)
            if result.returncode:
                raise RuntimeError(f"exit={result.returncode}, stderr={result.stderr.strip()}")
            actual = json.loads(result.stdout.strip().splitlines()[-1])
            failures = evaluate(case, actual)
        except (IndexError, ValueError, OSError, RuntimeError,
                subprocess.TimeoutExpired) as error:
            actual = {}
            failures = [str(error)]
        if failures:
            failed += 1
            print(f"FAIL {case.name}: {'; '.join(failures)}; observed={actual}")
        else:
            print(f"PASS {case.name}: x={actual['face_x']} "
                  f"scroll={actual['scroll_y']} select={actual['selection_calls']} "
                  f"complete={actual['completion_calls']} events={actual['events']}")
    print(f"Result: {len(CASES) - failed}/{len(CASES)} passed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
