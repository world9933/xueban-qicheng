#pragma once

#include "sdkconfig.h"

#include <stdbool.h>
#include <stdint.h>

#if CONFIG_FOCUS_PROTOCOL_TEST_UART

/* Stage 07 diagnostics are deliberately compiled out of production builds.
 * All timestamps are from esp_timer_get_time() and therefore share one
 * monotonic microsecond clock. */
bool acceptance_test_command(const char *line);
void acceptance_test_poll(void);
void acceptance_test_note_animation_tick(int64_t actual_us);
void acceptance_test_note_touch_event(int x, int y, bool injected);
void acceptance_test_note_ui_commit(const char *gesture, bool visible_changed);
void acceptance_test_note_flush_done(int64_t flush_done_us, bool last_flush);

#else

static inline bool acceptance_test_command(const char *line)
{
    (void)line;
    return false;
}

static inline void acceptance_test_poll(void) {}

static inline void acceptance_test_note_animation_tick(int64_t actual_us)
{
    (void)actual_us;
}

static inline void acceptance_test_note_touch_event(int x, int y, bool injected)
{
    (void)x;
    (void)y;
    (void)injected;
}

static inline void acceptance_test_note_ui_commit(const char *gesture,
                                                  bool visible_changed)
{
    (void)gesture;
    (void)visible_changed;
}

static inline void acceptance_test_note_flush_done(int64_t flush_done_us,
                                                   bool last_flush)
{
    (void)flush_done_us;
    (void)last_flush;
}

#endif
