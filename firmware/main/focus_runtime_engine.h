#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define FOCUS_ENGINE_ID_BYTES 80U
#define FOCUS_ENGINE_COUNTDOWN_US INT64_C(3000000)
#define FOCUS_ENGINE_CHECKPOINT_SECONDS 30U

typedef enum {
    FOCUS_ENGINE_READY = 0,
    FOCUS_ENGINE_COUNTDOWN,
    FOCUS_ENGINE_RUNNING,
    FOCUS_ENGINE_OVERTIME,
    FOCUS_ENGINE_SAVE_RETRY,
} focus_engine_phase_t;

typedef enum {
    FOCUS_ENGINE_TIMED = 0,
    FOCUS_ENGINE_LEGACY_FREE,
} focus_engine_mode_t;

typedef enum {
    FOCUS_ENGINE_ID_SESSION = 0,
    FOCUS_ENGINE_ID_EVENT,
} focus_engine_id_kind_t;

typedef enum {
    FOCUS_ENGINE_FINISH_NONE = 0,
    FOCUS_ENGINE_FINISH_MAKE_EVENT_ID,
    FOCUS_ENGINE_FINISH_PERSIST_FROZEN,
    FOCUS_ENGINE_FINISH_COMMIT_EVENT,
    FOCUS_ENGINE_FINISH_PERSIST_RESULT,
    FOCUS_ENGINE_FINISH_CLEAR_ACTIVE,
} focus_engine_finish_step_t;

typedef struct {
    char session_id[FOCUS_ENGINE_ID_BYTES];
    char event_id[FOCUS_ENGINE_ID_BYTES];
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    focus_engine_mode_t mode;
    const char *end_reason;
} focus_engine_frozen_t;

typedef struct {
    void *context;
    bool (*new_id)(void *context, focus_engine_id_kind_t kind, char *out, size_t out_size);
    bool (*persist_active)(void *context, const char *session_id,
                           uint32_t planned_seconds, focus_engine_mode_t mode);
    bool (*persist_checkpoint)(void *context, const char *session_id,
                               uint32_t effective_seconds);
    void (*force_relay_off)(void *context);
    bool (*persist_frozen)(void *context, const focus_engine_frozen_t *frozen);
    bool (*commit_event)(void *context, const focus_engine_frozen_t *frozen);
    bool (*persist_result)(void *context, const focus_engine_frozen_t *frozen);
    bool (*clear_active)(void *context, const focus_engine_frozen_t *frozen);
} focus_engine_port_t;

typedef struct {
    bool has_frozen;
    focus_engine_frozen_t frozen;
    focus_engine_finish_step_t frozen_next_step;
    bool has_checkpoint;
    char checkpoint_session_id[FOCUS_ENGINE_ID_BYTES];
    uint32_t checkpoint_planned_seconds;
    uint32_t checkpoint_effective_seconds;
    focus_engine_mode_t checkpoint_mode;
} focus_engine_restore_t;

typedef struct {
    focus_engine_phase_t phase;
    focus_engine_mode_t mode;
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    uint32_t remaining_seconds;
    int64_t countdown_deadline_us;
    int64_t started_monotonic_us;
    uint32_t next_checkpoint_seconds;
    bool end_requested;
    bool storage_error;
    char session_id[FOCUS_ENGINE_ID_BYTES];
    char event_id[FOCUS_ENGINE_ID_BYTES];
    char frozen_end_reason[20];
    uint32_t frozen_effective_seconds;
    focus_engine_finish_step_t finish_step;
    focus_engine_port_t port;
} focus_runtime_engine_t;

void focus_engine_init(focus_runtime_engine_t *engine, const focus_engine_port_t *port);
bool focus_engine_prepare_start(focus_runtime_engine_t *engine, int64_t now_us,
                                uint32_t planned_seconds, focus_engine_mode_t mode);
bool focus_engine_cancel_countdown(focus_runtime_engine_t *engine, int64_t now_us);
bool focus_engine_tick(focus_runtime_engine_t *engine, int64_t now_us);
bool focus_engine_request_end(focus_runtime_engine_t *engine);
bool focus_engine_confirm_end(focus_runtime_engine_t *engine, bool confirmed, int64_t now_us);
bool focus_engine_retry_save(focus_runtime_engine_t *engine);
bool focus_engine_can_control_relay(const focus_runtime_engine_t *engine, bool turn_on);
bool focus_engine_can_apply_queue(const focus_runtime_engine_t *engine);
bool focus_engine_active_is_published(const char *session_id,
                                      bool legacy_has_active_session,
                                      const char *legacy_session_id);
void focus_engine_set_storage_error(focus_runtime_engine_t *engine, bool storage_error);
/* Restore only reconstructs the durable transaction. The caller must invoke
 * focus_engine_retry_save(); a frozen record always wins over a checkpoint. */
bool focus_engine_restore(focus_runtime_engine_t *engine, const focus_engine_restore_t *restore);
const focus_engine_frozen_t *focus_engine_frozen(const focus_runtime_engine_t *engine,
                                                 focus_engine_frozen_t *out);

#ifdef __cplusplus
}
#endif
