#include "ui_home_animation_core.h"

#include <assert.h>
#include <stdio.h>
#include <string.h>

static void assert_profile_contracts(void)
{
    ui_home_animation_scheduler_t scheduler;
    ui_home_animation_output_t output;
    ui_home_animation_scheduler_init(&scheduler, UI_HOME_ANIMATION_FULL, 0x12345678U, 1000U);
    ui_home_animation_scheduler_tick(&scheduler, 1000U, false, &output);
    assert(output.profile == UI_HOME_ANIMATION_FULL);
    assert(output.star_count == 8U);
    assert(output.steam_visible);
    assert(output.local_light_opacity >= 210U);
    assert(output.character_frame == 0U);

    ui_home_animation_scheduler_tick(&scheduler, 1375U, false, &output);
    assert(output.decorative_elapsed_ms == 375U);
    assert(output.fire_frame == 3U); /* Late ticks select the current phase, not queued frame 1. */
    for (unsigned index = 0; index < output.star_count; ++index) {
        assert(output.star_frame[index] < 4U);
    }

    assert(ui_home_animation_scheduler_set_profile(&scheduler, UI_HOME_ANIMATION_MINIMAL));
    ui_home_animation_scheduler_tick(&scheduler, 1375U, false, &output);
    assert(output.decorative_elapsed_ms == 375U); /* Profile switching keeps the clock. */
    assert(output.fire_frame == 0U);
    assert(!output.steam_visible);
    assert(output.star_count == 4U);
    assert(!output.meteor_visible);
    assert(output.character_frame == 0U);
    assert(output.local_light_opacity == 0U);
    for (unsigned index = 0; index < UI_HOME_ANIMATION_EMBER_MAX; ++index) {
        assert(!output.ember_visible[index]);
    }

    assert(ui_home_animation_scheduler_set_profile(&scheduler, UI_HOME_ANIMATION_LIGHT));
    ui_home_animation_scheduler_tick(&scheduler, 1500U, false, &output);
    assert(output.fire_frame == 4U);
    assert(output.steam_visible);
    assert(output.star_count == 4U);
    assert(output.character_frame == 0U);
    assert(output.local_light_opacity == 0U);
    assert(strcmp(ui_home_animation_profile_name(output.profile), "LIGHT") == 0);
    assert(!ui_home_animation_scheduler_set_profile(&scheduler, (ui_home_animation_profile_t)99));
}

static void assert_modal_freezes_decorations(void)
{
    ui_home_animation_scheduler_t scheduler;
    ui_home_animation_output_t before;
    ui_home_animation_output_t paused;
    ui_home_animation_output_t resumed;
    ui_home_animation_scheduler_init(&scheduler, UI_HOME_ANIMATION_FULL, 7U, 0U);
    ui_home_animation_scheduler_tick(&scheduler, 500U, false, &before);
    ui_home_animation_scheduler_tick(&scheduler, 1000U, true, &paused);
    assert(paused.decorations_paused);
    assert(paused.decorative_elapsed_ms == before.decorative_elapsed_ms);
    assert(paused.fire_frame == before.fire_frame);
    ui_home_animation_scheduler_tick(&scheduler, 60000U, true, &paused);
    assert(paused.decorative_elapsed_ms == before.decorative_elapsed_ms);
    assert(!paused.meteor_visible); /* No new meteor is queued while the modal is open. */
    ui_home_animation_scheduler_tick(&scheduler, 60500U, false, &resumed);
    assert(resumed.decorative_elapsed_ms == before.decorative_elapsed_ms);
    ui_home_animation_scheduler_tick(&scheduler, 60625U, false, &resumed);
    assert(resumed.decorative_elapsed_ms == before.decorative_elapsed_ms + 125U);
    assert(resumed.fire_frame == (uint8_t)((before.fire_frame + 1U) % 8U));
}

static void assert_meteor_cadence_and_no_replay(void)
{
    ui_home_animation_scheduler_t first;
    ui_home_animation_scheduler_t second;
    ui_home_animation_output_t output;
    ui_home_animation_scheduler_init(&first, UI_HOME_ANIMATION_FULL, 0xabcdef01U, 0U);
    ui_home_animation_scheduler_init(&second, UI_HOME_ANIMATION_FULL, 0xabcdef01U, 0U);
    assert(first.next_meteor_ms == second.next_meteor_ms);
    assert(first.next_meteor_ms >= 15000U && first.next_meteor_ms <= 30000U);
    uint64_t start = first.next_meteor_ms;
    ui_home_animation_scheduler_tick(&first, start, false, &output);
    assert(output.meteor_visible);
    assert(output.meteor_frame == 0U);
    assert(output.meteor_x == 500 && output.meteor_y == 70);
    ui_home_animation_scheduler_tick(&first, start + 1001U, false, &output);
    assert(output.meteor_visible);
    assert(output.meteor_frame == 5U);
    ui_home_animation_scheduler_tick(&first, start + 1002U, false, &output);
    assert(!output.meteor_visible); /* A missed animation is not replayed frame by frame. */
    assert(output.next_meteor_in_ms >= 13000U && output.next_meteor_in_ms <= 30000U);
}

static void assert_monotonic_regression_is_ignored(void)
{
    ui_home_animation_scheduler_t scheduler;
    ui_home_animation_output_t output;
    ui_home_animation_scheduler_init(&scheduler, UI_HOME_ANIMATION_FULL, 1U, 1000U);
    ui_home_animation_scheduler_tick(&scheduler, 2000U, false, &output);
    assert(output.decorative_elapsed_ms == 1000U);
    ui_home_animation_scheduler_tick(&scheduler, 1900U, false, &output);
    assert(output.decorative_elapsed_ms == 1000U);
    ui_home_animation_scheduler_tick(&scheduler, 2025U, false, &output);
    assert(output.decorative_elapsed_ms == 1025U);
}

int main(void)
{
    assert_profile_contracts();
    assert_modal_freezes_decorations();
    assert_meteor_cadence_and_no_replay();
    assert_monotonic_regression_is_ignored();
    puts("PASS ANIM01 phase-derived fire/steam/stars skip late frames");
    puts("PASS ANIM02 FULL/LIGHT/MINIMAL profile contracts and clock continuity");
    puts("PASS ANIM03 modal freezes decorations and suppresses new meteor scheduling");
    puts("PASS ANIM04 deterministic 15-30s single meteor with ~1s lifetime/no replay");
    puts("PASS ANIM05 regressing clock input cannot advance or rewind decorative time");
    return 0;
}
