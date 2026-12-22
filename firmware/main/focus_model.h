#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "focus_runtime_engine.h"

typedef enum {
    FOCUS_STATE_SETUP = 0,
    FOCUS_STATE_TASK_PICKER = 1,
    FOCUS_STATE_FOCUSING = 2,
    FOCUS_STATE_RESULT = 3,
} focus_ui_state_t;

typedef enum {
    FOCUS_MODE_FREE = 0,
    FOCUS_MODE_TIMED = 1,
} focus_mode_t;

typedef focus_engine_phase_t focus_phase_t;

#define FOCUS_PHASE_READY FOCUS_ENGINE_READY
#define FOCUS_PHASE_COUNTDOWN FOCUS_ENGINE_COUNTDOWN
#define FOCUS_PHASE_RUNNING FOCUS_ENGINE_RUNNING
#define FOCUS_PHASE_OVERTIME FOCUS_ENGINE_OVERTIME
#define FOCUS_PHASE_SAVE_RETRY FOCUS_ENGINE_SAVE_RETRY

#define FOCUS_MAX_TASKS 50
#define FOCUS_MAX_PENDING_EVENTS 20
#define FOCUS_MAX_QUEUE_JSON_BYTES 32768
#define FOCUS_DEFAULT_MINUTES 25
/* Keep FOCUS_MIN_MINUTES at 1 for persisted/protocol compatibility. New
 * sessions use the five-minute dial contract below. */
#define FOCUS_MIN_MINUTES 1
#define FOCUS_MAX_MINUTES 120
#define FOCUS_TIMER_MIN_MINUTES 5
#define FOCUS_MINUTE_STEP 5
#define FOCUS_CHECKPOINT_SECONDS 30
#define FOCUS_EVENT_JSON_BYTES 8192
#define FOCUS_TEXT_BYTES 192
#define FOCUS_ID_BYTES 80
#define FOCUS_REASON_BYTES 20

typedef struct {
    char occurrence_id[FOCUS_ID_BYTES];
    char task_id[FOCUS_ID_BYTES];
    char title[FOCUS_TEXT_BYTES];
    char list_name[FOCUS_TEXT_BYTES];
    char ancestor_path[FOCUS_TEXT_BYTES];
    int32_t priority;
    bool completed;
    int64_t task_revision;
    int64_t completion_version;
    char scheduled_date[24];
    bool lock_required;
    char project_id[FOCUS_ID_BYTES];
    char companion_id[FOCUS_ID_BYTES];
    char voyage_goal_id[FOCUS_ID_BYTES];
    uint16_t planned_minutes;
} focus_task_t;

typedef struct {
    focus_ui_state_t ui_state;
    focus_mode_t mode;
    uint16_t minutes;
    bool has_active_session;
    char active_session_id[FOCUS_ID_BYTES];
    int16_t selected_task;
    uint32_t planned_seconds;
    uint32_t last_persisted_effective_seconds;
    uint32_t next_event_seq;
} focus_persist_state_t;

typedef struct {
    focus_ui_state_t ui_state;
    focus_mode_t mode;
    focus_phase_t phase;
    uint16_t minutes;
    bool has_active_session;
    char active_session_id[FOCUS_ID_BYTES];
    int16_t selected_task;
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    uint32_t remaining_seconds;
    uint32_t overtime_seconds;
    uint32_t countdown_remaining_ms;
    uint32_t last_persisted_effective_seconds;
    uint32_t next_event_seq;
    bool end_requested;
    bool storage_error;
    bool relay_on;
    bool lock_auto_close_active;
    uint32_t lock_auto_close_remaining_seconds;
    int64_t started_monotonic_us;
    size_t task_count;
    focus_task_t tasks[FOCUS_MAX_TASKS];
    size_t pending_event_count;
    char end_reason[FOCUS_REASON_BYTES];
    char message[FOCUS_TEXT_BYTES];
} focus_runtime_state_t;

const char *focus_ui_state_name(focus_ui_state_t state);
const char *focus_mode_name(focus_mode_t mode);
const char *focus_phase_name(focus_phase_t phase);
uint16_t focus_model_snap_minutes(uint16_t minutes);
/* Normalize only idle settings. Active sessions must first be settled through
 * the recovery transaction so their exact planned/effective time is kept. */
bool focus_model_normalize_legacy_idle(focus_persist_state_t *state);
