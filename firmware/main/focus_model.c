#include "focus_model.h"

const char *focus_ui_state_name(focus_ui_state_t state) {
    switch (state) {
    case FOCUS_STATE_SETUP: return "SETUP";
    case FOCUS_STATE_TASK_PICKER: return "TASK_PICKER";
    case FOCUS_STATE_FOCUSING: return "FOCUSING";
    case FOCUS_STATE_RESULT: return "RESULT";
    default: return "UNKNOWN";
    }
}

const char *focus_mode_name(focus_mode_t mode) { return mode == FOCUS_MODE_TIMED ? "TIMED" : "FREE"; }

const char *focus_phase_name(focus_phase_t phase) {
    switch (phase) {
    case FOCUS_PHASE_READY: return "READY";
    case FOCUS_PHASE_COUNTDOWN: return "COUNTDOWN";
    case FOCUS_PHASE_RUNNING: return "RUNNING";
    case FOCUS_PHASE_OVERTIME: return "OVERTIME";
    case FOCUS_PHASE_SAVE_RETRY: return "SAVE_RETRY";
    default: return "UNKNOWN";
    }
}

uint16_t focus_model_snap_minutes(uint16_t minutes) {
    if (minutes < FOCUS_TIMER_MIN_MINUTES) minutes = FOCUS_TIMER_MIN_MINUTES;
    if (minutes > FOCUS_MAX_MINUTES) minutes = FOCUS_MAX_MINUTES;
    uint16_t snapped = (uint16_t)(((uint32_t)minutes + FOCUS_MINUTE_STEP / 2U) /
                                  FOCUS_MINUTE_STEP * FOCUS_MINUTE_STEP);
    if (snapped < FOCUS_TIMER_MIN_MINUTES) snapped = FOCUS_TIMER_MIN_MINUTES;
    if (snapped > FOCUS_MAX_MINUTES) snapped = FOCUS_MAX_MINUTES;
    return snapped;
}

bool focus_model_normalize_legacy_idle(focus_persist_state_t *state) {
    if (!state) return false;
    bool changed = false;
    if (!state->next_event_seq) {
        state->next_event_seq = 1U;
        changed = true;
    }
    if (!state->has_active_session) {
        if (state->mode == FOCUS_MODE_FREE) {
            state->mode = FOCUS_MODE_TIMED;
            if (state->ui_state != FOCUS_STATE_RESULT) state->ui_state = FOCUS_STATE_SETUP;
            changed = true;
        }
        uint16_t normalized = state->minutes < FOCUS_MIN_MINUTES ||
            state->minutes > FOCUS_MAX_MINUTES ? FOCUS_DEFAULT_MINUTES :
            focus_model_snap_minutes(state->minutes);
        uint32_t planned_seconds = (uint32_t)normalized * 60U;
        if (state->minutes != normalized || state->planned_seconds != planned_seconds) {
            state->minutes = normalized;
            state->planned_seconds = planned_seconds;
            changed = true;
        }
    }
    if (!state->has_active_session && state->ui_state == FOCUS_STATE_TASK_PICKER) {
        state->ui_state = FOCUS_STATE_SETUP;
        changed = true;
    }
    return changed;
}
