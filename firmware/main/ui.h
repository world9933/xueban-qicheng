#pragma once

#include "focus_model.h"

typedef struct {
    size_t object_count;
    uint32_t render_count;
    uint32_t list_reflow_count;
    uint32_t minutes_commit_count;
} ui_debug_stats_t;

void ui_init(void);
void ui_render(const focus_runtime_state_t *state);
void ui_dump_hitboxes(void);
void ui_debug_get_stats(ui_debug_stats_t *stats);
bool ui_debug_run_logic_selftest(void);
