#include "focus_runtime.h"

#include "focus_runtime_engine.h"
#include "focus_archive.h"
#include "focus_completion.h"
#include "relay_driver.h"
#include "lock_auto_close_core.h"

#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "cJSON.h"

#include <limits.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

#ifndef CONFIG_FOCUS_STAGE04_TEST_SEED
#define CONFIG_FOCUS_STAGE04_TEST_SEED 0
#endif

static const char *TAG = "focus";
static focus_runtime_state_t *runtime_ptr;
static focus_storage_t *storage_ptr;
static focus_event_record_t *event_scratch;
static focus_storage_session_record_t *session_scratch;
static focus_storage_checkpoint_t *checkpoint_scratch;
static focus_runtime_engine_t engine;
static lock_auto_close_core_t lock_auto_close;

#define runtime (*runtime_ptr)
#define storage (*storage_ptr)

static void say(const char *message)
{
    snprintf(runtime.message, sizeof(runtime.message), "%s", message ? message : "");
}

static void publish_lock_auto_close(int64_t now_us)
{
    if (runtime_ptr == NULL) return;
    runtime.lock_auto_close_remaining_seconds =
        lock_auto_close_remaining_seconds(&lock_auto_close, now_us);
    runtime.lock_auto_close_active = lock_auto_close.active &&
        runtime.lock_auto_close_remaining_seconds != 0U;
}

static void cancel_lock_auto_close(void)
{
    lock_auto_close_cancel(&lock_auto_close);
    if (runtime_ptr != NULL) {
        runtime.lock_auto_close_active = false;
        runtime.lock_auto_close_remaining_seconds = 0U;
    }
}

static void force_lock_closed(void)
{
    cancel_lock_auto_close();
    relay_force_off();
    if (runtime_ptr != NULL) runtime.relay_on = false;
}

static void arm_lock_auto_close(int64_t now_us)
{
    lock_auto_close_arm(&lock_auto_close, now_us);
    publish_lock_auto_close(now_us);
}

static esp_err_t open_lock_for_grace_period(int64_t now_us)
{
    cancel_lock_auto_close();
    esp_err_t error = relay_set(true);
    if (error != ESP_OK) {
        force_lock_closed();
        return error;
    }
    runtime.relay_on = true;
    arm_lock_auto_close(now_us);
    return ESP_OK;
}

static void tick_lock_auto_close(int64_t now_us)
{
    if (!lock_auto_close_tick(&lock_auto_close, now_us)) {
        publish_lock_auto_close(now_us);
        return;
    }
    esp_err_t error = relay_set(false);
    if (error != ESP_OK) {
        relay_force_off();
        ESP_LOGE(TAG, "LOCK_AUTO_CLOSE_FAILED %s", esp_err_to_name(error));
        say("盒锁自动关闭失败，请检查硬件");
    }
    runtime.relay_on = false;
    publish_lock_auto_close(now_us);
}

static void latch_storage_error(void)
{
    focus_engine_set_storage_error(&engine, true);
    force_lock_closed();
    runtime.storage_error = true;
}

static esp_err_t save_public_state(const focus_persist_state_t *saved)
{
    esp_err_t error = focus_storage_save_state(&storage, saved);
    if (error != ESP_OK) {
        latch_storage_error();
    } else if (engine.phase == FOCUS_ENGINE_READY &&
               engine.finish_step == FOCUS_ENGINE_FINISH_NONE) {
        focus_engine_set_storage_error(&engine, false);
        runtime.storage_error = false;
    }
    return error;
}

static uint16_t legal_minutes(uint16_t minutes)
{
    if (minutes < FOCUS_MIN_MINUTES || minutes > FOCUS_MAX_MINUTES) {
        return FOCUS_DEFAULT_MINUTES;
    }
    return focus_model_snap_minutes(minutes);
}

static focus_persist_state_t saved_from_runtime(void)
{
    focus_persist_state_t saved = storage.state;
    saved.ui_state = runtime.ui_state;
    saved.mode = runtime.mode;
    saved.minutes = runtime.minutes;
    saved.has_active_session = runtime.has_active_session;
    snprintf(saved.active_session_id, sizeof(saved.active_session_id), "%s",
             runtime.active_session_id);
    saved.selected_task = runtime.selected_task;
    saved.planned_seconds = runtime.planned_seconds;
    saved.last_persisted_effective_seconds = runtime.last_persisted_effective_seconds;
    saved.next_event_seq = runtime.next_event_seq;
    return saved;
}

static void public_from_saved(void)
{
    const focus_persist_state_t *saved = &storage.state;
    runtime.ui_state = saved->ui_state;
    runtime.mode = saved->mode;
    runtime.phase = FOCUS_PHASE_READY;
    runtime.minutes = legal_minutes(saved->minutes);
    runtime.has_active_session = saved->has_active_session;
    snprintf(runtime.active_session_id, sizeof(runtime.active_session_id), "%s",
             saved->active_session_id);
    runtime.selected_task = saved->selected_task;
    runtime.planned_seconds = saved->planned_seconds;
    runtime.last_persisted_effective_seconds = saved->last_persisted_effective_seconds;
    runtime.effective_seconds = saved->last_persisted_effective_seconds;
    runtime.remaining_seconds = runtime.planned_seconds > runtime.effective_seconds
        ? runtime.planned_seconds - runtime.effective_seconds : 0;
    runtime.next_event_seq = saved->next_event_seq ? saved->next_event_seq : 1U;
    runtime.pending_event_count = storage.event_count;
    runtime.relay_on = relay_is_on();
}

static focus_mode_t public_mode(focus_engine_mode_t mode)
{
    return mode == FOCUS_ENGINE_LEGACY_FREE ? FOCUS_MODE_FREE : FOCUS_MODE_TIMED;
}

static focus_engine_mode_t engine_mode(focus_mode_t mode)
{
    return mode == FOCUS_MODE_FREE ? FOCUS_ENGINE_LEGACY_FREE : FOCUS_ENGINE_TIMED;
}

static void sync_engine_state(int64_t now_us)
{
    runtime.phase = engine.phase;
    /* READY has no engine-owned timer. Keep the configured duration loaded from
     * focus_v1, or the just-persisted RESULT values, instead of replacing them
     * with the zeroed engine defaults during boot/cancel. */
    if (engine.phase != FOCUS_ENGINE_READY) {
        runtime.mode = public_mode(engine.mode);
        runtime.planned_seconds = engine.planned_seconds;
        runtime.effective_seconds = engine.phase == FOCUS_ENGINE_SAVE_RETRY
            ? engine.frozen_effective_seconds : engine.effective_seconds;
        runtime.remaining_seconds = engine.remaining_seconds;
    }
    runtime.overtime_seconds = runtime.effective_seconds > runtime.planned_seconds
        ? runtime.effective_seconds - runtime.planned_seconds : 0U;
    runtime.countdown_remaining_ms = 0U;
    if (engine.phase == FOCUS_ENGINE_COUNTDOWN && now_us < engine.countdown_deadline_us) {
        uint64_t remaining_us = (uint64_t)(engine.countdown_deadline_us - now_us);
        uint64_t remaining_ms = (remaining_us + 999U) / 1000U;
        runtime.countdown_remaining_ms = remaining_ms > UINT32_MAX
            ? UINT32_MAX : (uint32_t)remaining_ms;
    }
    runtime.started_monotonic_us = engine.started_monotonic_us;
    runtime.end_requested = engine.end_requested;
    runtime.storage_error = engine.storage_error;
    runtime.has_active_session = engine.phase == FOCUS_ENGINE_RUNNING ||
        engine.phase == FOCUS_ENGINE_OVERTIME || engine.phase == FOCUS_ENGINE_SAVE_RETRY;
    snprintf(runtime.active_session_id, sizeof(runtime.active_session_id), "%s",
             runtime.has_active_session ? engine.session_id : "");
    if (engine.phase == FOCUS_ENGINE_READY) {
        if (runtime.ui_state != FOCUS_STATE_RESULT) runtime.ui_state = FOCUS_STATE_SETUP;
    } else if (engine.phase == FOCUS_ENGINE_COUNTDOWN) {
        runtime.ui_state = FOCUS_STATE_SETUP;
    } else {
        runtime.ui_state = FOCUS_STATE_FOCUSING;
    }
    runtime.relay_on = relay_is_on();
    publish_lock_auto_close(now_us);
    runtime.pending_event_count = storage.event_count;
}

static int selected_task_index(void)
{
    return runtime.selected_task >= 0 && runtime.selected_task < (int)runtime.task_count
        ? runtime.selected_task : -1;
}

static const char *selected_occurrence(void)
{
    int index = selected_task_index();
    return index >= 0 ? runtime.tasks[index].occurrence_id : NULL;
}

static bool json_u32(const cJSON *object, const char *key, uint32_t *out)
{
    const cJSON *value = cJSON_GetObjectItemCaseSensitive(object, key);
    if (!cJSON_IsNumber(value) || !isfinite(value->valuedouble) ||
        value->valuedouble < 0.0 || value->valuedouble > (double)UINT32_MAX ||
        floor(value->valuedouble) != value->valuedouble) {
        return false;
    }
    *out = (uint32_t)value->valuedouble;
    return true;
}

/* Old firmware committed the monolithic event before clearing focus_v1/state.
 * A power cut between those writes leaves the event as the authoritative
 * result. Recover its exact transaction identity and seconds instead of
 * inventing a second event from the older 30-second checkpoint. */
static esp_err_t load_legacy_committed_result(const char *session_id,
                                               char event_id[FOCUS_ID_BYTES],
                                               uint32_t *planned_seconds,
                                               uint32_t *effective_seconds,
                                               char end_reason[FOCUS_REASON_BYTES])
{
    esp_err_t error = focus_storage_load_session_event(&storage, session_id,
                                                       event_scratch);
    if (error != ESP_OK) return error;
    size_t json_bytes = strnlen(event_scratch->json, sizeof(event_scratch->json));
    if (!json_bytes || json_bytes >= sizeof(event_scratch->json)) {
        return ESP_ERR_INVALID_SIZE;
    }
    cJSON *root = cJSON_ParseWithLength(event_scratch->json, json_bytes);
    const cJSON *root_event_id = cJSON_GetObjectItemCaseSensitive(root, "eventId");
    const cJSON *root_session_id = cJSON_GetObjectItemCaseSensitive(root, "sessionId");
    const cJSON *payload = cJSON_GetObjectItemCaseSensitive(root, "payload");
    const cJSON *session = cJSON_GetObjectItemCaseSensitive(payload, "session");
    const cJSON *payload_session_id = cJSON_GetObjectItemCaseSensitive(session, "sessionId");
    const cJSON *reason = cJSON_GetObjectItemCaseSensitive(session, "endReason");
    uint32_t committed_seconds = 0;
    bool valid = cJSON_IsObject(root) && cJSON_IsString(root_event_id) &&
        root_event_id->valuestring[0] &&
        strnlen(root_event_id->valuestring, FOCUS_ID_BYTES) < FOCUS_ID_BYTES &&
        cJSON_IsString(root_session_id) &&
        !strcmp(root_session_id->valuestring, session_id) &&
        cJSON_IsObject(payload) && cJSON_IsObject(session) &&
        cJSON_IsString(payload_session_id) &&
        !strcmp(payload_session_id->valuestring, session_id) &&
        json_u32(session, "plannedSeconds", planned_seconds) &&
        json_u32(session, "effectiveSeconds", effective_seconds) &&
        json_u32(session, "committedEffectiveSeconds", &committed_seconds) &&
        committed_seconds == *effective_seconds && cJSON_IsString(reason) &&
        (!strcmp(reason->valuestring, "EARLY_END") ||
         !strcmp(reason->valuestring, "TARGET_REACHED"));
    if (valid) {
        snprintf(event_id, FOCUS_ID_BYTES, "%s", root_event_id->valuestring);
        snprintf(end_reason, FOCUS_REASON_BYTES, "%s", reason->valuestring);
    }
    cJSON_Delete(root);
    return valid ? ESP_OK : ESP_ERR_INVALID_STATE;
}

static bool port_new_id(void *context, focus_engine_id_kind_t kind,
                        char *out, size_t out_size)
{
    (void)context;
    (void)kind;
    focus_storage_uuid(out, out_size);
    return out && out[0];
}

static bool port_persist_active(void *context, const char *session_id,
                                uint32_t planned_seconds, focus_engine_mode_t mode)
{
    (void)context;
    const char *occurrence_id = selected_occurrence();
    if (!occurrence_id) return false;
    esp_err_t error = focus_storage_save_active(&storage, session_id, public_mode(mode),
                                                planned_seconds, occurrence_id);
    if (error != ESP_OK) return false;
    focus_persist_state_t saved = saved_from_runtime();
    saved.ui_state = FOCUS_STATE_FOCUSING;
    saved.mode = public_mode(mode);
    saved.has_active_session = true;
    snprintf(saved.active_session_id, sizeof(saved.active_session_id), "%s", session_id);
    saved.planned_seconds = planned_seconds;
    saved.last_persisted_effective_seconds = 0U;
    error = focus_storage_save_state(&storage, &saved);
    if (error == ESP_OK) {
        runtime.last_persisted_effective_seconds = 0U;
        runtime.next_event_seq = saved.next_event_seq;
    }
    return error == ESP_OK;
}

static bool port_persist_checkpoint(void *context, const char *session_id,
                                    uint32_t effective_seconds)
{
    (void)context;
    esp_err_t error = focus_storage_save_checkpoint_v3(
        &storage, session_id, engine.planned_seconds, effective_seconds,
        public_mode(engine.mode));
    if (error != ESP_OK) return false;
    focus_persist_state_t saved = saved_from_runtime();
    saved.ui_state = FOCUS_STATE_FOCUSING;
    saved.mode = public_mode(engine.mode);
    saved.has_active_session = true;
    snprintf(saved.active_session_id, sizeof(saved.active_session_id), "%s", session_id);
    saved.planned_seconds = engine.planned_seconds;
    saved.last_persisted_effective_seconds = effective_seconds;
    error = focus_storage_save_state(&storage, &saved);
    if (error == ESP_OK) runtime.last_persisted_effective_seconds = effective_seconds;
    return error == ESP_OK;
}

static void port_force_relay_off(void *context)
{
    (void)context;
    force_lock_closed();
}

static bool port_persist_frozen(void *context, const focus_engine_frozen_t *frozen)
{
    (void)context;
    return focus_storage_save_frozen(&storage, frozen->session_id, frozen->event_id,
                                     frozen->effective_seconds, frozen->end_reason) == ESP_OK;
}

static uint32_t next_available_event_seq(void)
{
    uint32_t next = storage.state.next_event_seq ? storage.state.next_event_seq : 1U;
    for (uint32_t i = 0; i < storage.event_count; ++i) {
        if (storage.events[i].event_seq >= next && storage.events[i].event_seq < UINT32_MAX) {
            next = storage.events[i].event_seq + 1U;
        }
    }
    /* phoneAck only hides an event from the protocol view. Its retained V3
     * descriptor still owns the sequence until archiveAck completes, so it
     * must participate in allocation after any state-write/reboot window. */
    for (uint32_t i = 0; i < storage.v3_record_count; ++i) {
        if (storage.v3_records[i].event_seq >= next &&
            storage.v3_records[i].event_seq < UINT32_MAX) {
            next = storage.v3_records[i].event_seq + 1U;
        }
    }
    return next;
}

static bool port_commit_event(void *context, const focus_engine_frozen_t *frozen)
{
    (void)context;
    if (focus_storage_has_session_event(&storage, frozen->session_id)) return true;
    esp_err_t error = focus_storage_load_recovery(&storage, session_scratch,
                                                  checkpoint_scratch);
    if (error != ESP_OK || session_scratch->state != FOCUS_STORAGE_SESSION_FROZEN ||
        strcmp(session_scratch->session_id, frozen->session_id) != 0 ||
        strcmp(session_scratch->event_id, frozen->event_id) != 0) {
        return false;
    }
    uint32_t event_seq = next_available_event_seq();
    error = focus_storage_build_event_explicit(&storage, event_scratch,
                                               frozen->event_id, event_seq,
                                               session_scratch);
    if (error != ESP_OK) return false;
    return focus_storage_append_event_v3(&storage, event_scratch) == ESP_OK;
}

static bool port_persist_result(void *context, const focus_engine_frozen_t *frozen)
{
    (void)context;
    uint32_t event_seq = 0;
    if (!focus_storage_find_session_event_seq(&storage, frozen->session_id,
                                              &event_seq)) return false;
    focus_persist_state_t saved = saved_from_runtime();
    saved.ui_state = FOCUS_STATE_RESULT;
    saved.has_active_session = false;
    saved.active_session_id[0] = '\0';
    saved.last_persisted_effective_seconds = frozen->effective_seconds;
    saved.next_event_seq = event_seq == UINT32_MAX ? UINT32_MAX : event_seq + 1U;
    if (frozen->mode == FOCUS_ENGINE_LEGACY_FREE) {
        saved.mode = FOCUS_MODE_TIMED;
        saved.minutes = legal_minutes(saved.minutes);
        saved.planned_seconds = (uint32_t)saved.minutes * 60U;
    }
    esp_err_t error = focus_storage_save_state(&storage, &saved);
    if (error == ESP_OK) {
        runtime.ui_state = FOCUS_STATE_RESULT;
        runtime.mode = saved.mode;
        runtime.planned_seconds = saved.planned_seconds;
        runtime.effective_seconds = frozen->effective_seconds;
        runtime.remaining_seconds = runtime.planned_seconds > runtime.effective_seconds
            ? runtime.planned_seconds - runtime.effective_seconds : 0U;
        runtime.overtime_seconds = runtime.effective_seconds > runtime.planned_seconds
            ? runtime.effective_seconds - runtime.planned_seconds : 0U;
        runtime.last_persisted_effective_seconds = frozen->effective_seconds;
        runtime.next_event_seq = saved.next_event_seq;
        snprintf(runtime.end_reason, sizeof(runtime.end_reason), "%s", frozen->end_reason);
    }
    return error == ESP_OK;
}

static bool port_clear_active(void *context, const focus_engine_frozen_t *frozen)
{
    (void)context;
    /* A legacy event->state power cut can have no V3 session record at all.
     * Once RESULT is durable there is no active record left to clear; still
     * run the idempotent event cleanup so a previously pinned RETIRING record
     * can be reclaimed when its archive conditions are satisfied. */
    if (storage.session_record.state == FOCUS_STORAGE_SESSION_NONE ||
        storage.session_record.state == FOCUS_STORAGE_SESSION_CLEARED ||
        strcmp(storage.session_record.session_id, frozen->session_id) != 0) {
        esp_err_t cleanup_error = focus_storage_ack(&storage, 0U);
        if (cleanup_error == ESP_OK) runtime.pending_event_count = storage.event_count;
        return cleanup_error == ESP_OK;
    }
    esp_err_t error = focus_storage_clear_session(&storage, frozen->session_id);
    if (error == ESP_OK) runtime.pending_event_count = storage.event_count;
    return error == ESP_OK;
}

static const focus_engine_port_t engine_port = {
    .context = NULL,
    .new_id = port_new_id,
    .persist_active = port_persist_active,
    .persist_checkpoint = port_persist_checkpoint,
    .force_relay_off = port_force_relay_off,
    .persist_frozen = port_persist_frozen,
    .commit_event = port_commit_event,
    .persist_result = port_persist_result,
    .clear_active = port_clear_active,
};

static void seed_test_queue(void)
{
#if CONFIG_FOCUS_STAGE04_TEST_SEED
    if (runtime.task_count != 0U) return;
    focus_task_t tasks[2] = {
        {.occurrence_id="occ-001",.task_id="node-math",.title="复习高等数学",.list_name="学习",.ancestor_path="课程 / 高等数学",.priority=1,.completed=false,.task_revision=7,.completion_version=0,.scheduled_date="2026-09-18",.lock_required=true,.project_id="project-study",.companion_id="companion-yaya",.voyage_goal_id="goal-first",.planned_minutes=45},
        {.occurrence_id="occ-002",.task_id="node-iot",.title="完成物联网实验",.list_name="实验",.ancestor_path="课程 / 物联网",.priority=2,.completed=false,.task_revision=7,.completion_version=0,.scheduled_date="2026-09-18",.lock_required=true,.project_id="project-study",.companion_id="companion-yaya",.voyage_goal_id="goal-first",.planned_minutes=60},
    };
    memcpy(runtime.tasks, tasks, sizeof(tasks));
    runtime.task_count = 2U;
    if (focus_storage_save_queue(&storage, runtime.tasks, runtime.task_count) != ESP_OK) {
        focus_engine_set_storage_error(&engine, true);
        port_force_relay_off(NULL);
        say("测试队列写入失败");
    }
#endif
}

static esp_err_t persist_normalized_idle_state(void)
{
    focus_persist_state_t saved = storage.state;
    if (!focus_model_normalize_legacy_idle(&saved)) return ESP_OK;
    return focus_storage_save_state(&storage, &saved);
}

static esp_err_t import_legacy_active_if_needed(focus_storage_session_record_t *session,
                                                focus_storage_checkpoint_t *checkpoint)
{
    if (session->state == FOCUS_STORAGE_SESSION_FROZEN ||
        !storage.state.has_active_session ||
        (session->state == FOCUS_STORAGE_SESSION_ACTIVE &&
         focus_engine_active_is_published(session->session_id, true,
                                          storage.state.active_session_id))) {
        return ESP_OK;
    }
    int index = storage.state.selected_task;
    if (index < 0 || index >= (int)runtime.task_count) return ESP_ERR_NOT_FOUND;
    esp_err_t error = focus_storage_import_legacy_active(
        &storage, storage.state.active_session_id, storage.state.mode,
        storage.state.planned_seconds, storage.state.last_persisted_effective_seconds,
        runtime.tasks[index].occurrence_id);
    if (error != ESP_OK) return error;
    return focus_storage_load_recovery(&storage, session, checkpoint);
}

static esp_err_t recover_session(void)
{
    bool has_legacy_committed_result = false;
    char committed_event_id[FOCUS_ID_BYTES] = {0};
    char committed_end_reason[FOCUS_REASON_BYTES] = {0};
    uint32_t committed_planned_seconds = 0;
    uint32_t committed_effective_seconds = 0;
    esp_err_t error = focus_storage_load_recovery(&storage, session_scratch,
                                                  checkpoint_scratch);
    if (error != ESP_OK) return error;
    if (session_scratch->state != FOCUS_STORAGE_SESSION_FROZEN &&
        storage.state.has_active_session) {
        error = load_legacy_committed_result(storage.state.active_session_id,
                                             committed_event_id,
                                             &committed_planned_seconds,
                                             &committed_effective_seconds,
                                             committed_end_reason);
        if (error == ESP_OK) {
            if (storage.state.mode == FOCUS_MODE_TIMED &&
                committed_planned_seconds == 0U) {
                return ESP_ERR_INVALID_STATE;
            }
            has_legacy_committed_result = true;
        } else if (error != ESP_ERR_NOT_FOUND) {
            return error;
        }
    }
    if (!has_legacy_committed_result) {
        error = import_legacy_active_if_needed(session_scratch, checkpoint_scratch);
        if (error != ESP_OK) return error;
    }
    if (session_scratch->state == FOCUS_STORAGE_SESSION_ACTIVE &&
        !focus_engine_active_is_published(session_scratch->session_id,
                                          storage.state.has_active_session,
                                          storage.state.active_session_id)) {
        ESP_LOGW(TAG, "ignoring unpublished ACTIVE session %s",
                 session_scratch->session_id);
        return ESP_OK;
    }
    if (!has_legacy_committed_result &&
        session_scratch->state != FOCUS_STORAGE_SESSION_ACTIVE &&
        session_scratch->state != FOCUS_STORAGE_SESSION_FROZEN) return ESP_OK;

    focus_engine_restore_t restore;
    memset(&restore, 0, sizeof(restore));
    if (has_legacy_committed_result) {
        restore.has_frozen = true;
        snprintf(restore.frozen.session_id, sizeof(restore.frozen.session_id), "%s",
                 storage.state.active_session_id);
        snprintf(restore.frozen.event_id, sizeof(restore.frozen.event_id), "%s",
                 committed_event_id);
        restore.frozen.planned_seconds = committed_planned_seconds;
        restore.frozen.effective_seconds = committed_effective_seconds;
        restore.frozen.mode = engine_mode(storage.state.mode);
        restore.frozen.end_reason = committed_end_reason;
        restore.frozen_next_step = FOCUS_ENGINE_FINISH_PERSIST_RESULT;
    } else if (session_scratch->state == FOCUS_STORAGE_SESSION_FROZEN) {
        restore.has_frozen = true;
        snprintf(restore.frozen.session_id, sizeof(restore.frozen.session_id), "%s",
                 session_scratch->session_id);
        snprintf(restore.frozen.event_id, sizeof(restore.frozen.event_id), "%s",
                 session_scratch->event_id);
        restore.frozen.planned_seconds = session_scratch->planned_seconds;
        restore.frozen.effective_seconds = session_scratch->effective_seconds;
        restore.frozen.mode = engine_mode(session_scratch->mode);
        restore.frozen.end_reason = session_scratch->end_reason;
        restore.frozen_next_step = focus_storage_has_session_event(
            &storage, session_scratch->session_id)
            ? FOCUS_ENGINE_FINISH_PERSIST_RESULT : FOCUS_ENGINE_FINISH_COMMIT_EVENT;
    } else {
        restore.has_checkpoint = true;
        snprintf(restore.checkpoint_session_id, sizeof(restore.checkpoint_session_id), "%s",
                 session_scratch->session_id);
        restore.checkpoint_planned_seconds = session_scratch->planned_seconds;
        restore.checkpoint_mode = engine_mode(session_scratch->mode);
        if (checkpoint_scratch->valid &&
            strcmp(checkpoint_scratch->session_id, session_scratch->session_id) == 0) {
            restore.checkpoint_effective_seconds = checkpoint_scratch->effective_seconds;
        } else if (storage.state.has_active_session &&
                   strcmp(storage.state.active_session_id,
                          session_scratch->session_id) == 0) {
            restore.checkpoint_effective_seconds = storage.state.last_persisted_effective_seconds;
        }
    }
    if (!focus_engine_restore(&engine, &restore)) return ESP_FAIL;
    sync_engine_state(esp_timer_get_time());
    if (!focus_engine_retry_save(&engine)) {
        sync_engine_state(esp_timer_get_time());
        say("冻结结果等待重试，继电器已关闭");
        return ESP_OK;
    }
    if (engine.mode == FOCUS_ENGINE_LEGACY_FREE) {
        engine.mode = FOCUS_ENGINE_TIMED;
        engine.planned_seconds = (uint32_t)legal_minutes(storage.state.minutes) * 60U;
    }
    sync_engine_state(esp_timer_get_time());
    runtime.ui_state = FOCUS_STATE_RESULT;
    say("已恢复中断事务，未补算断电期间；结果等待 App 同步");
    return ESP_OK;
}

esp_err_t focus_runtime_init(void)
{
    ESP_LOGI(TAG, "INIT runtime_begin");
    runtime_ptr = heap_caps_calloc(1, sizeof(*runtime_ptr), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    storage_ptr = heap_caps_calloc(1, sizeof(*storage_ptr), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    event_scratch = heap_caps_calloc(1, sizeof(*event_scratch), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    session_scratch = heap_caps_calloc(1, sizeof(*session_scratch),
                                       MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    checkpoint_scratch = heap_caps_calloc(1, sizeof(*checkpoint_scratch),
                                          MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!runtime_ptr || !storage_ptr || !event_scratch || !session_scratch ||
        !checkpoint_scratch) return ESP_ERR_NO_MEM;
    lock_auto_close_init(&lock_auto_close);
    runtime.selected_task = -1;
    focus_engine_init(&engine, &engine_port);

    esp_err_t error = focus_storage_init(&storage);
    if (error != ESP_OK) return error;
    error = focus_completion_init(&storage);
    if (error != ESP_OK) return error;
    error = focus_storage_load_queue(&storage, runtime.tasks, FOCUS_MAX_TASKS,
                                     &runtime.task_count);
    if (error != ESP_OK) return error;
    error = persist_normalized_idle_state();
    if (error != ESP_OK) return error;
    public_from_saved();
    if (runtime.selected_task >= (int)runtime.task_count) {
        runtime.selected_task = -1;
        storage.state.selected_task = -1;
    }
    seed_test_queue();
    error = recover_session();
    if (error != ESP_OK) return error;
    sync_engine_state(esp_timer_get_time());
    if (!runtime.message[0]) {
        say(runtime.ui_state == FOCUS_STATE_RESULT
            ? "结果等待 App 同步" : "选择任务并调整时长");
    }
    ESP_LOGI(TAG, "INIT runtime_done phase=%s tasks=%u", focus_phase_name(runtime.phase),
             (unsigned)runtime.task_count);
    return ESP_OK;
}

const focus_runtime_state_t *focus_runtime_state(void) { return &runtime; }
focus_storage_t *focus_runtime_storage(void) { return &storage; }
void focus_runtime_refresh_events(void) { runtime.pending_event_count = storage.event_count; }
bool focus_runtime_can_apply_queue(void) { return focus_engine_can_apply_queue(&engine); }
bool focus_runtime_completion_client_capable(void) { return focus_completion_client_capable(); }
size_t focus_runtime_pending_completion_count(void) { return focus_completion_pending_count(); }

bool focus_runtime_task_display_completed(size_t index)
{
    return index < runtime.task_count &&
        focus_completion_display_completed(&runtime.tasks[index]);
}

focus_completion_overlay_t focus_runtime_task_completion_overlay(size_t index)
{
    return index < runtime.task_count ?
        focus_completion_overlay(runtime.tasks[index].occurrence_id) :
        FOCUS_COMPLETION_OVERLAY_NONE;
}

bool focus_runtime_can_complete_task(size_t index)
{
    bool phase_allows = engine.phase == FOCUS_ENGINE_READY ||
        engine.phase == FOCUS_ENGINE_RUNNING || engine.phase == FOCUS_ENGINE_OVERTIME;
    return phase_allows && index < runtime.task_count &&
        focus_completion_can_submit(&runtime.tasks[index]);
}

esp_err_t focus_runtime_complete_task(size_t index)
{
    if (index >= runtime.task_count) return ESP_ERR_INVALID_ARG;
    if (!focus_runtime_completion_client_capable()) {
        say("请连接支持任务完成的手机");
        return ESP_ERR_NOT_SUPPORTED;
    }
    if (!focus_runtime_can_complete_task(index)) {
        if (focus_completion_pending_count() >= FOCUS_COMPLETION_MAX_PENDING) {
            say("完成请求已满20条，请先同步");
            return ESP_ERR_NO_MEM;
        }
        say("当前任务暂不能再次提交完成");
        return ESP_ERR_INVALID_STATE;
    }
    char event_id[FOCUS_COMPLETION_ID_BYTES];
    esp_err_t error = focus_completion_submit(&runtime.tasks[index], event_id);
    if (error == ESP_OK) {
        say("任务完成请求已保存，等待手机同步");
    } else if (error == ESP_ERR_NO_MEM) {
        say("完成请求队列已满或存储不足，请先同步");
    } else if (error == ESP_ERR_NOT_SUPPORTED || error == ESP_ERR_INVALID_STATE) {
        say("当前任务暂不能再次提交完成");
    } else {
        latch_storage_error();
        say("完成请求保存失败，锁控输出已关闭");
    }
    return error;
}

esp_err_t focus_runtime_reload_queue(void)
{
    if (!focus_runtime_can_apply_queue()) return ESP_ERR_INVALID_STATE;
    esp_err_t error = focus_storage_load_queue(&storage, runtime.tasks, FOCUS_MAX_TASKS,
                                               &runtime.task_count);
    if (error != ESP_OK) {
        latch_storage_error();
        say("任务队列读取失败，锁控输出已关闭");
        return error;
    }
    runtime.selected_task = -1;
    focus_persist_state_t saved = saved_from_runtime();
    saved.selected_task = -1;
    return save_public_state(&saved);
}

esp_err_t focus_runtime_return_to_setup(void)
{
    if (engine.phase != FOCUS_ENGINE_READY) return ESP_ERR_INVALID_STATE;
    runtime.ui_state = FOCUS_STATE_SETUP;
    runtime.selected_task = -1;
    runtime.effective_seconds = 0U;
    runtime.remaining_seconds = runtime.planned_seconds;
    runtime.overtime_seconds = 0U;
    runtime.last_persisted_effective_seconds = 0U;
    runtime.end_requested = false;
    runtime.end_reason[0] = '\0';
    say("选择任务并调整时长");
    focus_persist_state_t saved = saved_from_runtime();
    return save_public_state(&saved);
}

esp_err_t focus_runtime_select_mode(focus_mode_t mode)
{
    if (engine.phase != FOCUS_ENGINE_READY || runtime.ui_state == FOCUS_STATE_RESULT) {
        return ESP_ERR_INVALID_STATE;
    }
    if (mode != FOCUS_MODE_TIMED) {
        say("新版仅支持定时专注");
        return ESP_ERR_NOT_SUPPORTED;
    }
    runtime.mode = FOCUS_MODE_TIMED;
    runtime.planned_seconds = (uint32_t)runtime.minutes * 60U;
    say("定时专注：可拖动圆盘设置 5～120 分钟");
    focus_persist_state_t saved = saved_from_runtime();
    return save_public_state(&saved);
}

esp_err_t focus_runtime_set_minutes(uint16_t minutes)
{
    if (engine.phase != FOCUS_ENGINE_READY || runtime.ui_state == FOCUS_STATE_RESULT) {
        return ESP_ERR_INVALID_STATE;
    }
    minutes = focus_model_snap_minutes(minutes);
    runtime.mode = FOCUS_MODE_TIMED;
    runtime.minutes = minutes;
    runtime.planned_seconds = (uint32_t)minutes * 60U;
    focus_persist_state_t saved = saved_from_runtime();
    return save_public_state(&saved);
}

esp_err_t focus_runtime_confirm_setup(void)
{
    if (engine.phase != FOCUS_ENGINE_READY || runtime.ui_state == FOCUS_STATE_RESULT) {
        return ESP_ERR_INVALID_STATE;
    }
    if (!runtime.task_count) {
        say("任务队列为空，等待 App 下发");
        return ESP_ERR_NOT_FOUND;
    }
    say("请选择一个任务开始专注");
    return ESP_OK;
}

esp_err_t focus_runtime_select_task(size_t index)
{
    if (engine.phase != FOCUS_ENGINE_READY || runtime.ui_state == FOCUS_STATE_RESULT ||
        index >= runtime.task_count) return ESP_ERR_INVALID_ARG;
    if (focus_runtime_task_display_completed(index)) return ESP_ERR_INVALID_STATE;
    runtime.selected_task = (int16_t)index;
    runtime.minutes = FOCUS_DEFAULT_MINUTES;
    runtime.mode = FOCUS_MODE_TIMED;
    runtime.planned_seconds = (uint32_t)runtime.minutes * 60U;
    say("任务已选中，可以开始专注");
    focus_persist_state_t saved = saved_from_runtime();
    return save_public_state(&saved);
}

esp_err_t focus_runtime_prepare_start(void)
{
    int index = selected_task_index();
    if (engine.phase != FOCUS_ENGINE_READY || runtime.ui_state == FOCUS_STATE_RESULT ||
        index < 0 || focus_runtime_task_display_completed((size_t)index)) {
        return ESP_ERR_INVALID_STATE;
    }
    if (runtime.pending_event_count >= FOCUS_MAX_PENDING_EVENTS) {
        say("已有20条待处理结果，请先同步或归档");
        return ESP_ERR_NO_MEM;
    }
    if (!focus_archive_can_start()) {
        focus_archive_state_t archive;
        focus_archive_get_state(&archive);
        const char *hint = focus_archive_user_hint(
            archive.last_status, archive.start_blocked,
            archive.retry_waiting,
            archive.study_unarchived + archive.completion_unarchived);
        say(hint ? hint : "待处理队列已满，请先同步并完成TF归档");
        return ESP_ERR_NO_MEM;
    }
    focus_storage_capacity_t capacity;
    esp_err_t error = focus_storage_preflight_start(&storage,
                                                    runtime.tasks[index].occurrence_id,
                                                    FOCUS_EVENT_JSON_BYTES,
                                                    &capacity);
    if (error != ESP_OK) {
        if (error == ESP_ERR_NO_MEM) {
            say("存储空间不足，无法安全开始；请先同步或归档");
        } else {
            latch_storage_error();
            say("存储检查失败，锁控输出已关闭");
        }
        return error;
    }
    int64_t now_us = esp_timer_get_time();
    if (!focus_engine_prepare_start(&engine, now_us, runtime.planned_seconds,
                                    FOCUS_ENGINE_TIMED)) {
        focus_storage_release_start_reservation(&storage);
        return ESP_ERR_INVALID_STATE;
    }
    runtime.ui_state = FOCUS_STATE_SETUP;
    sync_engine_state(now_us);
    say("准备中，点击圆心可取消");
    return ESP_OK;
}

esp_err_t focus_runtime_start(void) { return focus_runtime_prepare_start(); }

esp_err_t focus_runtime_cancel_countdown(void)
{
    int64_t now_us = esp_timer_get_time();
    if (engine.phase != FOCUS_ENGINE_COUNTDOWN) return ESP_ERR_INVALID_STATE;
    if (!focus_engine_cancel_countdown(&engine, now_us)) {
        sync_engine_state(now_us);
        if (engine.phase == FOCUS_ENGINE_COUNTDOWN && engine.storage_error) {
            say("开始记录失败，继电器已关闭；点击圆心重试");
        }
        return ESP_ERR_INVALID_STATE;
    }
    focus_storage_release_start_reservation(&storage);
    sync_engine_state(now_us);
    say("已取消准备，未计入学习时间");
    return ESP_OK;
}

esp_err_t focus_runtime_request_end(void)
{
    if (!focus_engine_request_end(&engine)) return ESP_ERR_INVALID_STATE;
    sync_engine_state(esp_timer_get_time());
    say("请再次确认结束本次专注");
    return ESP_OK;
}

esp_err_t focus_runtime_confirm_end(bool confirmed)
{
    int64_t now_us = esp_timer_get_time();
    bool ok = focus_engine_confirm_end(&engine, confirmed, now_us);
    sync_engine_state(now_us);
    if (!confirmed && ok) {
        say("继续本次专注");
        return ESP_OK;
    }
    if (!ok) {
        say("结果已冻结，保存失败；点击圆心重试");
        return ESP_FAIL;
    }
    runtime.ui_state = FOCUS_STATE_RESULT;
    if (engine.mode == FOCUS_ENGINE_LEGACY_FREE) {
        engine.mode = FOCUS_ENGINE_TIMED;
        engine.planned_seconds = (uint32_t)legal_minutes(storage.state.minutes) * 60U;
        runtime.mode = FOCUS_MODE_TIMED;
    }
    esp_err_t lock_error = open_lock_for_grace_period(esp_timer_get_time());
    if (lock_error != ESP_OK) {
        say("结果已保存，但盒锁打开失败");
        return lock_error;
    }
    say("本次结果已保存，等待 App 同步");
    return ESP_OK;
}

esp_err_t focus_runtime_retry_save(void)
{
    bool ok = focus_engine_retry_save(&engine);
    sync_engine_state(esp_timer_get_time());
    if (!ok) {
        say("结果已冻结，保存仍失败；请稍后重试");
        return ESP_FAIL;
    }
    if (engine.mode == FOCUS_ENGINE_LEGACY_FREE) {
        engine.mode = FOCUS_ENGINE_TIMED;
        engine.planned_seconds = (uint32_t)legal_minutes(storage.state.minutes) * 60U;
        runtime.mode = FOCUS_MODE_TIMED;
    }
    runtime.ui_state = FOCUS_STATE_RESULT;
    esp_err_t lock_error = open_lock_for_grace_period(esp_timer_get_time());
    if (lock_error != ESP_OK) {
        say("结果已保存，但盒锁打开失败");
        return lock_error;
    }
    say("本次结果已保存，等待 App 同步");
    return ESP_OK;
}

bool focus_runtime_can_control_relay(bool on)
{
    return focus_engine_can_control_relay(&engine, on);
}

esp_err_t focus_runtime_set_relay(bool on)
{
    if (!focus_runtime_can_control_relay(on)) {
        say("当前阶段无法控制锁控输出");
        return ESP_ERR_INVALID_STATE;
    }
    esp_err_t error = relay_set(on);
    if (error == ESP_OK) {
        cancel_lock_auto_close();
        runtime.relay_on = on;
        say(on ? "继电器已打开" : "继电器已关闭");
    } else {
        port_force_relay_off(NULL);
        say("继电器操作失败");
    }
    return error;
}

esp_err_t focus_runtime_test_return_to_setup(void)
{
#if CONFIG_FOCUS_STAGE04_TEST_SEED
    return focus_runtime_return_to_setup();
#else
    return ESP_ERR_NOT_SUPPORTED;
#endif
}

void focus_runtime_tick(int64_t monotonic_us)
{
    focus_engine_phase_t before = engine.phase;
    bool ok = focus_engine_tick(&engine, monotonic_us);
    if (ok && before == FOCUS_ENGINE_COUNTDOWN && engine.phase == FOCUS_ENGINE_RUNNING) {
        if (relay_is_on()) arm_lock_auto_close(monotonic_us);
        else cancel_lock_auto_close();
    }
    tick_lock_auto_close(monotonic_us);
    sync_engine_state(monotonic_us);
    if (!ok) {
        say(before == FOCUS_ENGINE_COUNTDOWN
            ? "开始记录失败，继电器已关闭"
            : "检查点保存失败，继电器已关闭");
        return;
    }
    if (before == FOCUS_ENGINE_COUNTDOWN && engine.phase == FOCUS_ENGINE_RUNNING) {
        say("专注进行中；有效时间按单调时钟计算");
    } else if (before == FOCUS_ENGINE_RUNNING && engine.phase == FOCUS_ENGINE_OVERTIME) {
        say("计划已到，继续专注");
    }
}
