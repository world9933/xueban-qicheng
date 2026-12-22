#include "focus_runtime_engine.h"
#include "focus_model.h"
#include "focus_completion_core.h"

#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

_Static_assert(sizeof(focus_persist_state_t) == 108,
               "focus_v1/state host layout must remain 108 bytes");
_Static_assert(offsetof(focus_persist_state_t, active_session_id) == 11,
               "focus_v1/state session offset changed");
_Static_assert(offsetof(focus_persist_state_t, selected_task) == 92,
               "focus_v1/state selection offset changed");
_Static_assert(offsetof(focus_persist_state_t, next_event_seq) == 104,
               "focus_v1/state sequence offset changed");

typedef struct {
    char trace[2048];
    size_t trace_length;
    const char *fail_action;
    unsigned fail_remaining;
    unsigned session_ids;
    unsigned event_ids;
    unsigned active_calls;
    unsigned checkpoint_calls;
    unsigned relay_off_calls;
    uint32_t last_checkpoint;
    char observed_session[FOCUS_ENGINE_ID_BYTES];
    char observed_event[FOCUS_ENGINE_ID_BYTES];
    uint32_t observed_effective;
    char observed_reason[20];
} fake_port_t;

static int failures;

#define CHECK(condition)                                                                    \
    do {                                                                                    \
        if (!(condition)) {                                                                 \
            fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #condition);          \
            failures++;                                                                     \
        }                                                                                   \
    } while (0)

static void put_u16_le(uint8_t *bytes, size_t offset, uint16_t value)
{
    bytes[offset] = (uint8_t)value;
    bytes[offset + 1U] = (uint8_t)(value >> 8);
}

static void put_u32_le(uint8_t *bytes, size_t offset, uint32_t value)
{
    for (size_t i = 0; i < 4U; ++i) bytes[offset + i] = (uint8_t)(value >> (8U * i));
}

static void put_i16_le(uint8_t *bytes, size_t offset, int16_t value)
{
    put_u16_le(bytes, offset, (uint16_t)value);
}

static void trace(fake_port_t *fake, const char *action)
{
    size_t length = strlen(action);
    if (fake->trace_length != 0U && fake->trace_length + 1U < sizeof(fake->trace))
        fake->trace[fake->trace_length++] = ',';
    if (fake->trace_length + length < sizeof(fake->trace)) {
        memcpy(fake->trace + fake->trace_length, action, length + 1U);
        fake->trace_length += length;
    }
}

static bool should_succeed(fake_port_t *fake, const char *action)
{
    trace(fake, action);
    if (fake->fail_action != NULL && strcmp(fake->fail_action, action) == 0 &&
        fake->fail_remaining != 0U) {
        fake->fail_remaining--;
        return false;
    }
    return true;
}

static void observe_frozen(fake_port_t *fake, const focus_engine_frozen_t *frozen)
{
    snprintf(fake->observed_session, sizeof(fake->observed_session), "%s", frozen->session_id);
    snprintf(fake->observed_event, sizeof(fake->observed_event), "%s", frozen->event_id);
    snprintf(fake->observed_reason, sizeof(fake->observed_reason), "%s", frozen->end_reason);
    fake->observed_effective = frozen->effective_seconds;
}

static bool fake_new_id(void *context, focus_engine_id_kind_t kind, char *out, size_t out_size)
{
    fake_port_t *fake = context;
    if (kind == FOCUS_ENGINE_ID_SESSION) {
        if (!should_succeed(fake, "session-id")) return false;
        fake->session_ids++;
        snprintf(out, out_size, "session-%u", fake->session_ids);
    } else {
        if (!should_succeed(fake, "event-id")) return false;
        fake->event_ids++;
        snprintf(out, out_size, "event-%u", fake->event_ids);
    }
    return true;
}

static bool fake_active(void *context, const char *session_id, uint32_t planned_seconds,
                        focus_engine_mode_t mode)
{
    fake_port_t *fake = context;
    (void)planned_seconds;
    (void)mode;
    fake->active_calls++;
    snprintf(fake->observed_session, sizeof(fake->observed_session), "%s", session_id);
    return should_succeed(fake, "active");
}

static bool fake_checkpoint(void *context, const char *session_id, uint32_t seconds)
{
    fake_port_t *fake = context;
    (void)session_id;
    fake->checkpoint_calls++;
    fake->last_checkpoint = seconds;
    return should_succeed(fake, "checkpoint");
}

static void fake_relay_off(void *context)
{
    fake_port_t *fake = context;
    trace(fake, "relay-off");
    fake->relay_off_calls++;
}

static bool fake_frozen(void *context, const focus_engine_frozen_t *frozen)
{
    fake_port_t *fake = context;
    observe_frozen(fake, frozen);
    return should_succeed(fake, "frozen");
}

static bool fake_event(void *context, const focus_engine_frozen_t *frozen)
{
    fake_port_t *fake = context;
    observe_frozen(fake, frozen);
    return should_succeed(fake, "event");
}

static bool fake_result(void *context, const focus_engine_frozen_t *frozen)
{
    fake_port_t *fake = context;
    observe_frozen(fake, frozen);
    return should_succeed(fake, "result");
}

static bool fake_clear(void *context, const focus_engine_frozen_t *frozen)
{
    fake_port_t *fake = context;
    observe_frozen(fake, frozen);
    return should_succeed(fake, "clear");
}

static focus_engine_port_t port_for(fake_port_t *fake)
{
    focus_engine_port_t port;
    memset(&port, 0, sizeof(port));
    port.context = fake;
    port.new_id = fake_new_id;
    port.persist_active = fake_active;
    port.persist_checkpoint = fake_checkpoint;
    port.force_relay_off = fake_relay_off;
    port.persist_frozen = fake_frozen;
    port.commit_event = fake_event;
    port.persist_result = fake_result;
    port.clear_active = fake_clear;
    return port;
}

static void init_engine(focus_runtime_engine_t *engine, fake_port_t *fake)
{
    focus_engine_port_t port;
    memset(fake, 0, sizeof(*fake));
    port = port_for(fake);
    focus_engine_init(engine, &port);
}

static void start_at(focus_runtime_engine_t *engine, uint32_t planned, int64_t base)
{
    CHECK(focus_engine_prepare_start(engine, base, planned, FOCUS_ENGINE_TIMED));
    CHECK(focus_engine_tick(engine, base + FOCUS_ENGINE_COUNTDOWN_US));
    CHECK(engine->phase == FOCUS_ENGINE_RUNNING);
}

static void test_countdown_boundaries(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);

    CHECK(focus_engine_prepare_start(&engine, 0, 60U, FOCUS_ENGINE_TIMED));
    CHECK(engine.phase == FOCUS_ENGINE_COUNTDOWN);
    CHECK(!focus_engine_can_apply_queue(&engine));
    CHECK(!focus_engine_can_control_relay(&engine, false));
    CHECK(focus_engine_tick(&engine, 0));
    CHECK(fake.session_ids == 0U);
    CHECK(focus_engine_cancel_countdown(&engine, 0));
    CHECK(engine.phase == FOCUS_ENGINE_READY);
    CHECK(fake.session_ids == 0U && fake.active_calls == 0U);

    CHECK(focus_engine_prepare_start(&engine, 100, 60U, FOCUS_ENGINE_TIMED));
    CHECK(focus_engine_tick(&engine, 3000099));
    CHECK(engine.phase == FOCUS_ENGINE_COUNTDOWN && fake.session_ids == 0U);
    CHECK(focus_engine_cancel_countdown(&engine, 3000099));

    CHECK(focus_engine_prepare_start(&engine, 500, 60U, FOCUS_ENGINE_TIMED));
    CHECK(!focus_engine_cancel_countdown(&engine, 3000500));
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING);
    CHECK(fake.session_ids == 1U && fake.active_calls == 1U);
    CHECK(strcmp(fake.trace, "session-id,active") == 0);
    CHECK(!focus_engine_cancel_countdown(&engine, 3000500));
}

static void test_active_persist_retry_keeps_session_id(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    fake.fail_action = "active";
    fake.fail_remaining = 1U;
    CHECK(focus_engine_prepare_start(&engine, 0, 60U, FOCUS_ENGINE_TIMED));
    CHECK(!focus_engine_tick(&engine, 3000000));
    CHECK(engine.phase == FOCUS_ENGINE_COUNTDOWN);
    CHECK(fake.session_ids == 1U && fake.active_calls == 1U);
    CHECK(fake.relay_off_calls == 1U);
    CHECK(focus_engine_tick(&engine, 3000001));
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING);
    CHECK(fake.session_ids == 1U && fake.active_calls == 2U);
    CHECK(strcmp(engine.session_id, "session-1") == 0);
}

static void test_deadline_cancel_retries_failed_start(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    fake.fail_action = "active";
    fake.fail_remaining = 1U;
    CHECK(focus_engine_prepare_start(&engine, 0, 60U, FOCUS_ENGINE_TIMED));
    CHECK(!focus_engine_cancel_countdown(&engine, FOCUS_ENGINE_COUNTDOWN_US));
    CHECK(engine.phase == FOCUS_ENGINE_COUNTDOWN);
    CHECK(engine.storage_error);
    CHECK(fake.session_ids == 1U && fake.active_calls == 1U);
    CHECK(fake.relay_off_calls == 1U);
    CHECK(!focus_engine_cancel_countdown(&engine, FOCUS_ENGINE_COUNTDOWN_US + 1));
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING);
    CHECK(!engine.storage_error);
    CHECK(fake.session_ids == 1U && fake.active_calls == 2U);
}

static void test_timer_overtime_and_checkpoints(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    start_at(&engine, 60U, 0);

    CHECK(focus_engine_tick(&engine, 3000000 + 29999999));
    CHECK(engine.effective_seconds == 29U && engine.remaining_seconds == 31U);
    CHECK(fake.checkpoint_calls == 0U);
    CHECK(focus_engine_tick(&engine, 3000000 + 30000000));
    CHECK(engine.effective_seconds == 30U && fake.last_checkpoint == 30U);
    CHECK(focus_engine_tick(&engine, 3000000 + 59000000));
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING && engine.remaining_seconds == 1U);
    CHECK(!focus_engine_can_control_relay(&engine, true));
    CHECK(!focus_engine_can_control_relay(&engine, false));
    CHECK(focus_engine_tick(&engine, 3000000 + 60000000));
    CHECK(engine.phase == FOCUS_ENGINE_OVERTIME && engine.remaining_seconds == 0U);
    CHECK(focus_engine_can_control_relay(&engine, true));
    CHECK(focus_engine_can_control_relay(&engine, false));
    CHECK(focus_engine_tick(&engine, 3000000 + 61000000));
    CHECK(engine.effective_seconds == 61U && engine.remaining_seconds == 0U);
    CHECK(focus_engine_tick(&engine, 3000000 + 125000000));
    CHECK(engine.effective_seconds == 125U && fake.last_checkpoint == 125U);
    CHECK(engine.next_checkpoint_seconds == 150U);

    CHECK(focus_engine_tick(&engine, 3000000 + 1000000));
    CHECK(engine.effective_seconds == 125U); /* a backward clock cannot reduce time */
}

static void test_confirmation_refresh_cancel_and_cross_target(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    start_at(&engine, 10U, 0);
    CHECK(focus_engine_tick(&engine, 3000000 + 9999999));
    CHECK(engine.effective_seconds == 9U);
    CHECK(focus_engine_request_end(&engine));
    CHECK(focus_engine_confirm_end(&engine, false, 3000000 + 10000001));
    CHECK(!engine.end_requested && engine.phase == FOCUS_ENGINE_OVERTIME);
    CHECK(engine.effective_seconds == 10U);
    CHECK(focus_engine_can_control_relay(&engine, true));
    CHECK(focus_engine_can_control_relay(&engine, false));
    CHECK(fake.relay_off_calls == 0U && fake.event_ids == 0U);

    CHECK(focus_engine_request_end(&engine));
    CHECK(focus_engine_confirm_end(&engine, true, 3000000 + 10000001));
    CHECK(engine.phase == FOCUS_ENGINE_READY);
    CHECK(engine.frozen_effective_seconds == 10U);
    CHECK(strcmp(engine.frozen_end_reason, "TARGET_REACHED") == 0);
    CHECK(strcmp(fake.trace,
                 "session-id,active,event-id,frozen,event,result,clear") == 0);
    CHECK(fake.relay_off_calls == 0U && fake.event_ids == 1U);
    CHECK(!focus_engine_confirm_end(&engine, true, 99999999));
    CHECK(fake.event_ids == 1U);
}

static void test_cancel_confirmation_before_target(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    start_at(&engine, 10U, 0);
    CHECK(focus_engine_request_end(&engine));
    CHECK(focus_engine_confirm_end(&engine, false, 3000000 + 9999999));
    CHECK(!engine.end_requested && engine.phase == FOCUS_ENGINE_RUNNING);
    CHECK(engine.effective_seconds == 9U);
    CHECK(!focus_engine_can_control_relay(&engine, true));
    CHECK(!focus_engine_can_control_relay(&engine, false));
}

static void test_confirm_before_second_boundary(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    start_at(&engine, 60U, 100);
    CHECK(focus_engine_request_end(&engine));
    CHECK(focus_engine_confirm_end(&engine, true, 3000100 + 999999));
    CHECK(engine.frozen_effective_seconds == 0U);
    CHECK(strcmp(engine.frozen_end_reason, "EARLY_END") == 0);
}

static void test_finish_failure_injection(void)
{
    static const char *const actions[] = {"frozen", "event", "result", "clear"};
    static const focus_engine_finish_step_t expected[] = {
        FOCUS_ENGINE_FINISH_PERSIST_FROZEN,
        FOCUS_ENGINE_FINISH_COMMIT_EVENT,
        FOCUS_ENGINE_FINISH_PERSIST_RESULT,
        FOCUS_ENGINE_FINISH_CLEAR_ACTIVE,
    };
    size_t index;
    for (index = 0; index < sizeof(actions) / sizeof(actions[0]); index++) {
        focus_runtime_engine_t engine;
        fake_port_t fake;
        char frozen_event[FOCUS_ENGINE_ID_BYTES];
        uint32_t frozen_seconds;
        init_engine(&engine, &fake);
        start_at(&engine, 5U, 0);
        fake.fail_action = actions[index];
        fake.fail_remaining = 1U;
        CHECK(focus_engine_request_end(&engine));
        CHECK(!focus_engine_confirm_end(&engine, true, 3000000 + 7654321));
        CHECK(engine.phase == FOCUS_ENGINE_SAVE_RETRY);
        CHECK(engine.finish_step == expected[index]);
        CHECK(!focus_engine_can_apply_queue(&engine));
        CHECK(!focus_engine_can_control_relay(&engine, false));
        snprintf(frozen_event, sizeof(frozen_event), "%s", engine.event_id);
        frozen_seconds = engine.frozen_effective_seconds;
        CHECK(focus_engine_retry_save(&engine));
        CHECK(engine.phase == FOCUS_ENGINE_READY);
        CHECK(strcmp(frozen_event, engine.event_id) == 0);
        CHECK(frozen_seconds == engine.frozen_effective_seconds);
        CHECK(fake.event_ids == 1U && fake.relay_off_calls == 1U);
        CHECK(fake.observed_effective == 7U);
        CHECK(strcmp(fake.observed_reason, "TARGET_REACHED") == 0);
    }
}

static void test_event_id_failure_is_retryable(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    uint32_t frozen_seconds;
    init_engine(&engine, &fake);
    start_at(&engine, 30U, 0);
    fake.fail_action = "event-id";
    fake.fail_remaining = 1U;
    CHECK(focus_engine_request_end(&engine));
    CHECK(!focus_engine_confirm_end(&engine, true, 3000000 + 12345678));
    CHECK(engine.phase == FOCUS_ENGINE_SAVE_RETRY);
    CHECK(engine.finish_step == FOCUS_ENGINE_FINISH_MAKE_EVENT_ID);
    CHECK(engine.event_id[0] == '\0');
    CHECK(fake.relay_off_calls == 1U);
    frozen_seconds = engine.frozen_effective_seconds;
    CHECK(focus_engine_retry_save(&engine));
    CHECK(engine.phase == FOCUS_ENGINE_READY);
    CHECK(fake.event_ids == 1U);
    CHECK(strcmp(engine.event_id, "event-1") == 0);
    CHECK(engine.frozen_effective_seconds == frozen_seconds);
    CHECK(fake.relay_off_calls == 1U);
    CHECK(!focus_engine_confirm_end(&engine, true, 99999999));
    CHECK(fake.event_ids == 1U);
}

static void test_checkpoint_failure_retries(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    start_at(&engine, 120U, 0);
    fake.fail_action = "checkpoint";
    fake.fail_remaining = 1U;
    CHECK(!focus_engine_tick(&engine, 33000000));
    CHECK(engine.next_checkpoint_seconds == 30U);
    CHECK(fake.relay_off_calls == 1U);
    CHECK(focus_engine_tick(&engine, 33000001));
    CHECK(fake.checkpoint_calls == 2U);
    CHECK(engine.next_checkpoint_seconds == 60U);
}

static void test_restore_prefers_frozen(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    focus_engine_restore_t restore;
    init_engine(&engine, &fake);
    memset(&restore, 0, sizeof(restore));
    restore.has_frozen = true;
    snprintf(restore.frozen.session_id, sizeof(restore.frozen.session_id), "frozen-session");
    snprintf(restore.frozen.event_id, sizeof(restore.frozen.event_id), "frozen-event");
    restore.frozen.planned_seconds = 60U;
    restore.frozen.effective_seconds = 77U;
    restore.frozen.mode = FOCUS_ENGINE_TIMED;
    restore.frozen.end_reason = "TARGET_REACHED";
    restore.frozen_next_step = FOCUS_ENGINE_FINISH_COMMIT_EVENT;
    restore.has_checkpoint = true;
    snprintf(restore.checkpoint_session_id, sizeof(restore.checkpoint_session_id), "stale-session");
    restore.checkpoint_effective_seconds = 30U;
    restore.checkpoint_planned_seconds = 60U;
    restore.checkpoint_mode = FOCUS_ENGINE_TIMED;

    CHECK(focus_engine_restore(&engine, &restore));
    CHECK(engine.phase == FOCUS_ENGINE_SAVE_RETRY);
    CHECK(strcmp(engine.session_id, "frozen-session") == 0);
    CHECK(strcmp(engine.event_id, "frozen-event") == 0);
    CHECK(engine.frozen_effective_seconds == 77U);
    CHECK(fake.event_ids == 0U && fake.relay_off_calls == 1U);
    CHECK(focus_engine_retry_save(&engine));
    CHECK(strcmp(fake.trace, "relay-off,event,result,clear") == 0);
}

static void test_legacy_committed_event_reuses_identity(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    focus_engine_restore_t restore;
    init_engine(&engine, &fake);
    memset(&restore, 0, sizeof(restore));
    restore.has_frozen = true;
    snprintf(restore.frozen.session_id, sizeof(restore.frozen.session_id),
             "legacy-committed-session");
    snprintf(restore.frozen.event_id, sizeof(restore.frozen.event_id),
             "legacy-committed-event");
    restore.frozen.planned_seconds = 60U;
    restore.frozen.effective_seconds = 83U;
    restore.frozen.mode = FOCUS_ENGINE_TIMED;
    restore.frozen.end_reason = "TARGET_REACHED";
    /* Old firmware already committed this event; resume at RESULT and never
     * create or rewrite a second event from the older checkpoint. */
    restore.frozen_next_step = FOCUS_ENGINE_FINISH_PERSIST_RESULT;

    CHECK(focus_engine_restore(&engine, &restore));
    CHECK(focus_engine_retry_save(&engine));
    CHECK(strcmp(fake.trace, "relay-off,result,clear") == 0);
    CHECK(fake.event_ids == 0U);
    CHECK(strcmp(fake.observed_session, "legacy-committed-session") == 0);
    CHECK(strcmp(fake.observed_event, "legacy-committed-event") == 0);
    CHECK(fake.observed_effective == 83U);
}

static void test_restore_checkpoint_once(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    focus_engine_restore_t restore;
    init_engine(&engine, &fake);
    memset(&restore, 0, sizeof(restore));
    restore.has_checkpoint = true;
    snprintf(restore.checkpoint_session_id, sizeof(restore.checkpoint_session_id), "session-old");
    restore.checkpoint_planned_seconds = 120U;
    restore.checkpoint_effective_seconds = 90U;
    restore.checkpoint_mode = FOCUS_ENGINE_TIMED;
    CHECK(focus_engine_restore(&engine, &restore));
    CHECK(engine.phase == FOCUS_ENGINE_SAVE_RETRY);
    CHECK(engine.frozen_effective_seconds == 90U);
    CHECK(strcmp(engine.frozen_end_reason, "EARLY_END") == 0);
    CHECK(fake.event_ids == 0U && fake.relay_off_calls == 1U);
    CHECK(focus_engine_retry_save(&engine));
    CHECK(fake.event_ids == 1U);
    CHECK(!focus_engine_retry_save(&engine));
    CHECK(fake.event_ids == 1U);
}

static void test_unpublished_active_is_not_recovered(void)
{
    CHECK(!focus_engine_active_is_published("prepared-session", false, ""));
    CHECK(!focus_engine_active_is_published("prepared-session", true, "older-session"));
    CHECK(!focus_engine_active_is_published("", true, ""));
    CHECK(focus_engine_active_is_published("published-session", true,
                                           "published-session"));
}

static void test_checkpoint_restore_end_reason(void)
{
    const uint32_t recovered[] = {60U, 61U};
    for (size_t i = 0; i < sizeof(recovered) / sizeof(recovered[0]); ++i) {
        focus_runtime_engine_t engine;
        fake_port_t fake;
        focus_engine_restore_t restore;
        init_engine(&engine, &fake);
        memset(&restore, 0, sizeof(restore));
        restore.has_checkpoint = true;
        snprintf(restore.checkpoint_session_id, sizeof(restore.checkpoint_session_id),
                 "target-session-%u", (unsigned)i);
        restore.checkpoint_planned_seconds = 60U;
        restore.checkpoint_effective_seconds = recovered[i];
        restore.checkpoint_mode = FOCUS_ENGINE_TIMED;
        CHECK(focus_engine_restore(&engine, &restore));
        CHECK(strcmp(engine.frozen_end_reason, "TARGET_REACHED") == 0);
        CHECK(focus_engine_retry_save(&engine));
        CHECK(strcmp(fake.observed_reason, "TARGET_REACHED") == 0);
        CHECK(fake.observed_effective == recovered[i]);
    }
}

static void test_shipped_v1_samples_and_free_migration(void)
{
    uint8_t sample[108] = {0};
    focus_persist_state_t state;

    /* Exact little-endian focus_v1/state bytes from the shipped 108-byte
     * layout: an idle FREE record with a legal 37-minute preference. */
    put_u32_le(sample, 0U, FOCUS_STATE_TASK_PICKER);
    put_u32_le(sample, 4U, FOCUS_MODE_FREE);
    put_u16_le(sample, 8U, 37U);
    sample[10] = 0U;
    put_i16_le(sample, 92U, 3);
    put_u32_le(sample, 96U, 0U);
    put_u32_le(sample, 100U, 0U);
    put_u32_le(sample, 104U, 9U);
    memcpy(&state, sample, sizeof(state));
    CHECK(state.ui_state == FOCUS_STATE_TASK_PICKER);
    CHECK(state.mode == FOCUS_MODE_FREE && state.minutes == 37U);
    CHECK(!state.has_active_session && state.selected_task == 3);
    CHECK(focus_model_normalize_legacy_idle(&state));
    CHECK(state.ui_state == FOCUS_STATE_SETUP);
    CHECK(state.mode == FOCUS_MODE_TIMED);
    CHECK(state.minutes == 35U && state.planned_seconds == 2100U);
    CHECK(state.next_event_seq == 9U && state.selected_task == 3);

    /* An active FREE sample is not normalized in place. It first produces one
     * frozen recovery result from its checkpoint, then the idle RESULT state
     * is normalized while retaining the user's legal minutes. */
    memset(sample, 0, sizeof(sample));
    put_u32_le(sample, 0U, FOCUS_STATE_FOCUSING);
    put_u32_le(sample, 4U, FOCUS_MODE_FREE);
    put_u16_le(sample, 8U, 42U);
    sample[10] = 1U;
    memcpy(sample + 11U, "legacy-free-active", sizeof("legacy-free-active"));
    put_i16_le(sample, 92U, 1);
    put_u32_le(sample, 96U, 0U);
    put_u32_le(sample, 100U, 90U);
    put_u32_le(sample, 104U, 12U);
    memcpy(&state, sample, sizeof(state));
    CHECK(state.has_active_session && state.mode == FOCUS_MODE_FREE);
    CHECK(strcmp(state.active_session_id, "legacy-free-active") == 0);
    CHECK(!focus_model_normalize_legacy_idle(&state));

    focus_runtime_engine_t engine;
    fake_port_t fake;
    focus_engine_restore_t restore;
    init_engine(&engine, &fake);
    memset(&restore, 0, sizeof(restore));
    restore.has_checkpoint = true;
    snprintf(restore.checkpoint_session_id, sizeof(restore.checkpoint_session_id), "%s",
             state.active_session_id);
    restore.checkpoint_effective_seconds = state.last_persisted_effective_seconds;
    restore.checkpoint_planned_seconds = state.planned_seconds;
    restore.checkpoint_mode = FOCUS_ENGINE_LEGACY_FREE;
    CHECK(focus_engine_restore(&engine, &restore));
    CHECK(focus_engine_retry_save(&engine));
    CHECK(fake.event_ids == 1U);
    CHECK(fake.observed_effective == 90U);
    CHECK(strcmp(fake.observed_reason, "EARLY_END") == 0);

    state.has_active_session = false;
    state.active_session_id[0] = '\0';
    state.ui_state = FOCUS_STATE_RESULT;
    CHECK(focus_model_normalize_legacy_idle(&state));
    CHECK(state.ui_state == FOCUS_STATE_RESULT);
    CHECK(state.mode == FOCUS_MODE_TIMED);
    CHECK(state.minutes == 40U && state.planned_seconds == 2400U);
}

static void test_five_minute_timer_steps(void)
{
    CHECK(FOCUS_DEFAULT_MINUTES == 25U);
    CHECK(focus_model_snap_minutes(0U) == 5U);
    CHECK(focus_model_snap_minutes(1U) == 5U);
    CHECK(focus_model_snap_minutes(5U) == 5U);
    CHECK(focus_model_snap_minutes(7U) == 5U);
    CHECK(focus_model_snap_minutes(8U) == 10U);
    CHECK(focus_model_snap_minutes(23U) == 25U);
    CHECK(focus_model_snap_minutes(25U) == 25U);
    CHECK(focus_model_snap_minutes(27U) == 25U);
    CHECK(focus_model_snap_minutes(28U) == 30U);
    CHECK(focus_model_snap_minutes(119U) == 120U);
    CHECK(focus_model_snap_minutes(120U) == 120U);
    CHECK(focus_model_snap_minutes(121U) == 120U);

    focus_persist_state_t idle = {
        .ui_state = FOCUS_STATE_SETUP,
        .mode = FOCUS_MODE_TIMED,
        .minutes = 37U,
        .planned_seconds = 2220U,
        .selected_task = 0,
        .next_event_seq = 1U,
    };
    CHECK(focus_model_normalize_legacy_idle(&idle));
    CHECK(idle.minutes == 35U && idle.planned_seconds == 2100U);

    focus_persist_state_t active = idle;
    active.has_active_session = true;
    active.minutes = 37U;
    active.planned_seconds = 2220U;
    snprintf(active.active_session_id, sizeof(active.active_session_id), "active-step-compat");
    CHECK(!focus_model_normalize_legacy_idle(&active));
    CHECK(active.minutes == 37U && active.planned_seconds == 2220U);
}

static void test_legacy_free_and_storage_relay_rules(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    focus_engine_restore_t restore;
    init_engine(&engine, &fake);
    CHECK(!focus_engine_prepare_start(&engine, 0, 60U, FOCUS_ENGINE_LEGACY_FREE));
    CHECK(focus_engine_can_control_relay(&engine, true));
    focus_engine_set_storage_error(&engine, true);
    CHECK(!focus_engine_can_control_relay(&engine, true));
    CHECK(focus_engine_can_control_relay(&engine, false));
    focus_engine_set_storage_error(&engine, false);

    memset(&restore, 0, sizeof(restore));
    restore.has_checkpoint = true;
    snprintf(restore.checkpoint_session_id, sizeof(restore.checkpoint_session_id), "legacy-free");
    restore.checkpoint_effective_seconds = 30U;
    restore.checkpoint_mode = FOCUS_ENGINE_LEGACY_FREE;
    CHECK(focus_engine_restore(&engine, &restore));
    CHECK(engine.mode == FOCUS_ENGINE_LEGACY_FREE);
    CHECK(!focus_engine_can_control_relay(&engine, true));
    CHECK(!focus_engine_can_control_relay(&engine, false));
}

static void test_long_actual_duration_and_early_reason(void)
{
    focus_runtime_engine_t engine;
    fake_port_t fake;
    init_engine(&engine, &fake);
    start_at(&engine, 7200U, 0);
    CHECK(focus_engine_tick(&engine, 3000000 + INT64_C(90061000000)));
    CHECK(engine.effective_seconds == 90061U);
    CHECK(engine.phase == FOCUS_ENGINE_OVERTIME);
    CHECK(focus_engine_request_end(&engine));
    CHECK(focus_engine_confirm_end(&engine, true, 3000000 + INT64_C(90061999999)));
    CHECK(engine.frozen_effective_seconds == 90061U);
    CHECK(strcmp(engine.frozen_end_reason, "TARGET_REACHED") == 0);
}

typedef struct {
    focus_task_t original_task;
    focus_task_t live_task;
    focus_task_t staged_task;
    focus_task_t active_snapshot;
    focus_task_t committed_event_task;
    focus_engine_frozen_t committed_event;
    focus_completion_core_t completion;
    focus_completion_meta_state_t queue_meta;
    bool has_active_snapshot;
    bool has_staged_queue;
    bool event_committed;
    bool relay_forced_off;
    unsigned checkpoint_calls;
} active_completion_fixture_t;

static focus_task_t integration_task(bool authoritative)
{
    focus_task_t task;
    memset(&task, 0, sizeof(task));
    snprintf(task.occurrence_id, sizeof(task.occurrence_id), "%s",
             "occurrence-active-001");
    snprintf(task.task_id, sizeof(task.task_id), "%s", "task-focus-001");
    snprintf(task.title, sizeof(task.title), "%s",
             authoritative ? "authoritative title after completion" :
                             "original title frozen at start");
    snprintf(task.list_name, sizeof(task.list_name), "%s",
             authoritative ? "authoritative-list" : "original-list");
    snprintf(task.ancestor_path, sizeof(task.ancestor_path), "%s",
             authoritative ? "new/course/path" : "original/course/path");
    task.priority = authoritative ? 4 : 2;
    task.completed = authoritative;
    task.task_revision = authoritative ? 42 : 41;
    task.completion_version = authoritative ? 8 : 7;
    snprintf(task.scheduled_date, sizeof(task.scheduled_date), "%s",
             authoritative ? "2026-09-25" : "2026-09-24");
    task.lock_required = !authoritative;
    snprintf(task.project_id, sizeof(task.project_id), "%s",
             authoritative ? "project-new" : "project-original");
    snprintf(task.companion_id, sizeof(task.companion_id), "%s",
             authoritative ? "companion-new" : "companion-original");
    snprintf(task.voyage_goal_id, sizeof(task.voyage_goal_id), "%s",
             authoritative ? "goal-new" : "goal-original");
    task.planned_minutes = authoritative ? 30U : 1U;
    return task;
}

static bool integration_new_id(void *context, focus_engine_id_kind_t kind,
                               char *out, size_t out_size)
{
    (void)context;
    snprintf(out, out_size, "%s", kind == FOCUS_ENGINE_ID_SESSION ?
             "session-active-snapshot" : "event-active-snapshot");
    return true;
}

static bool integration_persist_active(void *context, const char *session_id,
                                       uint32_t planned_seconds,
                                       focus_engine_mode_t mode)
{
    active_completion_fixture_t *fixture = context;
    CHECK(strcmp(session_id, "session-active-snapshot") == 0);
    CHECK(planned_seconds == 60U && mode == FOCUS_ENGINE_TIMED);
    fixture->active_snapshot = fixture->live_task;
    fixture->has_active_snapshot = true;
    return true;
}

static bool integration_checkpoint(void *context, const char *session_id,
                                   uint32_t effective_seconds)
{
    active_completion_fixture_t *fixture = context;
    CHECK(strcmp(session_id, "session-active-snapshot") == 0);
    CHECK(effective_seconds >= FOCUS_ENGINE_CHECKPOINT_SECONDS);
    fixture->checkpoint_calls++;
    return true;
}

static void integration_force_relay_off(void *context)
{
    active_completion_fixture_t *fixture = context;
    fixture->relay_forced_off = true;
}

static bool integration_persist_frozen(void *context,
                                       const focus_engine_frozen_t *frozen)
{
    active_completion_fixture_t *fixture = context;
    CHECK(fixture->has_active_snapshot);
    CHECK(strcmp(frozen->session_id, "session-active-snapshot") == 0);
    CHECK(strcmp(frozen->event_id, "event-active-snapshot") == 0);
    return true;
}

static bool integration_commit_event(void *context,
                                     const focus_engine_frozen_t *frozen)
{
    active_completion_fixture_t *fixture = context;
    CHECK(fixture->has_active_snapshot);
    fixture->committed_event_task = fixture->active_snapshot;
    fixture->committed_event = *frozen;
    fixture->event_committed = true;
    return true;
}

static bool integration_finish_step(void *context,
                                    const focus_engine_frozen_t *frozen)
{
    active_completion_fixture_t *fixture = context;
    CHECK(fixture->event_committed);
    CHECK(strcmp(frozen->event_id, fixture->committed_event.event_id) == 0);
    CHECK(frozen->effective_seconds == fixture->committed_event.effective_seconds);
    return true;
}

static focus_completion_record_t integration_completion_request(
    const focus_task_t *task, uint32_t overlay_epoch)
{
    focus_completion_record_t record;
    memset(&record, 0, sizeof(record));
    record.occupied = true;
    record.slot = 0U;
    record.generation = 1U;
    record.order = 1U;
    record.overlay_epoch = overlay_epoch;
    record.state = FOCUS_COMPLETION_RECORD_PENDING;
    record.request.schema_version = FOCUS_COMPLETION_SCHEMA_VERSION;
    snprintf(record.request.event_id, sizeof(record.request.event_id), "%s",
             "11111111-1111-4111-8111-111111111111");
    snprintf(record.request.device_id, sizeof(record.request.device_id), "%s",
             "22222222-2222-4222-8222-222222222222");
    snprintf(record.request.world_id, sizeof(record.request.world_id), "%s",
             "33333333-3333-4333-8333-333333333333");
    record.request.world_epoch = 1U;
    snprintf(record.request.task_id, sizeof(record.request.task_id), "%s",
             task->task_id);
    snprintf(record.request.occurrence_id,
             sizeof(record.request.occurrence_id), "%s", task->occurrence_id);
    record.request.task_revision = task->task_revision;
    record.request.completion_version = task->completion_version;
    record.request.clock_synced = false;
    record.request.created_at_utc_millis = 0;
    snprintf(record.request.boot_id, sizeof(record.request.boot_id), "%s",
             "44444444-4444-4444-8444-444444444444");
    return record;
}

static void test_running_completion_preserves_active_snapshot(void)
{
    active_completion_fixture_t fixture;
    focus_runtime_engine_t engine;
    focus_engine_port_t port;
    memset(&fixture, 0, sizeof(fixture));
    memset(&port, 0, sizeof(port));
    fixture.original_task = integration_task(false);
    fixture.live_task = fixture.original_task;
    fixture.staged_task = integration_task(true);
    fixture.queue_meta.overlay_epoch = 1U;
    fixture.queue_meta.authoritative_revision_valid = true;
    fixture.queue_meta.authoritative_revision = fixture.original_task.task_revision;
    focus_completion_core_init(&fixture.completion);
    focus_completion_core_set_meta(&fixture.completion, 1U, true,
                                   fixture.original_task.task_revision, false, 0);

    port.context = &fixture;
    port.new_id = integration_new_id;
    port.persist_active = integration_persist_active;
    port.persist_checkpoint = integration_checkpoint;
    port.force_relay_off = integration_force_relay_off;
    port.persist_frozen = integration_persist_frozen;
    port.commit_event = integration_commit_event;
    port.persist_result = integration_finish_step;
    port.clear_active = integration_finish_step;
    focus_engine_init(&engine, &port);

    CHECK(focus_engine_prepare_start(&engine, 0, 60U, FOCUS_ENGINE_TIMED));
    CHECK(focus_engine_tick(&engine, FOCUS_ENGINE_COUNTDOWN_US));
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING && fixture.has_active_snapshot);
    CHECK(memcmp(&fixture.active_snapshot, &fixture.original_task,
                 sizeof(focus_task_t)) == 0);
    CHECK(focus_engine_tick(&engine, FOCUS_ENGINE_COUNTDOWN_US + INT64_C(4500000)));
    CHECK(engine.effective_seconds == 4U);

    focus_completion_record_t completion = integration_completion_request(
        &fixture.active_snapshot, fixture.completion.overlay_epoch);
    CHECK(focus_completion_request_valid(&completion.request));
    CHECK(focus_completion_core_insert(&fixture.completion, &completion));
    focus_completion_core_set_client_capability(&fixture.completion, true);
    CHECK(focus_completion_core_mark_served(&fixture.completion,
                                            completion.request.event_id));
    uint8_t slot = UINT8_MAX;
    CHECK(focus_completion_core_check_ack(
              &fixture.completion, completion.request.event_id,
              FOCUS_COMPLETION_RECEIPT_APPLIED, "completed by phone", &slot) ==
          FOCUS_COMPLETION_ACK_NEW);
    CHECK(slot == completion.slot);
    CHECK(focus_completion_core_apply_ack(
        &fixture.completion, slot, FOCUS_COMPLETION_RECEIPT_APPLIED,
        "completed by phone", 2U));
    CHECK(focus_completion_core_overlay(&fixture.completion,
                                        fixture.original_task.occurrence_id) ==
          FOCUS_COMPLETION_OVERLAY_SYNCED);
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING && engine.effective_seconds == 4U);

    CHECK(focus_completion_meta_prepare(&fixture.queue_meta,
                                        fixture.staged_task.task_revision));
    fixture.has_staged_queue = true;
    CHECK(!focus_engine_can_apply_queue(&engine));
    CHECK(memcmp(&fixture.live_task, &fixture.original_task,
                 sizeof(focus_task_t)) == 0);

    CHECK(focus_engine_tick(&engine,
                            FOCUS_ENGINE_COUNTDOWN_US + INT64_C(35250000)));
    CHECK(engine.phase == FOCUS_ENGINE_RUNNING);
    CHECK(engine.effective_seconds == 35U && fixture.checkpoint_calls == 1U);
    CHECK(focus_engine_request_end(&engine));
    CHECK(focus_engine_confirm_end(
        &engine, true, FOCUS_ENGINE_COUNTDOWN_US + INT64_C(36750000)));
    CHECK(engine.phase == FOCUS_ENGINE_READY && !fixture.relay_forced_off);
    CHECK(fixture.event_committed);
    CHECK(fixture.committed_event.effective_seconds == 36U);
    CHECK(strcmp(fixture.committed_event.end_reason, "EARLY_END") == 0);
    CHECK(memcmp(&fixture.committed_event_task, &fixture.original_task,
                 sizeof(focus_task_t)) == 0);
    CHECK(memcmp(&fixture.committed_event_task, &fixture.staged_task,
                 sizeof(focus_task_t)) != 0);
    CHECK(strcmp(fixture.committed_event_task.occurrence_id,
                 completion.request.occurrence_id) == 0);
    CHECK(strcmp(fixture.committed_event_task.task_id,
                 completion.request.task_id) == 0);
    CHECK(fixture.committed_event_task.task_revision == 41);
    CHECK(fixture.committed_event_task.completion_version == 7);

    CHECK(fixture.has_staged_queue && focus_engine_can_apply_queue(&engine));
    fixture.live_task = fixture.staged_task;
    CHECK(focus_completion_meta_commit(&fixture.queue_meta,
                                       fixture.staged_task.task_revision));
    focus_completion_core_set_meta(
        &fixture.completion, fixture.queue_meta.overlay_epoch,
        fixture.queue_meta.authoritative_revision_valid,
        fixture.queue_meta.authoritative_revision,
        fixture.queue_meta.pending_revision_valid,
        fixture.queue_meta.pending_revision);
    CHECK(fixture.live_task.completed && fixture.live_task.task_revision == 42);
    CHECK(focus_completion_core_overlay(&fixture.completion,
                                        fixture.original_task.occurrence_id) ==
          FOCUS_COMPLETION_OVERLAY_NONE);
    CHECK(memcmp(&fixture.committed_event_task, &fixture.original_task,
                 sizeof(focus_task_t)) == 0);
}

int main(void)
{
    test_countdown_boundaries();
    test_active_persist_retry_keeps_session_id();
    test_deadline_cancel_retries_failed_start();
    test_timer_overtime_and_checkpoints();
    test_confirmation_refresh_cancel_and_cross_target();
    test_cancel_confirmation_before_target();
    test_confirm_before_second_boundary();
    test_finish_failure_injection();
    test_event_id_failure_is_retryable();
    test_checkpoint_failure_retries();
    test_restore_prefers_frozen();
    test_legacy_committed_event_reuses_identity();
    test_restore_checkpoint_once();
    test_unpublished_active_is_not_recovered();
    test_checkpoint_restore_end_reason();
    test_shipped_v1_samples_and_free_migration();
    test_five_minute_timer_steps();
    test_legacy_free_and_storage_relay_rules();
    test_long_actual_duration_and_early_reason();
    test_running_completion_preserves_active_snapshot();
    if (failures != 0) {
        fprintf(stderr, "%d assertion(s) failed\n", failures);
        return EXIT_FAILURE;
    }
    puts("PASS C04-09 running completion keeps timer and frozen task snapshot");
    puts("ALL STAR TIMER ENGINE TESTS PASSED");
    return EXIT_SUCCESS;
}
