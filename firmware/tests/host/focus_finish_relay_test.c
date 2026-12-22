#include "focus_runtime_engine.h"

#include <assert.h>
#include <stdio.h>
#include <string.h>

typedef struct {
    unsigned relay_off_calls;
    unsigned frozen_failures;
} relay_fixture_t;

static bool new_id(void *context, focus_engine_id_kind_t kind,
                   char *out, size_t out_size)
{
    (void)context;
    snprintf(out, out_size, "%s", kind == FOCUS_ENGINE_ID_SESSION ?
             "session-lock-test" : "event-lock-test");
    return true;
}

static bool persist_active(void *context, const char *session_id,
                           uint32_t planned_seconds, focus_engine_mode_t mode)
{
    (void)context;
    return strcmp(session_id, "session-lock-test") == 0 &&
        planned_seconds == 60U && mode == FOCUS_ENGINE_TIMED;
}

static bool persist_checkpoint(void *context, const char *session_id,
                               uint32_t effective_seconds)
{
    (void)context;
    (void)session_id;
    (void)effective_seconds;
    return true;
}

static void force_relay_off(void *context)
{
    relay_fixture_t *fixture = context;
    fixture->relay_off_calls++;
}

static bool persist_frozen(void *context, const focus_engine_frozen_t *frozen)
{
    relay_fixture_t *fixture = context;
    (void)frozen;
    if (fixture->frozen_failures == 0U) return true;
    fixture->frozen_failures--;
    return false;
}

static bool persist_success(void *context, const focus_engine_frozen_t *frozen)
{
    (void)context;
    (void)frozen;
    return true;
}

static void init_engine(focus_runtime_engine_t *engine, relay_fixture_t *fixture)
{
    focus_engine_port_t port;
    memset(fixture, 0, sizeof(*fixture));
    memset(&port, 0, sizeof(port));
    port.context = fixture;
    port.new_id = new_id;
    port.persist_active = persist_active;
    port.persist_checkpoint = persist_checkpoint;
    port.force_relay_off = force_relay_off;
    port.persist_frozen = persist_frozen;
    port.commit_event = persist_success;
    port.persist_result = persist_success;
    port.clear_active = persist_success;
    focus_engine_init(engine, &port);
}

static void start_engine(focus_runtime_engine_t *engine)
{
    assert(focus_engine_prepare_start(engine, 0, 60U, FOCUS_ENGINE_TIMED));
    assert(focus_engine_tick(engine, FOCUS_ENGINE_COUNTDOWN_US));
    assert(engine->phase == FOCUS_ENGINE_RUNNING);
}

int main(void)
{
    focus_runtime_engine_t engine;
    relay_fixture_t fixture;

    init_engine(&engine, &fixture);
    start_engine(&engine);
    assert(focus_engine_request_end(&engine));
    assert(focus_engine_confirm_end(&engine, true,
                                    FOCUS_ENGINE_COUNTDOWN_US + INT64_C(1000000)));
    assert(engine.phase == FOCUS_ENGINE_READY);
    assert(fixture.relay_off_calls == 0U);

    init_engine(&engine, &fixture);
    start_engine(&engine);
    fixture.frozen_failures = 1U;
    assert(focus_engine_request_end(&engine));
    assert(!focus_engine_confirm_end(&engine, true,
                                     FOCUS_ENGINE_COUNTDOWN_US + INT64_C(1000000)));
    assert(engine.phase == FOCUS_ENGINE_SAVE_RETRY);
    assert(fixture.relay_off_calls == 1U);
    assert(focus_engine_retry_save(&engine));
    assert(engine.phase == FOCUS_ENGINE_READY);
    assert(fixture.relay_off_calls == 1U);

    puts("ALL FOCUS FINISH RELAY TESTS PASSED");
    return 0;
}
