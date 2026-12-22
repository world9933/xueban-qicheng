#include "ui_home_animation.h"

#include "acceptance_test.h"
#include "esp_timer.h"
#include "ui_home_assets.h"

#include <stddef.h>
#include <string.h>

enum {
    ANIMATION_TIMER_MS = 30,
    LATE_TICK_THRESHOLD_MS = 50,
};

typedef struct {
    bool initialized;
    bool modal_paused;
    lv_timer_t *timer;
    lv_obj_t *local_light;
    lv_obj_t *fire;
    lv_obj_t *steam;
    lv_obj_t *stars[UI_HOME_ANIMATION_STAR_MAX];
    lv_obj_t *meteor;
    lv_obj_t *character;
    lv_obj_t *embers[UI_HOME_ANIMATION_EMBER_MAX];
    lv_obj_t *foreground;
    ui_home_animation_scheduler_t scheduler;
    uint64_t last_callback_ms;
    ui_home_animation_diagnostics_t diagnostics;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    bool diagnostic_static;
#endif
} ui_home_animation_context_t;

static ui_home_animation_context_t context;

static uint64_t monotonic_ms(void)
{
    return (uint64_t)(esp_timer_get_time() / 1000);
}

static lv_obj_t *make_scene_image(lv_obj_t *parent, const lv_img_dsc_t *source, int x, int y)
{
    lv_obj_t *image = lv_img_create(parent);
    lv_img_set_src(image, source);
    lv_obj_set_pos(image, x, y);
    lv_obj_clear_flag(image, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    return image;
}

static bool set_visible(lv_obj_t *object, bool visible)
{
    bool hidden = lv_obj_has_flag(object, LV_OBJ_FLAG_HIDDEN);
    if (visible == !hidden) return false;
    if (visible) lv_obj_clear_flag(object, LV_OBJ_FLAG_HIDDEN);
    else lv_obj_add_flag(object, LV_OBJ_FLAG_HIDDEN);
    return true;
}

static bool set_source(lv_obj_t *object, const lv_img_dsc_t *source)
{
    if (lv_img_get_src(object) == source) return false;
    lv_img_set_src(object, source);
    return true;
}

static bool set_position(lv_obj_t *object, int x, int y)
{
    if (lv_obj_get_x(object) == x && lv_obj_get_y(object) == y) return false;
    lv_obj_set_pos(object, x, y);
    return true;
}

static bool apply_output(const ui_home_animation_output_t *output)
{
    bool changed = false;
    bool full = output->profile == UI_HOME_ANIMATION_FULL;
    changed |= set_visible(context.local_light, full);
    if (full) {
        lv_opa_t current = lv_obj_get_style_img_opa(context.local_light, LV_PART_MAIN);
        if (current != output->local_light_opacity) {
            lv_obj_set_style_img_opa(context.local_light, output->local_light_opacity, LV_PART_MAIN);
            changed = true;
        }
    }

    changed |= set_source(context.fire, &ui_home_fire_frames[output->fire_frame]);
    changed |= set_visible(context.fire, true);
    changed |= set_visible(context.steam, output->steam_visible);
    if (output->steam_visible) {
        changed |= set_source(context.steam, &ui_home_steam_frames[output->steam_frame]);
    }
    for (uint8_t index = 0; index < UI_HOME_ANIMATION_STAR_MAX; ++index) {
        bool visible = index < output->star_count;
        changed |= set_visible(context.stars[index], visible);
        if (visible) changed |= set_source(context.stars[index], &ui_home_star_frames[output->star_frame[index]]);
    }
    changed |= set_visible(context.meteor, output->meteor_visible);
    if (output->meteor_visible) {
        changed |= set_source(context.meteor, &ui_home_meteor_frames[output->meteor_frame]);
        changed |= set_position(context.meteor, output->meteor_x, output->meteor_y);
    }
    changed |= set_source(context.character, &ui_home_character_frames[output->character_frame]);
    changed |= set_visible(context.character, true);
    for (uint8_t index = 0; index < UI_HOME_ANIMATION_EMBER_MAX; ++index) {
        bool visible = full && output->ember_visible[index];
        changed |= set_visible(context.embers[index], visible);
        if (visible) changed |= set_source(context.embers[index], &ui_home_ember_frames[output->ember_frame[index]]);
    }
    changed |= set_visible(context.foreground, true);
    return changed;
}

#if CONFIG_FOCUS_PROTOCOL_TEST_UART
static void make_diagnostic_static(ui_home_animation_output_t *output)
{
    output->profile = UI_HOME_ANIMATION_MINIMAL;
    output->fire_frame = 0;
    output->steam_visible = false;
    output->steam_frame = 0;
    output->star_count = 4;
    for (uint8_t index = 0; index < UI_HOME_ANIMATION_STAR_MAX; ++index) {
        output->star_frame[index] = 0;
    }
    output->meteor_visible = false;
    output->meteor_frame = 0;
    output->meteor_x = 0;
    output->meteor_y = 0;
    output->character_frame = 0;
    for (uint8_t index = 0; index < UI_HOME_ANIMATION_EMBER_MAX; ++index) {
        output->ember_visible[index] = false;
        output->ember_frame[index] = 0;
    }
    output->local_light_opacity = 0;
}
#endif

static void animation_timer(lv_timer_t *timer)
{
    (void)timer;
    int64_t now_us = esp_timer_get_time();
    uint64_t now_ms = (uint64_t)(now_us / 1000);
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    acceptance_test_note_animation_tick(now_us);
#endif
    if (context.last_callback_ms) {
        uint64_t delay_ms = now_ms >= context.last_callback_ms ? now_ms - context.last_callback_ms : 0;
        if (delay_ms > LATE_TICK_THRESHOLD_MS) ++context.diagnostics.late_tick_count;
        if (delay_ms > context.diagnostics.max_tick_delay_ms) {
            context.diagnostics.max_tick_delay_ms = delay_ms > UINT32_MAX ? UINT32_MAX : (uint32_t)delay_ms;
        }
    }
    context.last_callback_ms = now_ms;
    ui_home_animation_output_t output;
    ui_home_animation_scheduler_tick(&context.scheduler, now_ms, context.modal_paused, &output);
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    if (context.diagnostic_static) make_diagnostic_static(&output);
#endif
    ++context.diagnostics.scheduler_ticks;
    if (apply_output(&output)) ++context.diagnostics.visual_updates;
    context.diagnostics.profile = output.profile;
    context.diagnostics.modal_paused = output.decorations_paused;
    context.diagnostics.decorative_elapsed_ms = output.decorative_elapsed_ms;
    context.diagnostics.next_meteor_in_ms = output.next_meteor_in_ms;
}

void ui_home_animation_init(lv_obj_t *scene_layer)
{
    if (!scene_layer || context.initialized) return;
    memset(&context, 0, sizeof(context));
    context.local_light = make_scene_image(scene_layer, &ui_home_local_light_img, 148, 300);
    context.fire = make_scene_image(scene_layer, &ui_home_fire_frames[0], 178, 286);
    context.steam = make_scene_image(scene_layer, &ui_home_steam_frames[0], 132, 278);
    static const int16_t star_x[UI_HOME_ANIMATION_STAR_MAX] = {352, 404, 469, 540, 594, 630, 292, 724};
    static const int16_t star_y[UI_HOME_ANIMATION_STAR_MAX] = {42, 94, 51, 87, 42, 112, 69, 53};
    for (uint8_t index = 0; index < UI_HOME_ANIMATION_STAR_MAX; ++index) {
        context.stars[index] = make_scene_image(scene_layer, &ui_home_star_frames[0],
                                                 star_x[index], star_y[index]);
    }
    context.meteor = make_scene_image(scene_layer, &ui_home_meteor_frames[0], 500, 70);
    context.character = make_scene_image(scene_layer, &ui_home_character_frames[0], 124, 299);
    static const int16_t ember_x[UI_HOME_ANIMATION_EMBER_MAX] = {235, 252, 214};
    static const int16_t ember_y[UI_HOME_ANIMATION_EMBER_MAX] = {303, 287, 296};
    for (uint8_t index = 0; index < UI_HOME_ANIMATION_EMBER_MAX; ++index) {
        context.embers[index] = make_scene_image(scene_layer, &ui_home_ember_frames[0],
                                                 ember_x[index], ember_y[index]);
    }
    context.foreground = make_scene_image(scene_layer, &ui_home_foreground_img, 164, 300);
    lv_obj_clear_flag(scene_layer, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    uint64_t now_ms = monotonic_ms();
    ui_home_animation_scheduler_init(&context.scheduler, UI_HOME_ANIMATION_FULL,
                                     UINT32_C(0x53544152), now_ms);
    context.initialized = true;
    animation_timer(NULL);
    context.timer = lv_timer_create(animation_timer, ANIMATION_TIMER_MS, NULL);
}

bool ui_home_animation_set_profile(ui_home_animation_profile_t profile)
{
    if (!context.initialized ||
        !ui_home_animation_scheduler_set_profile(&context.scheduler, profile)) return false;
    animation_timer(NULL);
    if (context.timer) lv_timer_ready(context.timer);
    return true;
}

ui_home_animation_profile_t ui_home_animation_get_profile(void)
{
    return context.initialized ? context.scheduler.profile : UI_HOME_ANIMATION_FULL;
}

void ui_home_animation_set_modal_paused(bool paused)
{
    if (!context.initialized || context.modal_paused == paused) return;
    context.modal_paused = paused;
    animation_timer(NULL);
}

void ui_home_animation_get_diagnostics(ui_home_animation_diagnostics_t *diagnostics)
{
    if (!diagnostics) return;
    *diagnostics = context.diagnostics;
}

#if CONFIG_FOCUS_PROTOCOL_TEST_UART
void ui_home_animation_set_diagnostic_static(bool enabled)
{
    if (!context.initialized || context.diagnostic_static == enabled) return;
    context.diagnostic_static = enabled;
    animation_timer(NULL);
    if (context.timer) lv_timer_ready(context.timer);
}
#endif
