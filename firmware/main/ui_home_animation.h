#pragma once

#include <stdbool.h>
#include <stdint.h>

#include "lvgl.h"
#include "sdkconfig.h"
#include "ui_home_animation_core.h"

typedef struct {
    ui_home_animation_profile_t profile;
    bool modal_paused;
    uint64_t decorative_elapsed_ms;
    uint32_t next_meteor_in_ms;
    uint32_t scheduler_ticks;
    uint32_t visual_updates;
    uint32_t late_tick_count;
    uint32_t max_tick_delay_ms;
} ui_home_animation_diagnostics_t;

void ui_home_animation_init(lv_obj_t *scene_layer);
bool ui_home_animation_set_profile(ui_home_animation_profile_t profile);
ui_home_animation_profile_t ui_home_animation_get_profile(void);
void ui_home_animation_set_modal_paused(bool paused);
void ui_home_animation_get_diagnostics(ui_home_animation_diagnostics_t *diagnostics);

#if CONFIG_FOCUS_PROTOCOL_TEST_UART
/* Acceptance-only STATIC baseline. The scheduler keeps producing timing
 * samples, while every scene object is held at a fixed visual state. */
void ui_home_animation_set_diagnostic_static(bool enabled);
#endif
