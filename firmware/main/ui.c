#include "ui.h"

#include "acceptance_test.h"
#include "board.h"
#include "focus_archive.h"
#include "focus_runtime.h"
#include "relay_driver.h"
#include "ui_home_animation.h"
#include "ui_home_assets.h"
#include "lvgl.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

LV_FONT_DECLARE(font_cn_18);
LV_FONT_DECLARE(font_cn_24);
LV_FONT_DECLARE(font_digits_64);

enum {
    DESIGN_WIDTH = 800,
    DESIGN_HEIGHT = 480,
    ARC_X = 288,
    ARC_Y = 128,
    ARC_SIZE = 224,
    CENTER_X = 328,
    CENTER_Y = 168,
    CENTER_SIZE = 144,
    TASK_X = 552,
    TASK_Y = 80,
    TASK_WIDTH = 232,
    TASK_HEIGHT = 304,
    TASK_PADDING = 4,
    TASK_ROW_HEIGHT = 48,
    TASK_FACE_HEIGHT = 44,
    TASK_REVEAL_WIDTH = 48,
    TASK_TITLE_CLOSED_WIDTH = 153,
    TASK_TITLE_OPEN_WIDTH = 110,
    LOCK_X = 552,
    LOCK_Y = 400,
    LOCK_WIDTH = 232,
    LOCK_HEIGHT = 48,
    STATUS_Y = 456,
    STATUS_HEIGHT = 22,
    STATUS_LOCK_X = 536,
    STATUS_LOCK_WIDTH = 252,
    ARC_TRACK_WIDTH = 4,
    ARC_PROGRESS_WIDTH = 6,
    ARC_EXTRA_CLICK = 16,
    ARC_HIT_INNER_RADIUS = 102,
    ARC_HIT_OUTER_RADIUS = 126,
    CENTER_DRAG_THRESHOLD = 12,
    ROW_SWIPE_THRESHOLD = 28,
    ROW_SCROLL_THRESHOLD = 16,
    ROW_TAP_SLOP = 12,
    COMPLETION_NOTICE_MS = 5000,
    MAX_HITS = FOCUS_MAX_TASKS * 2 + 16,
};

_Static_assert(ARC_X + ARC_SIZE == 512, "V3 arc geometry changed");
_Static_assert(CENTER_X + CENTER_SIZE == 472, "V3 center geometry changed");
_Static_assert(TASK_Y + TASK_HEIGHT < LOCK_Y, "task list overlaps lock bar");
_Static_assert(LOCK_Y + LOCK_HEIGHT < STATUS_Y, "lock bar overlaps status bar");
_Static_assert(STATUS_LOCK_X + STATUS_LOCK_WIDTH == DESIGN_WIDTH - 12,
               "lock countdown must keep the status bar right margin");
_Static_assert(TASK_REVEAL_WIDTH + 43 + TASK_TITLE_OPEN_WIDTH <=
                   TASK_WIDTH - 16 - TASK_PADDING * 2,
               "opened task title must fit in the clipped row");
_Static_assert(FOCUS_TIMER_MIN_MINUTES % FOCUS_MINUTE_STEP == 0,
               "timer minimum must align to the dial step");
_Static_assert(FOCUS_DEFAULT_MINUTES % FOCUS_MINUTE_STEP == 0,
               "timer default must align to the dial step");
_Static_assert(FOCUS_MAX_MINUTES % FOCUS_MINUTE_STEP == 0,
               "timer maximum must align to the dial step");

static const uint32_t COLOR_PANEL = 0x122033;
static const uint32_t COLOR_PANEL_DARK = 0x0b1624;
static const uint32_t COLOR_INK = 0xf2e9d7;
static const uint32_t COLOR_MUTED = 0xaab4bd;
static const uint32_t COLOR_RING_BG = 0x6d8494;
static const uint32_t COLOR_RING = 0xd8b77b;
static const uint32_t COLOR_DIAL_PROGRESS = 0xe1c38d;
static const uint32_t COLOR_TIMER = 0xeadfca;
static const uint32_t COLOR_TIMER_HINT = 0xb9c5cc;
static const uint32_t COLOR_SELECTED = 0x8ba6b2;
static const uint32_t COLOR_WARNING = 0xe0b475;

typedef enum {
    GESTURE_UNDECIDED = 0,
    GESTURE_SCROLL,
    GESTURE_SWIPE_RIGHT,
    GESTURE_SWIPE_LEFT,
} row_gesture_t;

typedef struct {
    lv_obj_t *slot;
    lv_obj_t *completion_button;
    lv_obj_t *completion_label;
    lv_obj_t *face;
    lv_obj_t *accent;
    lv_obj_t *ordinal;
    lv_obj_t *title;
    char occurrence_id[FOCUS_ID_BYTES];
    char pressed_occurrence_id[FOCUS_ID_BYTES];
    uint32_t pressed_binding_epoch;
    bool bound;
    row_gesture_t gesture;
    lv_point_t pressed_at;
    uint32_t presentation_key;
    bool presentation_valid;
} task_row_t;

typedef struct {
    lv_obj_t *object;
    int action;
    int argument;
    const char *name;
} hit_target_t;

typedef struct {
    lv_obj_t *background_layer;
    lv_obj_t *background_image;
    lv_obj_t *scene_layer;
    lv_obj_t *ui_layer;
    lv_obj_t *modal_layer;
    lv_obj_t *time_arc;
    lv_obj_t *center_hit;
    lv_obj_t *time_shadow;
    lv_obj_t *time_label;
    lv_obj_t *time_hint;
    lv_obj_t *task_panel;
    lv_obj_t *task_count_pill;
    lv_obj_t *task_count_label;
    lv_obj_t *task_list;
    lv_obj_t *empty_tasks;
    lv_obj_t *lock_bar;
    lv_obj_t *lock_button;
    lv_obj_t *lock_title;
    lv_obj_t *lock_button_label;
    lv_obj_t *lock_indicator;
    lv_obj_t *lock_state_pill;
    lv_obj_t *robot_hotspot;
    lv_obj_t *robot_badge;
    lv_obj_t *robot_badge_label;
    lv_obj_t *status_bar;
    lv_obj_t *status_label;
    lv_obj_t *lock_countdown_label;
    lv_obj_t *modal_card;
    lv_obj_t *modal_cancel;
    lv_obj_t *modal_confirm;
} ui_objects_t;

static ui_objects_t objects;
static task_row_t rows[FOCUS_MAX_TASKS];
static hit_target_t hit_targets[MAX_HITS];
static int screen_width;
static int screen_height;
static size_t hit_count;
static uint64_t queue_signature = UINT64_MAX;
static task_row_t *open_row;
static bool initialized;
static bool focus_view_was_active;
static bool focus_controls_expanded;
static bool suppress_arc_event;
static bool arc_preview_active;
static bool arc_changed;
static uint16_t preview_minutes = FOCUS_DEFAULT_MINUTES;
static lv_point_t center_pressed_at;
static bool center_dragged;
static uint32_t completion_notice_tick;
static bool completion_notice_active;
static const char *completion_notice_text;
static uint32_t binding_epoch;
static ui_debug_stats_t debug_stats;
static int cached_arc_min = INT32_MIN;
static int cached_arc_max = INT32_MIN;
static int cached_arc_value = INT32_MIN;
static bool lock_visual_valid;
static bool lock_visual_on;
static bool lock_visual_allowed;
static bool lock_visual_warning;
static bool robot_visual_valid;
static bool robot_visual_expanded;

static int sx(int value) { return screen_width == DESIGN_WIDTH ? value : value * screen_width / DESIGN_WIDTH; }
static int sy(int value) { return screen_height == DESIGN_HEIGHT ? value : value * screen_height / DESIGN_HEIGHT; }
static int sw(int value) { return screen_width == DESIGN_WIDTH ? value : value * screen_width / DESIGN_WIDTH; }
static int sh(int value) { return screen_height == DESIGN_HEIGHT ? value : value * screen_height / DESIGN_HEIGHT; }

static void set_hidden(lv_obj_t *object, bool hidden)
{
    if (lv_obj_has_flag(object, LV_OBJ_FLAG_HIDDEN) == hidden) return;
    if (hidden) lv_obj_add_flag(object, LV_OBJ_FLAG_HIDDEN);
    else lv_obj_clear_flag(object, LV_OBJ_FLAG_HIDDEN);
}

static void set_timer_interactive(lv_obj_t *object, bool enabled)
{
    if (lv_obj_has_flag(object, LV_OBJ_FLAG_CLICKABLE) != enabled) {
        if (enabled) lv_obj_add_flag(object, LV_OBJ_FLAG_CLICKABLE);
        else lv_obj_clear_flag(object, LV_OBJ_FLAG_CLICKABLE);
    }
    if (lv_obj_has_state(object, LV_STATE_DISABLED) == enabled) {
        if (enabled) lv_obj_clear_state(object, LV_STATE_DISABLED);
        else lv_obj_add_state(object, LV_STATE_DISABLED);
    }
}

static void set_label_text(lv_obj_t *object, const char *text)
{
    const char *current = lv_label_get_text(object);
    if (!current || strcmp(current, text) != 0) lv_label_set_text(object, text);
}

static lv_obj_t *make_layer(lv_obj_t *parent)
{
    lv_obj_t *layer = lv_obj_create(parent);
    lv_obj_remove_style_all(layer);
    lv_obj_set_pos(layer, 0, 0);
    lv_obj_set_size(layer, screen_width, screen_height);
    lv_obj_clear_flag(layer, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    return layer;
}

static lv_obj_t *make_panel(lv_obj_t *parent, int x, int y, int width, int height,
                            uint32_t color, lv_opa_t opacity, int radius)
{
    lv_obj_t *panel = lv_obj_create(parent);
    lv_obj_remove_style_all(panel);
    lv_obj_set_pos(panel, sx(x), sy(y));
    lv_obj_set_size(panel, sw(width), sh(height));
    lv_obj_set_style_bg_color(panel, lv_color_hex(color), 0);
    lv_obj_set_style_bg_opa(panel, opacity, 0);
    lv_obj_set_style_radius(panel, sx(radius), 0);
    lv_obj_set_style_clip_corner(panel, true, 0);
    lv_obj_clear_flag(panel, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    return panel;
}

static lv_obj_t *make_label(lv_obj_t *parent, int x, int y, int width, int height,
                            const char *text, uint32_t color, const lv_font_t *font)
{
    lv_obj_t *label = lv_label_create(parent);
    lv_obj_remove_style_all(label);
    lv_obj_set_pos(label, sx(x), sy(y));
    lv_obj_set_size(label, sw(width), sh(height));
    lv_obj_set_style_text_color(label, lv_color_hex(color), 0);
    lv_obj_set_style_text_font(label, font, 0);
    lv_obj_set_style_text_opa(label, LV_OPA_COVER, 0);
    lv_label_set_text(label, text);
    lv_obj_clear_flag(label, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    return label;
}

static lv_obj_t *make_button(lv_obj_t *parent, int x, int y, int width, int height,
                             const char *text, lv_event_cb_t callback, lv_obj_t **label_out)
{
    lv_obj_t *button = lv_btn_create(parent);
    lv_obj_remove_style_all(button);
    lv_obj_set_pos(button, sx(x), sy(y));
    lv_obj_set_size(button, sw(width), sh(height));
    lv_obj_set_style_radius(button, sx(9), 0);
    lv_obj_set_style_bg_opa(button, LV_OPA_COVER, 0);
    lv_obj_set_style_bg_color(button, lv_color_hex(0x26394d), 0);
    lv_obj_set_style_bg_color(button, lv_color_hex(0x3b5368), LV_STATE_PRESSED);
    lv_obj_set_style_bg_color(button, lv_color_hex(0x172535), LV_STATE_DISABLED);
    lv_obj_clear_flag(button, LV_OBJ_FLAG_SCROLLABLE);
    if (callback) lv_obj_add_event_cb(button, callback, LV_EVENT_CLICKED, NULL);
    lv_obj_t *button_label = make_label(button, 0, 0, width, height, text, COLOR_INK, &font_cn_18);
    lv_obj_set_style_text_align(button_label, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_center(button_label);
    if (label_out) *label_out = button_label;
    return button;
}

static void register_hit(lv_obj_t *object, int action, int argument, const char *name)
{
    if (hit_count >= MAX_HITS) return;
    hit_targets[hit_count++] = (hit_target_t){
        .object = object,
        .action = action,
        .argument = argument,
        .name = name,
    };
}

static int find_task_by_occurrence(const focus_runtime_state_t *state, const char *occurrence_id)
{
    if (!state || !occurrence_id || !occurrence_id[0]) return -1;
    for (size_t i = 0; i < state->task_count && i < FOCUS_MAX_TASKS; ++i) {
        if (strncmp(state->tasks[i].occurrence_id, occurrence_id, FOCUS_ID_BYTES) == 0) return (int)i;
    }
    return -1;
}

static int selected_task_index(const focus_runtime_state_t *state)
{
    if (!state || state->selected_task < 0 || state->selected_task >= (int)state->task_count ||
        state->selected_task >= FOCUS_MAX_TASKS) return -1;
    return state->selected_task;
}

static bool focus_view_active(const focus_runtime_state_t *state)
{
    return state && (state->has_active_session ||
                     state->phase == FOCUS_PHASE_COUNTDOWN ||
                     state->phase == FOCUS_PHASE_RUNNING ||
                     state->phase == FOCUS_PHASE_OVERTIME ||
                     state->phase == FOCUS_PHASE_SAVE_RETRY);
}

/* Keep the legacy SETUP -> TASK_PICKER API behind the single-page home while
 * the phase gate below remains the authority for countdown and active states. */
static bool move_runtime_to_setup(bool keep_selection)
{
    const focus_runtime_state_t *state = focus_runtime_state();
    if (state->has_active_session || state->phase != FOCUS_PHASE_READY) return false;
    if (state->ui_state == FOCUS_STATE_TASK_PICKER && keep_selection) {
        return focus_runtime_select_mode(state->mode) == ESP_OK;
    }
    if (state->ui_state != FOCUS_STATE_SETUP) {
        return focus_runtime_return_to_setup() == ESP_OK;
    }
    return true;
}

static bool ensure_timed_setup(bool keep_selection)
{
    if (!move_runtime_to_setup(keep_selection)) return false;
    const focus_runtime_state_t *state = focus_runtime_state();
    if (state->mode != FOCUS_MODE_TIMED) {
        if (focus_runtime_select_mode(FOCUS_MODE_TIMED) != ESP_OK) return false;
    }
    return focus_runtime_state()->ui_state == FOCUS_STATE_SETUP;
}

static void commit_minutes(uint16_t minutes)
{
    const focus_runtime_state_t *before = focus_runtime_state();
    int selected = selected_task_index(before);
    char selected_occurrence[FOCUS_ID_BYTES] = {0};
    if (selected >= 0) {
        snprintf(selected_occurrence, sizeof(selected_occurrence), "%s",
                 before->tasks[selected].occurrence_id);
    }
    bool had_selection = selected_occurrence[0] != '\0';
    if (!ensure_timed_setup(had_selection)) return;
    /* Returning from RESULT clears the selection, so restore the same task
     * first. Selecting a task restores the 25-minute default; committing the
     * dial override must therefore be the final operation. */
    if (had_selection && focus_runtime_confirm_setup() == ESP_OK) {
        const focus_runtime_state_t *after = focus_runtime_state();
        int index = find_task_by_occurrence(after, selected_occurrence);
        if (index >= 0) (void)focus_runtime_select_task((size_t)index);
    }
    if (focus_runtime_set_minutes(minutes) != ESP_OK) return;
    ++debug_stats.minutes_commit_count;
}

static void select_occurrence(const char *occurrence_id)
{
    const focus_runtime_state_t *state = focus_runtime_state();
    if (!state) return;
    if (state->has_active_session || state->phase != FOCUS_PHASE_READY) {
        completion_notice_active = true;
        completion_notice_tick = lv_tick_get();
        completion_notice_text = "专注中不可更换任务";
        return;
    }
    int index = find_task_by_occurrence(state, occurrence_id);
    if (index < 0 || focus_runtime_task_display_completed((size_t)index)) return;
    if (!ensure_timed_setup(false)) return;
    if (focus_runtime_confirm_setup() != ESP_OK) return;
    state = focus_runtime_state();
    index = find_task_by_occurrence(state, occurrence_id);
    if (index >= 0) (void)focus_runtime_select_task((size_t)index);
}

static row_gesture_t classify_row_gesture(row_gesture_t current, int dx, int dy)
{
    if (current != GESTURE_UNDECIDED) return current;
    int abs_dx = abs(dx);
    int abs_dy = abs(dy);
    /* Natural swipes can finish before 250 ms and wander vertically. Decide
     * from dominant displacement, not press duration or a 12 px y cap. */
    if (abs_dx >= ROW_SWIPE_THRESHOLD && abs_dx * 2 >= abs_dy * 3) {
        return dx > 0 ? GESTURE_SWIPE_RIGHT : GESTURE_SWIPE_LEFT;
    }
    if (abs_dy >= ROW_SCROLL_THRESHOLD && abs_dy > abs_dx) return GESTURE_SCROLL;
    return current;
}

static bool radius_squared_is_arc_hit(int32_t distance_squared)
{
    return distance_squared >= ARC_HIT_INNER_RADIUS * ARC_HIT_INNER_RADIUS &&
        distance_squared <= ARC_HIT_OUTER_RADIUS * ARC_HIT_OUTER_RADIUS;
}

bool ui_debug_run_logic_selftest(void)
{
    bool ok = true;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, 27, 4) == GESTURE_UNDECIDED;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, 28, 4) == GESTURE_SWIPE_RIGHT;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, -28, 4) == GESTURE_SWIPE_LEFT;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, 40, 20) == GESTURE_SWIPE_RIGHT;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, -40, 20) == GESTURE_SWIPE_LEFT;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, 10, 20) == GESTURE_SCROLL;
    ok = ok && classify_row_gesture(GESTURE_UNDECIDED, 20, 20) == GESTURE_UNDECIDED;
    ok = ok && classify_row_gesture(GESTURE_SCROLL, 80, 0) == GESTURE_SCROLL;
    ok = ok && classify_row_gesture(GESTURE_SWIPE_RIGHT, -80, 0) == GESTURE_SWIPE_RIGHT;
    ok = ok && abs(12) <= CENTER_DRAG_THRESHOLD;
    ok = ok && abs(13) > CENTER_DRAG_THRESHOLD;
    ok = ok && !radius_squared_is_arc_hit(72 * 72 + 72 * 72);
    ok = ok && !radius_squared_is_arc_hit(101 * 101);
    ok = ok && radius_squared_is_arc_hit(102 * 102);
    ok = ok && radius_squared_is_arc_hit(126 * 126);
    ok = ok && !radius_squared_is_arc_hit(127 * 127);
    return ok;
}

static void close_open_row(void)
{
    if (!open_row) return;
    lv_obj_set_x(open_row->face, 0);
    lv_obj_set_width(open_row->title, sw(TASK_TITLE_CLOSED_WIDTH));
    set_hidden(open_row->completion_button, true);
    open_row = NULL;
}

static void open_completion_row(task_row_t *row)
{
    if (open_row == row) return;
    close_open_row();
    open_row = row;
    set_hidden(row->completion_button, false);
    lv_obj_set_width(row->title, sw(TASK_TITLE_OPEN_WIDTH));
    lv_obj_set_x(row->face, sw(TASK_REVEAL_WIDTH));
    if (!focus_runtime_completion_client_capable()) {
        completion_notice_active = true;
        completion_notice_tick = lv_tick_get();
        completion_notice_text = "完成不可用：请在手机连接并同步";
    }
}

static bool row_press_binding_is_current(const task_row_t *row)
{
    return row && row->bound && row->pressed_binding_epoch == binding_epoch &&
        row->pressed_occurrence_id[0] != '\0' &&
        strncmp(row->pressed_occurrence_id, row->occurrence_id, FOCUS_ID_BYTES) == 0;
}

static void row_event(lv_event_t *event)
{
    task_row_t *row = lv_event_get_user_data(event);
    lv_event_code_t code = lv_event_get_code(event);
    lv_indev_t *indev = lv_event_get_indev(event);
    if (!row || !row->bound) return;
    /* The revealed action is a sibling of the face. Track its drag too, but
     * never interpret a button click as task selection. */
    if (code == LV_EVENT_CLICKED && lv_event_get_target(event) == row->completion_button) return;
    if (code == LV_EVENT_PRESSED) {
        if (open_row && open_row != row) close_open_row();
        row->gesture = GESTURE_UNDECIDED;
        row->pressed_binding_epoch = binding_epoch;
        snprintf(row->pressed_occurrence_id, sizeof(row->pressed_occurrence_id), "%s",
                 row->occurrence_id);
        if (indev) lv_indev_get_point(indev, &row->pressed_at);
    } else if ((code == LV_EVENT_PRESSING || code == LV_EVENT_RELEASED) && indev) {
        if (!row_press_binding_is_current(row)) {
            row->gesture = GESTURE_SCROLL;
            return;
        }
        lv_point_t point;
        lv_indev_get_point(indev, &point);
        row_gesture_t next = classify_row_gesture(row->gesture,
                                                  point.x - row->pressed_at.x,
                                                  point.y - row->pressed_at.y);
        if (next != row->gesture) {
            row->gesture = next;
            if (next == GESTURE_SWIPE_RIGHT) open_completion_row(row);
            else if (next == GESTURE_SWIPE_LEFT && open_row == row) close_open_row();
        }
    } else if (code == LV_EVENT_CLICKED) {
        lv_point_t point = row->pressed_at;
        if (indev) lv_indev_get_point(indev, &point);
        bool should_select = row->gesture == GESTURE_UNDECIDED &&
            abs(point.x - row->pressed_at.x) <= ROW_TAP_SLOP &&
            abs(point.y - row->pressed_at.y) <= ROW_TAP_SLOP &&
            row_press_binding_is_current(row);
        row->gesture = GESTURE_UNDECIDED;
        if (should_select) {
            select_occurrence(row->pressed_occurrence_id);
            ui_render(focus_runtime_state());
        }
        lv_event_stop_bubbling(event);
    } else if (code == LV_EVENT_PRESS_LOST) {
        row->gesture = GESTURE_UNDECIDED;
    }
}

static void completion_event(lv_event_t *event)
{
    task_row_t *row = lv_event_get_user_data(event);
    if (lv_event_get_code(event) != LV_EVENT_CLICKED || !row || !row->bound) return;
    lv_indev_t *indev = lv_event_get_indev(event);
    lv_point_t point = row->pressed_at;
    if (indev) lv_indev_get_point(indev, &point);
    /* LVGL may emit CLICKED after a drag. Only a current, stationary press
     * on the exposed action can submit a completion request. */
    if (open_row != row || row->gesture != GESTURE_UNDECIDED ||
        !row_press_binding_is_current(row) ||
        abs(point.x - row->pressed_at.x) > ROW_TAP_SLOP ||
        abs(point.y - row->pressed_at.y) > ROW_TAP_SLOP) return;
    const focus_runtime_state_t *state = focus_runtime_state();
    int index = find_task_by_occurrence(state, row->occurrence_id);
    esp_err_t error = index >= 0 ? focus_runtime_complete_task((size_t)index) :
        ESP_ERR_NOT_FOUND;
    completion_notice_active = true;
    completion_notice_tick = lv_tick_get();
    if (error == ESP_OK) {
        completion_notice_text = "完成请求已保存，等待手机同步";
        close_open_row();
    } else if (error == ESP_ERR_NOT_SUPPORTED) {
        completion_notice_text = "未提交：请在手机连接并同步设备";
    } else if (error == ESP_ERR_NO_MEM) {
        completion_notice_text = "未提交：请求已满，请先同步手机";
    } else if (error == ESP_ERR_NOT_FOUND) {
        completion_notice_text = "未提交：任务已更新，请重新打开";
        close_open_row();
    } else if (error == ESP_ERR_INVALID_STATE) {
        completion_notice_text = "未提交：当前任务暂不能完成";
    } else {
        completion_notice_text = "未提交：保存失败，请稍后重试";
    }
    ui_render(focus_runtime_state());
    lv_event_stop_bubbling(event);
}

static void list_event(lv_event_t *event)
{
    if (lv_event_get_code(event) != LV_EVENT_SCROLL_BEGIN) return;
    close_open_row();
    /* LVGL can begin vertical scrolling after only 10 px, before our
     * directional threshold is reached. Never reveal an action later in
     * that same contact if the finger turns sideways. */
    for (size_t i = 0; i < FOCUS_MAX_TASKS; ++i) rows[i].gesture = GESTURE_SCROLL;
}

#if CONFIG_FOCUS_PROTOCOL_TEST_UART
static void acceptance_scroll_event(lv_event_t *event)
{
    static lv_coord_t start_y;
    static bool tracking;
    lv_event_code_t code = lv_event_get_code(event);
    lv_obj_t *list = lv_event_get_target(event);
    if (code == LV_EVENT_SCROLL_BEGIN) {
        start_y = lv_obj_get_scroll_y(list);
        tracking = true;
    } else if (code == LV_EVENT_SCROLL && tracking &&
               lv_obj_get_scroll_y(list) != start_y) {
        /* Measure the first visible response to the gesture. Later inertial
         * scrolling belongs to the same interaction and must not create
         * duplicate samples. */
        tracking = false;
        acceptance_test_note_ui_commit("scroll", true);
        lv_obj_invalidate(list);
    } else if (code == LV_EVENT_SCROLL_END && tracking) {
        bool changed = lv_obj_get_scroll_y(list) != start_y;
        tracking = false;
        acceptance_test_note_ui_commit("scroll", changed);
        if (changed) lv_obj_invalidate(list);
    }
}
#endif

static void set_arc_value(int minimum, int maximum, int value)
{
    if (maximum <= minimum) maximum = minimum + 1;
    if (value < minimum) value = minimum;
    if (value > maximum) value = maximum;
    suppress_arc_event = true;
    bool range_changed = minimum != cached_arc_min || maximum != cached_arc_max;
    if (range_changed) {
        lv_arc_set_range(objects.time_arc, minimum, maximum);
        cached_arc_min = minimum;
        cached_arc_max = maximum;
    }
    if (range_changed || value != cached_arc_value) {
        lv_arc_set_value(objects.time_arc, value);
        cached_arc_value = value;
    }
    suppress_arc_event = false;
}

static int minutes_to_arc_value(uint16_t minutes)
{
    return (int)(focus_model_snap_minutes(minutes) / FOCUS_MINUTE_STEP);
}

static uint16_t arc_value_to_minutes(int value)
{
    int minimum = FOCUS_TIMER_MIN_MINUTES / FOCUS_MINUTE_STEP;
    int maximum = FOCUS_MAX_MINUTES / FOCUS_MINUTE_STEP;
    if (value < minimum) value = minimum;
    if (value > maximum) value = maximum;
    return (uint16_t)(value * FOCUS_MINUTE_STEP);
}

static void format_seconds(char *buffer, size_t capacity, uint32_t seconds, bool overtime)
{
    unsigned long minutes = (unsigned long)(seconds / 60u);
    unsigned long remainder = (unsigned long)(seconds % 60u);
    snprintf(buffer, capacity, overtime ? "+%02lu:%02lu" : "%02lu:%02lu", minutes, remainder);
}

static void show_minutes_preview(uint16_t minutes)
{
    char text[24];
    format_seconds(text, sizeof(text), (uint32_t)minutes * 60u, false);
    set_label_text(objects.time_shadow, text);
    set_label_text(objects.time_label, text);
    set_label_text(objects.time_hint, "松手确认时长");
}

static bool point_in_arc_hit_band(const lv_point_t *point)
{
    if (!point || screen_width <= 0 || screen_height <= 0) return false;
    int32_t dx = ((int32_t)point->x - sx(ARC_X + ARC_SIZE / 2)) * DESIGN_WIDTH / screen_width;
    int32_t dy = ((int32_t)point->y - sy(ARC_Y + ARC_SIZE / 2)) * DESIGN_HEIGHT / screen_height;
    int32_t distance_squared = dx * dx + dy * dy;
    return radius_squared_is_arc_hit(distance_squared);
}

static void arc_event(lv_event_t *event)
{
    lv_event_code_t code = lv_event_get_code(event);
    if (code == LV_EVENT_HIT_TEST) {
        lv_hit_test_info_t *hit = lv_event_get_hit_test_info(event);
        if (hit) hit->res = point_in_arc_hit_band(hit->point);
        return;
    }
    if (suppress_arc_event) return;
    if (code == LV_EVENT_PRESSED) {
        arc_preview_active = true;
        arc_changed = false;
        preview_minutes = arc_value_to_minutes(lv_arc_get_value(objects.time_arc));
    } else if (code == LV_EVENT_VALUE_CHANGED && arc_preview_active) {
        int value = lv_arc_get_value(objects.time_arc);
        preview_minutes = arc_value_to_minutes(value);
        arc_changed = true;
        cached_arc_value = value;
        show_minutes_preview(preview_minutes);
    } else if (code == LV_EVENT_RELEASED) {
        bool should_commit = arc_preview_active && arc_changed;
        uint16_t minutes = preview_minutes;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
        uint32_t commits_before = debug_stats.minutes_commit_count;
#endif
        arc_preview_active = false;
        arc_changed = false;
        if (should_commit) commit_minutes(minutes);
        ui_render(focus_runtime_state());
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
        bool committed = debug_stats.minutes_commit_count != commits_before;
        acceptance_test_note_ui_commit("ring", committed);
        if (committed) lv_obj_invalidate(objects.time_arc);
#endif
        lv_event_stop_bubbling(event);
    } else if (code == LV_EVENT_PRESS_LOST) {
        arc_preview_active = false;
        arc_changed = false;
        ui_render(focus_runtime_state());
    }
}

static void center_event(lv_event_t *event)
{
    lv_event_code_t code = lv_event_get_code(event);
    lv_indev_t *indev = lv_event_get_indev(event);
    if (code == LV_EVENT_PRESSED) {
        center_dragged = false;
        if (indev) lv_indev_get_point(indev, &center_pressed_at);
        return;
    }
    if (code == LV_EVENT_PRESSING && indev) {
        lv_point_t point;
        lv_indev_get_point(indev, &point);
        if (abs(point.x - center_pressed_at.x) > CENTER_DRAG_THRESHOLD ||
            abs(point.y - center_pressed_at.y) > CENTER_DRAG_THRESHOLD) {
            center_dragged = true;
        }
        return;
    }
    if (code == LV_EVENT_PRESS_LOST) {
        center_dragged = true;
        return;
    }
    if (code != LV_EVENT_CLICKED) return;
    lv_event_stop_bubbling(event);
    if (center_dragged) {
        center_dragged = false;
        return;
    }
    const focus_runtime_state_t *state = focus_runtime_state();
    if (state->phase == FOCUS_PHASE_COUNTDOWN) {
        (void)focus_runtime_cancel_countdown();
        ui_render(focus_runtime_state());
        return;
    }
    if (state->phase == FOCUS_PHASE_SAVE_RETRY) {
        (void)focus_runtime_retry_save();
        ui_render(focus_runtime_state());
        return;
    }
    if (state->phase == FOCUS_PHASE_RUNNING || state->phase == FOCUS_PHASE_OVERTIME) {
        (void)focus_runtime_request_end();
        ui_render(focus_runtime_state());
        return;
    }
    if (state->ui_state == FOCUS_STATE_RESULT) {
        (void)focus_runtime_return_to_setup();
        ui_render(focus_runtime_state());
        return;
    }
    int selected = selected_task_index(state);
    if (selected < 0 || focus_runtime_task_display_completed((size_t)selected) ||
        state->pending_event_count >= FOCUS_MAX_PENDING_EVENTS || state->storage_error) return;
    if (state->ui_state == FOCUS_STATE_SETUP) {
        if (!ensure_timed_setup(true)) return;
        if (focus_runtime_confirm_setup() != ESP_OK) return;
    } else if (state->mode != FOCUS_MODE_TIMED) {
        if (!ensure_timed_setup(true)) return;
        if (focus_runtime_confirm_setup() != ESP_OK) return;
    }
    (void)focus_runtime_prepare_start();
    ui_render(focus_runtime_state());
}

static void relay_event(lv_event_t *event)
{
    (void)event;
    (void)focus_runtime_set_relay(!relay_is_on());
    ui_render(focus_runtime_state());
}

static void robot_event(lv_event_t *event)
{
    if (lv_event_get_code(event) != LV_EVENT_CLICKED) return;
    lv_event_stop_bubbling(event);
    if (!focus_view_active(focus_runtime_state())) return;
    focus_controls_expanded = !focus_controls_expanded;
    if (!focus_controls_expanded) close_open_row();
    ui_render(focus_runtime_state());
}

static void modal_cancel_event(lv_event_t *event)
{
    (void)event;
    (void)focus_runtime_confirm_end(false);
    ui_render(focus_runtime_state());
}

static void modal_confirm_event(lv_event_t *event)
{
    (void)event;
    (void)focus_runtime_confirm_end(true);
    ui_render(focus_runtime_state());
}

static void modal_block_event(lv_event_t *event)
{
    if (lv_event_get_code(event) == LV_EVENT_CLICKED) lv_event_stop_bubbling(event);
}

static uint64_t hash_bytes(uint64_t hash, const void *data, size_t size)
{
    const uint8_t *bytes = data;
    for (size_t i = 0; i < size; ++i) {
        hash ^= bytes[i];
        hash *= UINT64_C(1099511628211);
    }
    return hash;
}

static uint64_t hash_string(uint64_t hash, const char *text, size_t capacity)
{
    return hash_bytes(hash, text, strnlen(text, capacity));
}

static uint64_t task_list_signature(const focus_runtime_state_t *state)
{
    uint64_t hash = UINT64_C(1469598103934665603);
    hash = hash_bytes(hash, &state->task_count, sizeof(state->task_count));
    for (size_t i = 0; i < state->task_count && i < FOCUS_MAX_TASKS; ++i) {
        const focus_task_t *task = &state->tasks[i];
        hash = hash_string(hash, task->occurrence_id, sizeof(task->occurrence_id));
        hash = hash_string(hash, task->title, sizeof(task->title));
        bool completed = focus_runtime_task_display_completed(i);
        focus_completion_overlay_t overlay = focus_runtime_task_completion_overlay(i);
        hash = hash_bytes(hash, &completed, sizeof(completed));
        hash = hash_bytes(hash, &overlay, sizeof(overlay));
        hash = hash_bytes(hash, &task->planned_minutes, sizeof(task->planned_minutes));
        hash = hash_bytes(hash, &task->task_revision, sizeof(task->task_revision));
        hash = hash_bytes(hash, &task->completion_version, sizeof(task->completion_version));
    }
    return hash;
}

static void bind_task_rows(const focus_runtime_state_t *state)
{
    int old_scroll_y = lv_obj_get_scroll_y(objects.task_list);
    close_open_row();
    ++binding_epoch;
    char count_text[16];
    snprintf(count_text, sizeof(count_text), "%u项", (unsigned)state->task_count);
    set_label_text(objects.task_count_label, count_text);
    size_t visual_index = 0;
    for (int completed_pass = 0; completed_pass <= 1; ++completed_pass) {
        for (size_t source_index = 0;
             source_index < state->task_count && source_index < FOCUS_MAX_TASKS;
             ++source_index) {
            const focus_task_t *task = &state->tasks[source_index];
            bool completed = focus_runtime_task_display_completed(source_index);
            if ((completed ? 1 : 0) != completed_pass) continue;
            task_row_t *row = &rows[visual_index];
            row->bound = true;
            row->gesture = GESTURE_UNDECIDED;
            row->presentation_valid = false;
            snprintf(row->occurrence_id, sizeof(row->occurrence_id), "%s", task->occurrence_id);
            set_label_text(row->title, task->title[0] ? task->title : "未命名任务");
            char ordinal_text[8];
            snprintf(ordinal_text, sizeof(ordinal_text), "%02u", (unsigned)(visual_index + 1));
            set_label_text(row->ordinal, ordinal_text);
            lv_obj_set_y(row->slot, sh((int)visual_index * TASK_ROW_HEIGHT));
            set_hidden(row->slot, false);
            ++visual_index;
        }
    }
    for (size_t i = visual_index; i < FOCUS_MAX_TASKS; ++i) {
        rows[i].bound = false;
        rows[i].presentation_valid = false;
        rows[i].occurrence_id[0] = '\0';
        rows[i].gesture = GESTURE_UNDECIDED;
        set_hidden(rows[i].slot, true);
    }
    set_hidden(objects.empty_tasks, visual_index != 0);
    /* A completion or ACK can re-order rows; do not jerk the list back to
     * the top while the user is looking at a lower item. LVGL clamps if the
     * new content is shorter. */
    lv_obj_scroll_to_y(objects.task_list, old_scroll_y, LV_ANIM_OFF);
    ++debug_stats.list_reflow_count;
}

static void update_task_row_states(const focus_runtime_state_t *state)
{
    int selected = selected_task_index(state);
    const char *selected_occurrence = selected >= 0 ? state->tasks[selected].occurrence_id : NULL;
    bool allow_selection = !state->has_active_session && state->phase == FOCUS_PHASE_READY &&
        state->ui_state != FOCUS_STATE_FOCUSING;
    bool completion_phase = state->phase == FOCUS_PHASE_READY ||
        state->phase == FOCUS_PHASE_RUNNING || state->phase == FOCUS_PHASE_OVERTIME;
    bool completion_client_capable = focus_runtime_completion_client_capable();
    for (size_t i = 0; i < FOCUS_MAX_TASKS; ++i) {
        task_row_t *row = &rows[i];
        if (!row->bound) continue;
        int task_index = find_task_by_occurrence(state, row->occurrence_id);
        bool completed = task_index >= 0 &&
            focus_runtime_task_display_completed((size_t)task_index);
        focus_completion_overlay_t overlay = task_index >= 0 ?
            focus_runtime_task_completion_overlay((size_t)task_index) :
            FOCUS_COMPLETION_OVERLAY_NONE;
        bool is_selected = selected_occurrence &&
            strncmp(selected_occurrence, row->occurrence_id, FOCUS_ID_BYTES) == 0;
        bool allow_completion = task_index >= 0 &&
            focus_runtime_can_complete_task((size_t)task_index);
        bool incomplete = task_index >= 0 && !completed;
        /* The request is still capability-gated in focus_runtime. An
         * unavailable control remains an informational target so a tap can
         * explain why no completion was submitted. */
        bool completion_touchable = incomplete && completion_phase;
        bool row_touchable = incomplete && (allow_selection || completion_phase);
        uint32_t presentation_key = (uint32_t)is_selected |
            ((uint32_t)completed << 1) | ((uint32_t)overlay << 2) |
            ((uint32_t)allow_completion << 5) | ((uint32_t)allow_selection << 6) |
            ((uint32_t)completion_client_capable << 7) |
            ((uint32_t)completion_touchable << 8) | ((uint32_t)row_touchable << 9);
        if (row->presentation_valid && row->presentation_key == presentation_key) continue;
        row->presentation_key = presentation_key;
        row->presentation_valid = true;
        lv_obj_set_style_bg_color(row->face,
                                  lv_color_hex(is_selected ? 0x263f54 :
                                               completed ? 0x142334 : 0x16283a), 0);
        lv_obj_set_style_bg_opa(row->face, is_selected ? 225 : completed ? 142 : 185, 0);
        lv_obj_set_style_border_color(row->face,
                                      lv_color_hex(is_selected ? COLOR_RING : 0x6a8291), 0);
        lv_obj_set_style_border_opa(row->face, is_selected ? 155 : completed ? 26 : 44, 0);
        lv_obj_set_style_bg_color(row->accent, lv_color_hex(COLOR_RING), 0);
        lv_obj_set_style_bg_opa(row->accent, is_selected ? LV_OPA_COVER : LV_OPA_TRANSP, 0);
        lv_obj_set_style_text_color(row->ordinal,
                                    lv_color_hex(is_selected ? COLOR_RING : COLOR_MUTED), 0);
        lv_obj_set_style_text_opa(row->ordinal, completed ? 150 : LV_OPA_COVER, 0);
        lv_obj_set_style_text_color(row->title,
                                    lv_color_hex(completed ? COLOR_MUTED : COLOR_INK), 0);
        lv_obj_set_style_text_opa(row->title, completed ? 175 : LV_OPA_COVER, 0);
        lv_obj_set_style_text_decor(row->title,
                                    completed ? LV_TEXT_DECOR_STRIKETHROUGH : LV_TEXT_DECOR_NONE, 0);
        const char *completion_text = completed ?
            (overlay == FOCUS_COMPLETION_OVERLAY_PENDING ? "待传" :
             overlay == FOCUS_COMPLETION_OVERLAY_SYNCED ? "已传" : "完成") :
            (overlay == FOCUS_COMPLETION_OVERLAY_CONFLICT ||
             overlay == FOCUS_COMPLETION_OVERLAY_DELETED ? "核对" :
             !completion_client_capable && completion_phase ? "受限" :
             !allow_completion && completion_phase ? "稍后" : "完成");
        set_label_text(row->completion_label, completion_text);
        lv_obj_set_style_bg_color(row->completion_button,
                                  lv_color_hex(allow_completion ? 0x51432f : 0x25313c), 0);
        lv_obj_set_style_border_color(row->completion_button,
                                      lv_color_hex(allow_completion ? COLOR_RING : 0x71808b), 0);
        lv_obj_set_style_border_opa(row->completion_button,
                                    allow_completion ? 118 : 70, 0);
        lv_obj_set_style_text_color(row->completion_label,
                                    lv_color_hex(allow_completion ? 0xf5dfb6 : COLOR_WARNING), 0);
        if (completion_touchable) {
            lv_obj_add_flag(row->completion_button, LV_OBJ_FLAG_CLICKABLE);
            lv_obj_clear_state(row->completion_button, LV_STATE_DISABLED);
        } else {
            lv_obj_clear_flag(row->completion_button, LV_OBJ_FLAG_CLICKABLE);
            lv_obj_add_state(row->completion_button, LV_STATE_DISABLED);
        }
        if (row_touchable) lv_obj_add_flag(row->face, LV_OBJ_FLAG_CLICKABLE);
        else lv_obj_clear_flag(row->face, LV_OBJ_FLAG_CLICKABLE);
    }
}

static void update_arc_and_center(const focus_runtime_state_t *state)
{
    bool countdown = state->phase == FOCUS_PHASE_COUNTDOWN;
    bool save_retry = state->phase == FOCUS_PHASE_SAVE_RETRY;
    bool active = state->phase == FOCUS_PHASE_RUNNING || state->phase == FOCUS_PHASE_OVERTIME ||
        save_retry || state->has_active_session;
    bool result = !active && state->ui_state == FOCUS_STATE_RESULT;
    bool adjustable = !active && !countdown && state->phase == FOCUS_PHASE_READY;
    int selected = selected_task_index(state);
    bool can_start = selected >= 0 &&
        !focus_runtime_task_display_completed((size_t)selected) &&
        state->pending_event_count < FOCUS_MAX_PENDING_EVENTS && !state->storage_error &&
        state->phase == FOCUS_PHASE_READY && focus_archive_can_start();
    char time_text[32];
    const char *hint;

    if (arc_preview_active && adjustable) {
        show_minutes_preview(preview_minutes);
    } else if (countdown) {
        unsigned long seconds = (unsigned long)((state->countdown_remaining_ms + 999u) / 1000u);
        if (seconds > 3u) seconds = 3u;
        snprintf(time_text, sizeof(time_text), "%lu", seconds);
        set_label_text(objects.time_shadow, time_text);
        set_label_text(objects.time_label, time_text);
        set_label_text(objects.time_hint, state->storage_error ?
                       "开始记录失败 · 点击重试" : "准备中 · 点击取消");
    } else if (save_retry) {
        format_seconds(time_text, sizeof(time_text), state->effective_seconds, false);
        set_label_text(objects.time_shadow, time_text);
        set_label_text(objects.time_label, time_text);
        set_label_text(objects.time_hint, "保存失败 · 点击重试");
    } else if (active && state->mode == FOCUS_MODE_TIMED) {
        if (state->phase == FOCUS_PHASE_OVERTIME) {
            format_seconds(time_text, sizeof(time_text), state->overtime_seconds, true);
            hint = "计划已到，继续专注";
        } else {
            format_seconds(time_text, sizeof(time_text), state->remaining_seconds, false);
            hint = "点击圆心结束";
        }
        set_label_text(objects.time_shadow, time_text);
        set_label_text(objects.time_label, time_text);
        set_label_text(objects.time_hint, hint);
    } else if (active) {
        format_seconds(time_text, sizeof(time_text), state->effective_seconds, false);
        set_label_text(objects.time_shadow, time_text);
        set_label_text(objects.time_label, time_text);
        set_label_text(objects.time_hint, "旧自由记录 · 点击结束");
    } else if (result) {
        format_seconds(time_text, sizeof(time_text), state->effective_seconds, false);
        set_label_text(objects.time_shadow, time_text);
        set_label_text(objects.time_label, time_text);
        set_label_text(objects.time_hint, "已保存 · 点圆心返回");
        set_arc_value(FOCUS_TIMER_MIN_MINUTES / FOCUS_MINUTE_STEP,
                      FOCUS_MAX_MINUTES / FOCUS_MINUTE_STEP,
                      minutes_to_arc_value(state->minutes));
    } else {
        preview_minutes = state->minutes;
        format_seconds(time_text, sizeof(time_text), (uint32_t)state->minutes * 60u, false);
        set_label_text(objects.time_shadow, time_text);
        set_label_text(objects.time_label, time_text);
        set_label_text(objects.time_hint, can_start ? "点击圆心开始" : "请先选择任务");
        set_arc_value(FOCUS_TIMER_MIN_MINUTES / FOCUS_MINUTE_STEP,
                      FOCUS_MAX_MINUTES / FOCUS_MINUTE_STEP,
                      minutes_to_arc_value(state->minutes));
    }

    set_timer_interactive(objects.time_arc, adjustable);
    bool center_enabled = active || countdown || result || can_start;
    set_timer_interactive(objects.center_hit, center_enabled);
}

static const char *friendly_status(const focus_runtime_state_t *state)
{
    if (completion_notice_active) {
        if (lv_tick_elaps(completion_notice_tick) < COMPLETION_NOTICE_MS) {
            return completion_notice_text;
        }
        completion_notice_active = false;
    }
    if (open_row && !focus_runtime_completion_client_capable()) {
        return "完成不可用：请在手机连接并同步";
    }
    if (state->phase == FOCUS_PHASE_COUNTDOWN) {
        return state->storage_error ? "开始记录失败，点击圆心重试" :
            "准备中，点击圆心可取消";
    }
    if (state->phase == FOCUS_PHASE_OVERTIME) return "计划已到，继续专注";
    if (state->phase == FOCUS_PHASE_SAVE_RETRY) return "结果已冻结，点击圆心重试保存";
    bool completion_synced = false;
    for (size_t index = 0; index < state->task_count; ++index) {
        focus_completion_overlay_t overlay =
            focus_runtime_task_completion_overlay(index);
        if (overlay == FOCUS_COMPLETION_OVERLAY_CONFLICT) {
            return "任务状态冲突，请在手机核对";
        }
        if (overlay == FOCUS_COMPLETION_OVERLAY_DELETED) {
            return "任务已删除，请在手机核对";
        }
        if (overlay == FOCUS_COMPLETION_OVERLAY_SYNCED) completion_synced = true;
    }
    if (state->phase == FOCUS_PHASE_READY) {
        focus_archive_state_t archive;
        focus_archive_get_state(&archive);
        const char *hint = focus_archive_user_hint(
            archive.last_status, archive.start_blocked,
            archive.retry_waiting,
            archive.study_unarchived + archive.completion_unarchived);
        if (hint) return hint;
    }
    if (focus_runtime_pending_completion_count()) return "任务完成请求已保存，等待手机同步";
    if (completion_synced) return "任务完成状态已同步";
    if (state->storage_error) return "记录保存遇到问题，请重试";
    if (state->ui_state == FOCUS_STATE_RESULT) {
        return state->pending_event_count ? "记录已保存，等待手机同步" : "记录已同步，可以开始下一次专注";
    }
    if (strcmp(state->message, "专注进行中；有效时间按单调时钟计算") == 0) {
        return "正在记录本次专注，请按自己的节奏继续";
    }
    if (strcmp(state->message, "继电器已打开") == 0) return "锁控输出已开启";
    if (strcmp(state->message, "继电器已关闭") == 0) return "锁控输出已关闭";
    if (strcmp(state->message, "继电器操作失败") == 0) return "锁控输出操作失败";
    if (strcmp(state->message, "专注中无法控制继电器，请先结束专注") == 0) {
        return "专注进行中，锁控输出暂不可调";
    }
    if (state->task_count == 0) return "暂无任务，等待手机同步";
    if (strcmp(state->message, "请选择专注模式") == 0 ||
        strcmp(state->message, "已返回设置") == 0 ||
        strcmp(state->message, "定时专注：可拖动圆盘设置 5～120 分钟") == 0 ||
        strcmp(state->message, "自由专注：不设倒计时") == 0 ||
        strcmp(state->message, "请选择一个任务开始专注") == 0) {
        int selected = selected_task_index(state);
        return selected >= 0 && !focus_runtime_task_display_completed((size_t)selected) ?
            "任务已选中，可以开始专注" : "选择任务并调整时长";
    }
    return state->message[0] ? state->message : "选择任务并调整时长";
}

static void update_lock_and_status(const focus_runtime_state_t *state)
{
    bool allow_toggle = focus_runtime_can_control_relay(!state->relay_on);
    if (!lock_visual_valid || lock_visual_on != state->relay_on ||
        lock_visual_allowed != allow_toggle) {
        set_label_text(objects.lock_title, allow_toggle ? "锁控输出" : "锁控暂停");
        set_label_text(objects.lock_button_label, state->relay_on ? "已开启" : "已关闭");
        lv_obj_set_style_bg_color(objects.lock_bar,
                                  lv_color_hex(!allow_toggle ? 0x111d2b :
                                               state->relay_on ? 0x17313a : COLOR_PANEL), 0);
        lv_obj_set_style_border_color(objects.lock_bar,
                                      lv_color_hex(!allow_toggle ? 0x687a85 :
                                                   state->relay_on ? 0x8cc3ae : 0x8197a2), 0);
        lv_obj_set_style_border_opa(objects.lock_bar,
                                    !allow_toggle ? 40 : state->relay_on ? 145 : 62, 0);
        lv_obj_set_style_bg_color(objects.lock_indicator,
                                  lv_color_hex(!allow_toggle ? 0x687a85 :
                                               state->relay_on ? 0x91d2b7 : 0x8197a2), 0);
        lv_obj_set_style_bg_color(objects.lock_state_pill,
                                  lv_color_hex(!allow_toggle ? 0x202c38 :
                                               state->relay_on ? 0x25483d : 0x26394a), 0);
        lv_obj_set_style_border_color(objects.lock_state_pill,
                                      lv_color_hex(!allow_toggle ? 0x63717a :
                                                   state->relay_on ? 0x91d2b7 : 0x8197a2), 0);
        lv_obj_set_style_border_opa(objects.lock_state_pill,
                                    !allow_toggle ? 54 : state->relay_on ? 134 : 78, 0);
        lv_obj_set_style_text_color(objects.lock_title,
                                    lv_color_hex(allow_toggle ? COLOR_INK : 0x8b9ba5), 0);
        lv_obj_set_style_text_color(objects.lock_button_label,
                                    lv_color_hex(!allow_toggle ? 0x8b9ba5 :
                                                 state->relay_on ? 0xafe6c9 : COLOR_MUTED), 0);
    }
    if (!lock_visual_valid || lock_visual_allowed != allow_toggle) {
        if (allow_toggle) {
            lv_obj_add_flag(objects.lock_button, LV_OBJ_FLAG_CLICKABLE);
            lv_obj_clear_state(objects.lock_button, LV_STATE_DISABLED);
        } else {
            lv_obj_clear_flag(objects.lock_button, LV_OBJ_FLAG_CLICKABLE);
            lv_obj_add_state(objects.lock_button, LV_STATE_DISABLED);
        }
    }
    bool show_lock_countdown = state->lock_auto_close_active &&
        state->lock_auto_close_remaining_seconds != 0U;
    bool lock_countdown_was_visible =
        !lv_obj_has_flag(objects.lock_countdown_label, LV_OBJ_FLAG_HIDDEN);
    if (show_lock_countdown) {
        char countdown_text[48];
        snprintf(countdown_text, sizeof(countdown_text), "锁控还有%lu秒关闭",
                 (unsigned long)state->lock_auto_close_remaining_seconds);
        set_label_text(objects.lock_countdown_label, countdown_text);
    }
    if (show_lock_countdown != lock_countdown_was_visible) {
        set_hidden(objects.lock_countdown_label, !show_lock_countdown);
        lv_obj_set_width(objects.status_label, sw(show_lock_countdown ?
                         STATUS_LOCK_X - 24 : DESIGN_WIDTH - 24));
    }
    set_label_text(objects.status_label, friendly_status(state));
    focus_archive_state_t archive;
    focus_archive_get_state(&archive);
    bool archive_warning = archive.start_blocked ||
        archive.last_status == FOCUS_ARCHIVE_CONFLICT ||
        archive.last_status == FOCUS_ARCHIVE_NO_SPACE ||
        archive.last_status == FOCUS_ARCHIVE_IO_ERROR;
    bool warning = state->storage_error || archive_warning || completion_notice_active;
    if (!lock_visual_valid || lock_visual_warning != warning) {
        lv_obj_set_style_text_color(objects.status_label,
                                    lv_color_hex(warning ? COLOR_WARNING : COLOR_MUTED), 0);
    }
    lock_visual_on = state->relay_on;
    lock_visual_allowed = allow_toggle;
    lock_visual_warning = warning;
    lock_visual_valid = true;
}

static void update_focus_view(const focus_runtime_state_t *state)
{
    bool active = focus_view_active(state);
    if (active != focus_view_was_active) {
        focus_controls_expanded = false;
        close_open_row();
        focus_view_was_active = active;
    }
    bool show_controls = !active || focus_controls_expanded;
    if (!show_controls) close_open_row();
    set_hidden(objects.task_panel, !show_controls);
    set_hidden(objects.lock_bar, !show_controls);
    set_hidden(objects.time_arc, active);
    set_hidden(objects.time_hint, active);
    set_hidden(objects.robot_hotspot, !active);
    if (!robot_visual_valid || robot_visual_expanded != focus_controls_expanded) {
        set_label_text(objects.robot_badge_label,
                       focus_controls_expanded ? "收起" : "任务");
        lv_obj_set_style_bg_color(objects.robot_badge,
                                  lv_color_hex(focus_controls_expanded ? 0x3a4351 : 0x1c3143), 0);
        lv_obj_set_style_border_color(objects.robot_badge,
                                      lv_color_hex(focus_controls_expanded ? 0x94a6ac : COLOR_RING), 0);
        robot_visual_expanded = focus_controls_expanded;
        robot_visual_valid = true;
    }
}

static void update_modal(const focus_runtime_state_t *state)
{
    bool visible = (state->phase == FOCUS_PHASE_RUNNING || state->phase == FOCUS_PHASE_OVERTIME) &&
        state->end_requested;
    ui_home_animation_set_modal_paused(visible);
    set_hidden(objects.modal_layer, !visible);
    if (visible) {
        close_open_row();
        lv_obj_move_foreground(objects.modal_layer);
    }
}

static size_t count_object_tree(lv_obj_t *object)
{
    size_t count = 1;
    uint32_t children = lv_obj_get_child_cnt(object);
    for (uint32_t i = 0; i < children; ++i) count += count_object_tree(lv_obj_get_child(object, (int32_t)i));
    return count;
}

void ui_init(void)
{
    lock_visual_valid = false;
    robot_visual_valid = false;
    screen_width = board_width();
    screen_height = board_height();
    lv_obj_t *root = lv_scr_act();
    lv_obj_clean(root);
    lv_obj_set_style_bg_color(root, lv_color_hex(COLOR_PANEL_DARK), 0);
    lv_obj_clear_flag(root, LV_OBJ_FLAG_SCROLLABLE);

    objects.background_layer = make_layer(root);
    objects.background_image = lv_img_create(objects.background_layer);
    lv_img_set_src(objects.background_image, &ui_home_background_img);
    lv_obj_set_pos(objects.background_image, 0, 0);
    lv_obj_clear_flag(objects.background_image, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);

    objects.scene_layer = make_layer(root);
    ui_home_animation_init(objects.scene_layer);
    objects.ui_layer = make_layer(root);

    objects.time_arc = lv_arc_create(objects.ui_layer);
    lv_obj_remove_style_all(objects.time_arc);
    lv_obj_set_pos(objects.time_arc, sx(ARC_X), sy(ARC_Y));
    lv_obj_set_size(objects.time_arc, sw(ARC_SIZE), sh(ARC_SIZE));
    lv_arc_set_rotation(objects.time_arc, 270);
    lv_arc_set_bg_angles(objects.time_arc, 0, 360);
    lv_obj_set_style_arc_width(objects.time_arc, sx(ARC_TRACK_WIDTH), LV_PART_MAIN);
    lv_obj_set_style_arc_width(objects.time_arc, sx(ARC_PROGRESS_WIDTH), LV_PART_INDICATOR);
    lv_obj_set_style_arc_color(objects.time_arc, lv_color_hex(COLOR_RING_BG), LV_PART_MAIN);
    lv_obj_set_style_arc_color(objects.time_arc, lv_color_hex(COLOR_DIAL_PROGRESS), LV_PART_INDICATOR);
    lv_obj_set_style_arc_opa(objects.time_arc, 88, LV_PART_MAIN | LV_STATE_DEFAULT);
    lv_obj_set_style_arc_opa(objects.time_arc, 188, LV_PART_INDICATOR | LV_STATE_DEFAULT);
    lv_obj_set_style_arc_rounded(objects.time_arc, true, LV_PART_MAIN);
    lv_obj_set_style_arc_rounded(objects.time_arc, true, LV_PART_INDICATOR);
    lv_obj_set_style_bg_opa(objects.time_arc, LV_OPA_TRANSP, LV_PART_KNOB);
    lv_obj_set_ext_click_area(objects.time_arc, sx(ARC_EXTRA_CLICK));
    lv_obj_add_flag(objects.time_arc, LV_OBJ_FLAG_ADV_HITTEST);
    lv_obj_clear_flag(objects.time_arc, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_add_event_cb(objects.time_arc, arc_event, LV_EVENT_ALL, NULL);
    register_hit(objects.time_arc, 101, 0, "time-ring");

    objects.center_hit = lv_obj_create(objects.ui_layer);
    lv_obj_remove_style_all(objects.center_hit);
    lv_obj_set_pos(objects.center_hit, sx(CENTER_X), sy(CENTER_Y));
    lv_obj_set_size(objects.center_hit, sw(CENTER_SIZE), sh(CENTER_SIZE));
    lv_obj_set_style_bg_opa(objects.center_hit, LV_OPA_TRANSP, 0);
    lv_obj_add_flag(objects.center_hit, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_clear_flag(objects.center_hit, LV_OBJ_FLAG_SCROLLABLE | LV_OBJ_FLAG_EVENT_BUBBLE);
    lv_obj_add_event_cb(objects.center_hit, center_event, LV_EVENT_ALL, NULL);
    register_hit(objects.center_hit, 100, 0, "time-center");

    objects.time_shadow = make_label(objects.ui_layer, ARC_X + 1, 191, ARC_SIZE, 76,
                                     "25:00", 0x071b2a, &font_digits_64);
    objects.time_label = make_label(objects.ui_layer, ARC_X, 190, ARC_SIZE, 76,
                                    "25:00", COLOR_TIMER, &font_digits_64);
    objects.time_hint = make_label(objects.ui_layer, 308, 270, 184, 48,
                                   "请先选择任务", COLOR_TIMER_HINT, &font_cn_18);
    lv_obj_set_style_text_opa(objects.time_shadow, 160, 0);
    lv_obj_set_style_text_opa(objects.time_label, 238, 0);
    lv_obj_set_style_text_align(objects.time_shadow, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_set_style_text_align(objects.time_label, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_set_style_text_align(objects.time_hint, LV_TEXT_ALIGN_CENTER, 0);

    objects.task_panel = make_panel(objects.ui_layer, TASK_X, TASK_Y, TASK_WIDTH, TASK_HEIGHT,
                                    COLOR_PANEL, 194, 16);
    lv_obj_set_style_border_width(objects.task_panel, sx(1), 0);
    lv_obj_set_style_border_color(objects.task_panel, lv_color_hex(0x8197a2), 0);
    lv_obj_set_style_border_opa(objects.task_panel, 54, 0);
    make_panel(objects.task_panel, 15, 16, 5, 13, COLOR_RING, LV_OPA_COVER, 3);
    make_label(objects.task_panel, 28, 8, 135, 30, "任务清单", COLOR_INK, &font_cn_18);
    objects.task_count_pill = make_panel(objects.task_panel, 169, 8, 49, 28,
                                         0x253548, 180, 13);
    lv_obj_set_style_border_width(objects.task_count_pill, sx(1), 0);
    lv_obj_set_style_border_color(objects.task_count_pill, lv_color_hex(COLOR_RING), 0);
    lv_obj_set_style_border_opa(objects.task_count_pill, 66, 0);
    objects.task_count_label = make_label(objects.task_count_pill, 0, 1, 49, 26,
                                          "0项", COLOR_RING, &font_cn_18);
    lv_obj_set_style_text_align(objects.task_count_label, LV_TEXT_ALIGN_CENTER, 0);
    make_panel(objects.task_panel, 12, 41, TASK_WIDTH - 24, 1,
               0x6a8291, 88, 0);

    objects.task_list = make_panel(objects.task_panel, 8, 44, TASK_WIDTH - 16,
                                   TASK_HEIGHT - 52, COLOR_PANEL, LV_OPA_TRANSP, 0);
    lv_obj_add_flag(objects.task_list, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_scroll_dir(objects.task_list, LV_DIR_VER);
    lv_obj_set_scrollbar_mode(objects.task_list, LV_SCROLLBAR_MODE_AUTO);
    lv_obj_set_style_pad_all(objects.task_list, sw(TASK_PADDING), 0);
    lv_obj_set_style_pad_row(objects.task_list, 0, 0);
    lv_obj_set_style_bg_color(objects.task_list, lv_color_hex(COLOR_RING), LV_PART_SCROLLBAR);
    lv_obj_set_style_bg_opa(objects.task_list, 110, LV_PART_SCROLLBAR);
    lv_obj_add_event_cb(objects.task_list, list_event, LV_EVENT_SCROLL_BEGIN, NULL);
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    lv_obj_add_event_cb(objects.task_list, acceptance_scroll_event, LV_EVENT_ALL, NULL);
#endif

    objects.empty_tasks = make_label(objects.task_list, 0, 86,
                                     TASK_WIDTH - 16 - TASK_PADDING * 2, 72,
                                     "暂无任务\n请先从手机同步", COLOR_MUTED, &font_cn_18);
    lv_obj_set_style_text_align(objects.empty_tasks, LV_TEXT_ALIGN_CENTER, 0);

    for (size_t i = 0; i < FOCUS_MAX_TASKS; ++i) {
        task_row_t *row = &rows[i];
        row->slot = lv_obj_create(objects.task_list);
        lv_obj_remove_style_all(row->slot);
        lv_obj_set_pos(row->slot, 0, sh((int)i * TASK_ROW_HEIGHT));
        lv_obj_set_size(row->slot, sw(TASK_WIDTH - 16 - TASK_PADDING * 2), sh(TASK_ROW_HEIGHT));
        lv_obj_set_style_radius(row->slot, sx(10), 0);
        lv_obj_set_style_clip_corner(row->slot, true, 0);
        lv_obj_clear_flag(row->slot, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);

        row->completion_button = make_button(row->slot, 0, 0, 44, 44, "完成",
                                             NULL,
                                             &row->completion_label);
        lv_obj_set_x(row->completion_button, sw(2));
        lv_obj_set_style_radius(row->completion_button, sx(11), 0);
        lv_obj_set_style_border_width(row->completion_button, sx(1), 0);
        lv_obj_add_event_cb(row->completion_button, completion_event,
                            LV_EVENT_CLICKED, row);
        lv_obj_add_flag(row->completion_button, LV_OBJ_FLAG_PRESS_LOCK);
        lv_obj_add_event_cb(row->completion_button, row_event, LV_EVENT_ALL, row);
        lv_obj_add_state(row->completion_button, LV_STATE_DISABLED);
        lv_obj_clear_flag(row->completion_button, LV_OBJ_FLAG_CLICKABLE);
        set_hidden(row->completion_button, true);
        register_hit(row->completion_button, 130, (int)i, "completion-request");

        row->face = make_panel(row->slot, 0, 0,
                               TASK_WIDTH - 16 - TASK_PADDING * 2, TASK_FACE_HEIGHT,
                               0x16283a, 185, 10);
        lv_obj_set_style_border_width(row->face, sx(1), 0);
        /* Keep the same press target while crossing the revealed action or
         * the row edge. The task_list ancestor can still scroll vertically. */
        lv_obj_add_flag(row->face, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_PRESS_LOCK);
        lv_obj_add_event_cb(row->face, row_event, LV_EVENT_ALL, row);
        row->accent = make_panel(row->face, 0, 8, 3, 28, COLOR_SELECTED, LV_OPA_TRANSP, 2);
        row->ordinal = make_label(row->face, 12, 9, 27, 27, "", COLOR_MUTED, &font_cn_18);
        row->title = make_label(row->face, 43, 9,
                                TASK_TITLE_CLOSED_WIDTH, 27,
                                "", COLOR_INK, &font_cn_18);
        lv_label_set_long_mode(row->title, LV_LABEL_LONG_DOT);
        register_hit(row->face, 110, (int)i, row->occurrence_id);
        set_hidden(row->slot, true);
    }

    objects.lock_bar = make_panel(objects.ui_layer, LOCK_X, LOCK_Y, LOCK_WIDTH, LOCK_HEIGHT,
                                  COLOR_PANEL, 212, 14);
    lv_obj_set_style_border_width(objects.lock_bar, sx(1), 0);
    lv_obj_set_style_border_color(objects.lock_bar, lv_color_hex(0x8197a2), 0);
    lv_obj_set_style_border_opa(objects.lock_bar, 62, 0);
    objects.lock_button = lv_btn_create(objects.lock_bar);
    lv_obj_remove_style_all(objects.lock_button);
    lv_obj_set_pos(objects.lock_button, 0, 0);
    lv_obj_set_size(objects.lock_button, sw(LOCK_WIDTH), sh(LOCK_HEIGHT));
    lv_obj_set_style_radius(objects.lock_button, sx(13), 0);
    lv_obj_set_style_bg_opa(objects.lock_button, LV_OPA_TRANSP, 0);
    lv_obj_set_style_bg_color(objects.lock_button, lv_color_hex(0x43637a), LV_STATE_PRESSED);
    lv_obj_set_style_bg_opa(objects.lock_button, 110, LV_STATE_PRESSED);
    lv_obj_clear_flag(objects.lock_button, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_add_event_cb(objects.lock_button, relay_event, LV_EVENT_CLICKED, NULL);
    objects.lock_indicator = make_panel(objects.lock_button, 16, 17, 14, 14,
                                        COLOR_MUTED, LV_OPA_COVER, 7);
    objects.lock_title = make_label(objects.lock_button, 42, 9, 96, 28,
                                    "锁控输出", COLOR_INK, &font_cn_18);
    objects.lock_state_pill = make_panel(objects.lock_button, 145, 8, 73, 32,
                                         0x26394a, 225, 13);
    lv_obj_set_style_border_width(objects.lock_state_pill, sx(1), 0);
    objects.lock_button_label = make_label(objects.lock_state_pill, 0, 3, 73, 26,
                                            "已关闭", COLOR_MUTED, &font_cn_18);
    lv_obj_set_style_text_align(objects.lock_button_label, LV_TEXT_ALIGN_CENTER, 0);
    register_hit(objects.lock_button, 102, 0, "relay-output");

    objects.robot_hotspot = lv_obj_create(objects.ui_layer);
    lv_obj_remove_style_all(objects.robot_hotspot);
    lv_obj_set_pos(objects.robot_hotspot, sx(96), sy(280));
    lv_obj_set_size(objects.robot_hotspot, sw(134), sh(94));
    lv_obj_set_style_bg_opa(objects.robot_hotspot, LV_OPA_TRANSP, 0);
    lv_obj_add_flag(objects.robot_hotspot, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_clear_flag(objects.robot_hotspot, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_add_event_cb(objects.robot_hotspot, robot_event, LV_EVENT_CLICKED, NULL);
    objects.robot_badge = make_panel(objects.robot_hotspot, 88, 28, 46, 27,
                                     0x1c3143, 215, 13);
    lv_obj_set_style_border_width(objects.robot_badge, sx(1), 0);
    lv_obj_set_style_border_opa(objects.robot_badge, 105, 0);
    objects.robot_badge_label = make_label(objects.robot_badge, 0, 1, 46, 25,
                                           "任务", COLOR_INK, &font_cn_18);
    lv_obj_set_style_text_align(objects.robot_badge_label, LV_TEXT_ALIGN_CENTER, 0);
    register_hit(objects.robot_hotspot, 103, 0, "robot-controls");
    set_hidden(objects.robot_hotspot, true);

    objects.status_bar = make_panel(objects.ui_layer, 0, STATUS_Y, DESIGN_WIDTH, STATUS_HEIGHT,
                                    COLOR_PANEL_DARK, 205, 0);
    objects.status_label = make_label(objects.status_bar, 12, 0, DESIGN_WIDTH - 24, STATUS_HEIGHT,
                                      "选择任务并调整时长", COLOR_MUTED, &font_cn_18);
    lv_label_set_long_mode(objects.status_label, LV_LABEL_LONG_DOT);
    objects.lock_countdown_label = make_label(objects.status_bar, STATUS_LOCK_X, 0,
                                              STATUS_LOCK_WIDTH, STATUS_HEIGHT,
                                              "", COLOR_MUTED, &font_cn_18);
    lv_obj_set_style_text_align(objects.lock_countdown_label, LV_TEXT_ALIGN_RIGHT, 0);
    lv_label_set_long_mode(objects.lock_countdown_label, LV_LABEL_LONG_DOT);
    set_hidden(objects.lock_countdown_label, true);

    /* The exact 102..126 radius hit band is disjoint from every point of the
     * 144x144 center square. Keep it first in sibling hit-test order. */
    lv_obj_move_foreground(objects.time_arc);

    objects.modal_layer = make_layer(root);
    lv_obj_set_style_bg_color(objects.modal_layer, lv_color_hex(0x050b12), 0);
    lv_obj_set_style_bg_opa(objects.modal_layer, 150, 0);
    lv_obj_add_flag(objects.modal_layer, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_add_event_cb(objects.modal_layer, modal_block_event, LV_EVENT_CLICKED, NULL);
    objects.modal_card = make_panel(objects.modal_layer, 220, 145, 360, 190,
                                    COLOR_PANEL, LV_OPA_COVER, 16);
    make_label(objects.modal_card, 24, 22, 312, 34, "结束本次专注？", COLOR_INK, &font_cn_24);
    make_label(objects.modal_card, 24, 65, 312, 48, "确认后将保存当前有效时长", COLOR_MUTED, &font_cn_18);
    objects.modal_cancel = make_button(objects.modal_card, 24, 126, 144, 44, "继续专注",
                                       modal_cancel_event, NULL);
    objects.modal_confirm = make_button(objects.modal_card, 192, 126, 144, 44, "确认结束",
                                        modal_confirm_event, NULL);
    register_hit(objects.modal_cancel, 120, 0, "end-cancel");
    register_hit(objects.modal_confirm, 121, 0, "end-confirm");
    set_hidden(objects.modal_layer, true);

    queue_signature = UINT64_MAX;
    focus_view_was_active = false;
    focus_controls_expanded = false;
    initialized = true;
    lv_obj_update_layout(root);
    debug_stats.object_count = count_object_tree(root);
}

void ui_render(const focus_runtime_state_t *state)
{
    if (!initialized || !state) return;
    ++debug_stats.render_count;
    uint64_t signature = task_list_signature(state);
    if (signature != queue_signature) {
        bind_task_rows(state);
        queue_signature = signature;
    }
    update_task_row_states(state);
    update_arc_and_center(state);
    update_focus_view(state);
    update_lock_and_status(state);
    update_modal(state);
}

void ui_dump_hitboxes(void)
{
    lv_obj_update_layout(lv_scr_act());
    for (size_t i = 0; i < hit_count; ++i) {
        hit_target_t *hit = &hit_targets[i];
        if (!lv_obj_is_visible(hit->object)) continue;
        lv_area_t area;
        lv_obj_get_click_area(hit->object, &area);
        bool disabled = lv_obj_has_state(hit->object, LV_STATE_DISABLED) ||
                        !lv_obj_has_flag(hit->object, LV_OBJ_FLAG_CLICKABLE);
        const char *name = hit->name && hit->name[0] ? hit->name : "unnamed";
        printf("HIT %d %d %d %d %d %d %d %s\n", hit->action, hit->argument,
               area.x1, area.y1, area.x2, area.y2, disabled ? 1 : 0, name);
    }
    printf("HITS_END\n");
    fflush(stdout);
}

void ui_debug_get_stats(ui_debug_stats_t *stats)
{
    if (!stats) return;
    debug_stats.object_count = initialized ? count_object_tree(lv_scr_act()) : 0;
    *stats = debug_stats;
}
