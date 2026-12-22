#pragma once

#include <stdbool.h>
#include <stdint.h>

#define UI_HOME_ANIMATION_STAR_MAX 8U
#define UI_HOME_ANIMATION_EMBER_MAX 3U

typedef enum {
    UI_HOME_ANIMATION_FULL = 0,
    UI_HOME_ANIMATION_LIGHT = 1,
    UI_HOME_ANIMATION_MINIMAL = 2,
} ui_home_animation_profile_t;

typedef struct {
    ui_home_animation_profile_t profile;
    bool decorations_paused;
    uint64_t decorative_elapsed_ms;
    uint8_t fire_frame;
    bool steam_visible;
    uint8_t steam_frame;
    uint8_t star_count;
    uint8_t star_frame[UI_HOME_ANIMATION_STAR_MAX];
    bool meteor_visible;
    uint8_t meteor_frame;
    int16_t meteor_x;
    int16_t meteor_y;
    uint8_t character_frame;
    bool ember_visible[UI_HOME_ANIMATION_EMBER_MAX];
    uint8_t ember_frame[UI_HOME_ANIMATION_EMBER_MAX];
    uint8_t local_light_opacity;
    uint32_t next_meteor_in_ms;
} ui_home_animation_output_t;

typedef struct {
    ui_home_animation_profile_t profile;
    bool initialized;
    bool modal_paused;
    uint64_t last_monotonic_ms;
    uint64_t decorative_elapsed_ms;
    uint64_t meteor_start_ms;
    uint64_t next_meteor_ms;
    uint32_t random_state;
} ui_home_animation_scheduler_t;

void ui_home_animation_scheduler_init(ui_home_animation_scheduler_t *scheduler,
                                      ui_home_animation_profile_t profile,
                                      uint32_t deterministic_seed,
                                      uint64_t monotonic_ms);
bool ui_home_animation_scheduler_set_profile(ui_home_animation_scheduler_t *scheduler,
                                             ui_home_animation_profile_t profile);
void ui_home_animation_scheduler_tick(ui_home_animation_scheduler_t *scheduler,
                                      uint64_t monotonic_ms,
                                      bool modal_paused,
                                      ui_home_animation_output_t *output);
const char *ui_home_animation_profile_name(ui_home_animation_profile_t profile);

