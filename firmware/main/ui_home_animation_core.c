#include "ui_home_animation_core.h"

#include <limits.h>
#include <stddef.h>
#include <string.h>

enum {
    FIRE_FRAME_MS = 125,
    FIRE_FRAME_COUNT = 8,
    STEAM_FRAME_COUNT = 6,
    STAR_FRAME_COUNT = 4,
    METEOR_FRAME_COUNT = 6,
    METEOR_DURATION_MS = 1002,
    METEOR_MIN_INTERVAL_MS = 15000,
    METEOR_MAX_INTERVAL_MS = 30000,
    CHARACTER_PERIOD_MS = 4000,
    EMBER_FRAME_MS = 125,
    EMBER_VISIBLE_MS = 375,
    EMBER_PERIOD_MS = 1500,
};

static const uint16_t steam_frame_ms[STEAM_FRAME_COUNT] = {167, 166, 167, 167, 166, 167};
static const uint16_t star_period_ms[UI_HOME_ANIMATION_STAR_MAX] = {
    2000, 2400, 2900, 3300, 3700, 4100, 4600, 5000,
};
static const uint16_t star_phase_ms[UI_HOME_ANIMATION_STAR_MAX] = {
    0, 700, 1200, 1900, 500, 2600, 3100, 4000,
};
static const uint16_t ember_phase_ms[UI_HOME_ANIMATION_EMBER_MAX] = {0, 500, 1000};

static bool valid_profile(ui_home_animation_profile_t profile)
{
    return profile == UI_HOME_ANIMATION_FULL ||
        profile == UI_HOME_ANIMATION_LIGHT ||
        profile == UI_HOME_ANIMATION_MINIMAL;
}

static uint32_t next_random(ui_home_animation_scheduler_t *scheduler)
{
    uint32_t value = scheduler->random_state;
    value ^= value << 13;
    value ^= value >> 17;
    value ^= value << 5;
    scheduler->random_state = value ? value : UINT32_C(0x6d2b79f5);
    return scheduler->random_state;
}

static uint32_t next_meteor_interval(ui_home_animation_scheduler_t *scheduler)
{
    const uint32_t span = METEOR_MAX_INTERVAL_MS - METEOR_MIN_INTERVAL_MS + 1U;
    return METEOR_MIN_INTERVAL_MS + next_random(scheduler) % span;
}

static uint8_t frame_for_durations(uint64_t elapsed_ms, const uint16_t *durations,
                                   size_t count)
{
    uint32_t period_ms = 0;
    for (size_t index = 0; index < count; ++index) period_ms += durations[index];
    uint32_t phase_ms = (uint32_t)(elapsed_ms % period_ms);
    for (size_t index = 0; index < count; ++index) {
        if (phase_ms < durations[index]) return (uint8_t)index;
        phase_ms -= durations[index];
    }
    return 0;
}

static uint8_t character_frame(uint64_t elapsed_ms)
{
    uint32_t phase_ms = (uint32_t)(elapsed_ms % CHARACTER_PERIOD_MS);
    if (phase_ms >= 3200U && phase_ms < 3350U) return 2;
    if (phase_ms >= 3350U && phase_ms < 3500U) return 3;
    return 0;
}

static void advance_meteor_schedule(ui_home_animation_scheduler_t *scheduler)
{
    while (scheduler->decorative_elapsed_ms >= scheduler->next_meteor_ms) {
        scheduler->meteor_start_ms = scheduler->next_meteor_ms;
        scheduler->next_meteor_ms += next_meteor_interval(scheduler);
    }
}

void ui_home_animation_scheduler_init(ui_home_animation_scheduler_t *scheduler,
                                      ui_home_animation_profile_t profile,
                                      uint32_t deterministic_seed,
                                      uint64_t monotonic_ms)
{
    if (!scheduler) return;
    memset(scheduler, 0, sizeof(*scheduler));
    scheduler->profile = valid_profile(profile) ? profile : UI_HOME_ANIMATION_FULL;
    scheduler->initialized = true;
    scheduler->last_monotonic_ms = monotonic_ms;
    scheduler->meteor_start_ms = UINT64_MAX;
    scheduler->random_state = deterministic_seed ? deterministic_seed : UINT32_C(0x53544152);
    scheduler->next_meteor_ms = next_meteor_interval(scheduler);
}

bool ui_home_animation_scheduler_set_profile(ui_home_animation_scheduler_t *scheduler,
                                             ui_home_animation_profile_t profile)
{
    if (!scheduler || !valid_profile(profile)) return false;
    scheduler->profile = profile;
    return true;
}

void ui_home_animation_scheduler_tick(ui_home_animation_scheduler_t *scheduler,
                                      uint64_t monotonic_ms,
                                      bool modal_paused,
                                      ui_home_animation_output_t *output)
{
    if (!scheduler || !output) return;
    if (!scheduler->initialized) {
        ui_home_animation_scheduler_init(scheduler, UI_HOME_ANIMATION_FULL,
                                         UINT32_C(0x53544152), monotonic_ms);
    }
    bool clock_advanced = monotonic_ms >= scheduler->last_monotonic_ms;
    uint64_t delta_ms = clock_advanced ? monotonic_ms - scheduler->last_monotonic_ms : 0;
    if (!scheduler->modal_paused && !modal_paused) {
        scheduler->decorative_elapsed_ms += delta_ms;
    }
    if (clock_advanced) scheduler->last_monotonic_ms = monotonic_ms;
    scheduler->modal_paused = modal_paused;
    advance_meteor_schedule(scheduler);

    memset(output, 0, sizeof(*output));
    output->profile = scheduler->profile;
    output->decorations_paused = modal_paused;
    output->decorative_elapsed_ms = scheduler->decorative_elapsed_ms;
    output->star_count = scheduler->profile == UI_HOME_ANIMATION_FULL ? 8U : 4U;
    for (uint8_t index = 0; index < output->star_count; ++index) {
        uint32_t period_ms = star_period_ms[index];
        uint64_t phase_ms = scheduler->decorative_elapsed_ms + star_phase_ms[index];
        output->star_frame[index] = (uint8_t)(((phase_ms % period_ms) * STAR_FRAME_COUNT) /
                                              period_ms);
    }

    if (scheduler->profile == UI_HOME_ANIMATION_MINIMAL) {
        output->fire_frame = 0;
    } else {
        output->fire_frame = (uint8_t)((scheduler->decorative_elapsed_ms / FIRE_FRAME_MS) %
                                       FIRE_FRAME_COUNT);
        output->steam_visible = true;
        output->steam_frame = frame_for_durations(scheduler->decorative_elapsed_ms,
                                                  steam_frame_ms, STEAM_FRAME_COUNT);
    }

    if (scheduler->profile != UI_HOME_ANIMATION_MINIMAL &&
        scheduler->meteor_start_ms != UINT64_MAX &&
        scheduler->decorative_elapsed_ms - scheduler->meteor_start_ms < METEOR_DURATION_MS) {
        uint64_t meteor_elapsed = scheduler->decorative_elapsed_ms - scheduler->meteor_start_ms;
        output->meteor_visible = true;
        output->meteor_frame = (uint8_t)((meteor_elapsed * METEOR_FRAME_COUNT) /
                                         METEOR_DURATION_MS);
        if (output->meteor_frame >= METEOR_FRAME_COUNT) output->meteor_frame = METEOR_FRAME_COUNT - 1;
        output->meteor_x = (int16_t)(500 - output->meteor_frame * 10);
        output->meteor_y = (int16_t)(70 + output->meteor_frame * 4);
    }
    uint64_t until_meteor = scheduler->next_meteor_ms - scheduler->decorative_elapsed_ms;
    output->next_meteor_in_ms = until_meteor > UINT32_MAX ? UINT32_MAX : (uint32_t)until_meteor;

    if (scheduler->profile == UI_HOME_ANIMATION_FULL) {
        output->character_frame = character_frame(scheduler->decorative_elapsed_ms);
        for (uint8_t index = 0; index < UI_HOME_ANIMATION_EMBER_MAX; ++index) {
            uint32_t phase_ms = (uint32_t)((scheduler->decorative_elapsed_ms + ember_phase_ms[index]) %
                                           EMBER_PERIOD_MS);
            output->ember_visible[index] = phase_ms < EMBER_VISIBLE_MS;
            output->ember_frame[index] = (uint8_t)((phase_ms / EMBER_FRAME_MS) % 3U);
        }
        /* Quantize the subtle glow to 8 fps.  The local 160x112 object never
         * invalidates a large scene region merely because a 30 ms timer ran. */
        uint32_t light_step = (uint32_t)((scheduler->decorative_elapsed_ms / 125U) % 16U);
        uint32_t triangle_step = light_step <= 8U ? light_step : 16U - light_step;
        output->local_light_opacity = (uint8_t)(210U + triangle_step * 45U / 8U);
    }
}

const char *ui_home_animation_profile_name(ui_home_animation_profile_t profile)
{
    switch (profile) {
        case UI_HOME_ANIMATION_FULL: return "FULL";
        case UI_HOME_ANIMATION_LIGHT: return "LIGHT";
        case UI_HOME_ANIMATION_MINIMAL: return "MINIMAL";
        default: return "UNKNOWN";
    }
}
