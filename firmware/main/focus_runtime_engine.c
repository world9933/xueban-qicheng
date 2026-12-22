#include "focus_runtime_engine.h"

#include <limits.h>
#include <string.h>

#define END_REASON_EARLY "EARLY_END"
#define END_REASON_TARGET "TARGET_REACHED"

static void copy_text(char *out, size_t out_size, const char *value)
{
    size_t count = 0;
    if (out == NULL || out_size == 0U) return;
    if (value != NULL) {
        while (count + 1U < out_size && value[count] != '\0') {
            out[count] = value[count];
            count++;
        }
    }
    out[count] = '\0';
}

static uint32_t elapsed_seconds(const focus_runtime_engine_t *engine, int64_t now_us)
{
    uint64_t elapsed;
    if (now_us <= engine->started_monotonic_us) return 0U;
    elapsed = ((uint64_t)now_us - (uint64_t)engine->started_monotonic_us) /
              UINT64_C(1000000);
    return elapsed > UINT32_MAX ? UINT32_MAX : (uint32_t)elapsed;
}

static void refresh_elapsed(focus_runtime_engine_t *engine, int64_t now_us)
{
    uint32_t current = elapsed_seconds(engine, now_us);
    if (current > engine->effective_seconds) engine->effective_seconds = current;
    if (engine->mode == FOCUS_ENGINE_TIMED) {
        if (engine->effective_seconds >= engine->planned_seconds) {
            engine->remaining_seconds = 0U;
            engine->phase = FOCUS_ENGINE_OVERTIME;
        } else {
            engine->remaining_seconds = engine->planned_seconds - engine->effective_seconds;
            engine->phase = FOCUS_ENGINE_RUNNING;
        }
    } else {
        engine->remaining_seconds = 0U;
        engine->phase = FOCUS_ENGINE_RUNNING;
    }
}

static bool make_id(focus_runtime_engine_t *engine, focus_engine_id_kind_t kind,
                    char *out, size_t out_size)
{
    if (out[0] != '\0') return true;
    if (engine->port.new_id == NULL ||
        !engine->port.new_id(engine->port.context, kind, out, out_size) || out[0] == '\0') {
        if (out_size != 0U) out[0] = '\0';
        engine->storage_error = true;
        return false;
    }
    out[out_size - 1U] = '\0';
    return true;
}

const focus_engine_frozen_t *focus_engine_frozen(const focus_runtime_engine_t *engine,
                                                 focus_engine_frozen_t *out)
{
    if (engine == NULL || out == NULL || engine->event_id[0] == '\0') return NULL;
    memset(out, 0, sizeof(*out));
    copy_text(out->session_id, sizeof(out->session_id), engine->session_id);
    copy_text(out->event_id, sizeof(out->event_id), engine->event_id);
    out->planned_seconds = engine->planned_seconds;
    out->effective_seconds = engine->frozen_effective_seconds;
    out->mode = engine->mode;
    out->end_reason = engine->frozen_end_reason;
    return out;
}

static bool run_finish(focus_runtime_engine_t *engine)
{
    focus_engine_frozen_t frozen;
    bool ok;

    while (engine->finish_step != FOCUS_ENGINE_FINISH_NONE) {
        ok = true;
        switch (engine->finish_step) {
        case FOCUS_ENGINE_FINISH_MAKE_EVENT_ID:
            ok = make_id(engine, FOCUS_ENGINE_ID_EVENT, engine->event_id,
                         sizeof(engine->event_id));
            if (ok) engine->finish_step = FOCUS_ENGINE_FINISH_PERSIST_FROZEN;
            break;
        case FOCUS_ENGINE_FINISH_PERSIST_FROZEN:
            if (focus_engine_frozen(engine, &frozen) == NULL) return false;
            if (engine->port.persist_frozen != NULL)
                ok = engine->port.persist_frozen(engine->port.context, &frozen);
            if (ok) engine->finish_step = FOCUS_ENGINE_FINISH_COMMIT_EVENT;
            break;
        case FOCUS_ENGINE_FINISH_COMMIT_EVENT:
            if (focus_engine_frozen(engine, &frozen) == NULL) return false;
            if (engine->port.commit_event != NULL)
                ok = engine->port.commit_event(engine->port.context, &frozen);
            if (ok) engine->finish_step = FOCUS_ENGINE_FINISH_PERSIST_RESULT;
            break;
        case FOCUS_ENGINE_FINISH_PERSIST_RESULT:
            if (focus_engine_frozen(engine, &frozen) == NULL) return false;
            if (engine->port.persist_result != NULL)
                ok = engine->port.persist_result(engine->port.context, &frozen);
            if (ok) engine->finish_step = FOCUS_ENGINE_FINISH_CLEAR_ACTIVE;
            break;
        case FOCUS_ENGINE_FINISH_CLEAR_ACTIVE:
            if (focus_engine_frozen(engine, &frozen) == NULL) return false;
            if (engine->port.clear_active != NULL)
                ok = engine->port.clear_active(engine->port.context, &frozen);
            if (ok) engine->finish_step = FOCUS_ENGINE_FINISH_NONE;
            break;
        case FOCUS_ENGINE_FINISH_NONE:
        default:
            ok = false;
            break;
        }
        if (!ok) {
            /* A failed finish transaction must leave the hardware in its
             * fail-safe, de-energized (locked) state. Successful finishes do
             * not touch the relay here: the runtime opens the box only after
             * the whole result transaction is durable. */
            if (engine->port.force_relay_off != NULL)
                engine->port.force_relay_off(engine->port.context);
            engine->storage_error = true;
            engine->phase = FOCUS_ENGINE_SAVE_RETRY;
            return false;
        }
    }

    engine->storage_error = false;
    engine->phase = FOCUS_ENGINE_READY;
    engine->end_requested = false;
    engine->remaining_seconds = 0U;
    return true;
}

void focus_engine_init(focus_runtime_engine_t *engine, const focus_engine_port_t *port)
{
    if (engine == NULL) return;
    memset(engine, 0, sizeof(*engine));
    engine->phase = FOCUS_ENGINE_READY;
    engine->mode = FOCUS_ENGINE_TIMED;
    if (port != NULL) engine->port = *port;
}

bool focus_engine_prepare_start(focus_runtime_engine_t *engine, int64_t now_us,
                                uint32_t planned_seconds, focus_engine_mode_t mode)
{
    if (engine == NULL || engine->phase != FOCUS_ENGINE_READY || engine->storage_error ||
        mode != FOCUS_ENGINE_TIMED || planned_seconds == 0U) return false;

    engine->phase = FOCUS_ENGINE_COUNTDOWN;
    engine->mode = mode;
    engine->planned_seconds = planned_seconds;
    engine->effective_seconds = 0U;
    engine->remaining_seconds = planned_seconds;
    engine->end_requested = false;
    engine->session_id[0] = '\0';
    engine->event_id[0] = '\0';
    engine->frozen_end_reason[0] = '\0';
    engine->frozen_effective_seconds = 0U;
    engine->finish_step = FOCUS_ENGINE_FINISH_NONE;
    if (now_us > INT64_MAX - FOCUS_ENGINE_COUNTDOWN_US)
        engine->countdown_deadline_us = INT64_MAX;
    else
        engine->countdown_deadline_us = now_us + FOCUS_ENGINE_COUNTDOWN_US;
    return true;
}

bool focus_engine_cancel_countdown(focus_runtime_engine_t *engine, int64_t now_us)
{
    if (engine == NULL || engine->phase != FOCUS_ENGINE_COUNTDOWN) return false;
    /* Starting wins at the exact deadline. Keeping this rule in the portable
     * core prevents UI/UART callers from disagreeing at the boundary. */
    if (now_us >= engine->countdown_deadline_us) {
        (void)focus_engine_tick(engine, now_us);
        return false;
    }
    engine->phase = FOCUS_ENGINE_READY;
    engine->countdown_deadline_us = 0;
    engine->session_id[0] = '\0';
    engine->event_id[0] = '\0';
    return true;
}

static bool begin_running(focus_runtime_engine_t *engine, int64_t now_us)
{
    if (!make_id(engine, FOCUS_ENGINE_ID_SESSION, engine->session_id,
                 sizeof(engine->session_id))) return false;
    if (engine->port.persist_active != NULL &&
        !engine->port.persist_active(engine->port.context, engine->session_id,
                                     engine->planned_seconds, engine->mode)) {
        engine->storage_error = true;
        if (engine->port.force_relay_off != NULL)
            engine->port.force_relay_off(engine->port.context);
        return false;
    }
    engine->storage_error = false;
    engine->started_monotonic_us = now_us;
    engine->effective_seconds = 0U;
    engine->remaining_seconds = engine->planned_seconds;
    engine->next_checkpoint_seconds = FOCUS_ENGINE_CHECKPOINT_SECONDS;
    engine->phase = FOCUS_ENGINE_RUNNING;
    return true;
}

bool focus_engine_tick(focus_runtime_engine_t *engine, int64_t now_us)
{
    uint32_t next;
    if (engine == NULL) return false;
    if (engine->phase == FOCUS_ENGINE_COUNTDOWN) {
        if (now_us < engine->countdown_deadline_us) return true;
        return begin_running(engine, now_us);
    }
    if (engine->phase != FOCUS_ENGINE_RUNNING && engine->phase != FOCUS_ENGINE_OVERTIME)
        return true;

    refresh_elapsed(engine, now_us);
    if (engine->next_checkpoint_seconds != 0U &&
        engine->effective_seconds >= engine->next_checkpoint_seconds) {
        if (engine->port.persist_checkpoint != NULL &&
            !engine->port.persist_checkpoint(engine->port.context, engine->session_id,
                                             engine->effective_seconds)) {
            engine->storage_error = true;
            if (engine->port.force_relay_off != NULL)
                engine->port.force_relay_off(engine->port.context);
            return false;
        }
        engine->storage_error = false;
        next = engine->effective_seconds / FOCUS_ENGINE_CHECKPOINT_SECONDS;
        if (next >= UINT32_MAX / FOCUS_ENGINE_CHECKPOINT_SECONDS)
            engine->next_checkpoint_seconds = UINT32_MAX;
        else
            engine->next_checkpoint_seconds = (next + 1U) * FOCUS_ENGINE_CHECKPOINT_SECONDS;
    }
    return true;
}

bool focus_engine_request_end(focus_runtime_engine_t *engine)
{
    if (engine == NULL || (engine->phase != FOCUS_ENGINE_RUNNING &&
                           engine->phase != FOCUS_ENGINE_OVERTIME)) return false;
    engine->end_requested = true;
    return true;
}

bool focus_engine_confirm_end(focus_runtime_engine_t *engine, bool confirmed, int64_t now_us)
{
    const char *reason;
    if (engine == NULL) return false;
    if (engine->phase == FOCUS_ENGINE_SAVE_RETRY && confirmed)
        return focus_engine_retry_save(engine);
    if ((engine->phase != FOCUS_ENGINE_RUNNING && engine->phase != FOCUS_ENGINE_OVERTIME) ||
        !engine->end_requested) return false;
    if (!confirmed) {
        refresh_elapsed(engine, now_us);
        engine->end_requested = false;
        return true;
    }

    refresh_elapsed(engine, now_us);
    engine->frozen_effective_seconds = engine->effective_seconds;
    reason = (engine->mode == FOCUS_ENGINE_TIMED &&
              engine->effective_seconds >= engine->planned_seconds)
                 ? END_REASON_TARGET
                 : END_REASON_EARLY;
    copy_text(engine->frozen_end_reason, sizeof(engine->frozen_end_reason), reason);
    engine->finish_step = FOCUS_ENGINE_FINISH_MAKE_EVENT_ID;
    engine->phase = FOCUS_ENGINE_SAVE_RETRY;
    return run_finish(engine);
}

bool focus_engine_retry_save(focus_runtime_engine_t *engine)
{
    if (engine == NULL || engine->phase != FOCUS_ENGINE_SAVE_RETRY ||
        engine->finish_step == FOCUS_ENGINE_FINISH_NONE) return false;
    return run_finish(engine);
}

bool focus_engine_can_control_relay(const focus_runtime_engine_t *engine, bool turn_on)
{
    if (engine == NULL) return false;
    if (engine->phase == FOCUS_ENGINE_COUNTDOWN || engine->phase == FOCUS_ENGINE_SAVE_RETRY)
        return false;
    if (engine->phase == FOCUS_ENGINE_RUNNING) return false;
    if (engine->mode == FOCUS_ENGINE_LEGACY_FREE &&
        (engine->phase == FOCUS_ENGINE_RUNNING || engine->phase == FOCUS_ENGINE_OVERTIME))
        return false;
    if (engine->storage_error && turn_on) return false;
    return true;
}

bool focus_engine_can_apply_queue(const focus_runtime_engine_t *engine)
{
    return engine != NULL && engine->phase == FOCUS_ENGINE_READY &&
           engine->finish_step == FOCUS_ENGINE_FINISH_NONE;
}

bool focus_engine_active_is_published(const char *session_id,
                                      bool legacy_has_active_session,
                                      const char *legacy_session_id)
{
    return legacy_has_active_session && session_id != NULL && session_id[0] != '\0' &&
           legacy_session_id != NULL && strcmp(session_id, legacy_session_id) == 0;
}

void focus_engine_set_storage_error(focus_runtime_engine_t *engine, bool storage_error)
{
    if (engine != NULL) engine->storage_error = storage_error;
}

bool focus_engine_restore(focus_runtime_engine_t *engine, const focus_engine_restore_t *restore)
{
    focus_engine_finish_step_t step;
    if (engine == NULL || restore == NULL || engine->phase != FOCUS_ENGINE_READY) return false;

    if (restore->has_frozen) {
        copy_text(engine->session_id, sizeof(engine->session_id), restore->frozen.session_id);
        copy_text(engine->event_id, sizeof(engine->event_id), restore->frozen.event_id);
        copy_text(engine->frozen_end_reason, sizeof(engine->frozen_end_reason),
                  restore->frozen.end_reason);
        engine->planned_seconds = restore->frozen.planned_seconds;
        engine->effective_seconds = restore->frozen.effective_seconds;
        engine->frozen_effective_seconds = restore->frozen.effective_seconds;
        engine->remaining_seconds = 0U;
        engine->mode = restore->frozen.mode;
        step = restore->frozen_next_step;
        if (step <= FOCUS_ENGINE_FINISH_MAKE_EVENT_ID || step > FOCUS_ENGINE_FINISH_CLEAR_ACTIVE)
            step = FOCUS_ENGINE_FINISH_COMMIT_EVENT;
        engine->finish_step = step;
    } else if (restore->has_checkpoint) {
        copy_text(engine->session_id, sizeof(engine->session_id), restore->checkpoint_session_id);
        engine->planned_seconds = restore->checkpoint_planned_seconds;
        engine->effective_seconds = restore->checkpoint_effective_seconds;
        engine->frozen_effective_seconds = restore->checkpoint_effective_seconds;
        engine->remaining_seconds = 0U;
        engine->mode = restore->checkpoint_mode;
        copy_text(engine->frozen_end_reason, sizeof(engine->frozen_end_reason),
                  engine->mode == FOCUS_ENGINE_TIMED && engine->planned_seconds != 0U &&
                          engine->effective_seconds >= engine->planned_seconds
                      ? END_REASON_TARGET
                      : END_REASON_EARLY);
        engine->finish_step = FOCUS_ENGINE_FINISH_MAKE_EVENT_ID;
    } else {
        return true;
    }

    engine->phase = FOCUS_ENGINE_SAVE_RETRY;
    engine->end_requested = true;
    if (engine->port.force_relay_off != NULL)
        engine->port.force_relay_off(engine->port.context);
    return true;
}
