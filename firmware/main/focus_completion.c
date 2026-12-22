#include "focus_completion.h"

#include "esp_heap_caps.h"
#include "nvs.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define FOCUS_COMPLETION_PARTITION "save"
#define FOCUS_COMPLETION_NAMESPACE "focus_cmp1"
#define FOCUS_COMPLETION_META_KEY "meta"

typedef struct {
    focus_completion_core_t core;
    focus_storage_t *storage;
    nvs_handle_t handle;
    uint32_t meta_generation;
    char boot_id[FOCUS_COMPLETION_ID_BYTES];
    bool ready;
} focus_completion_manager_t;

_Static_assert(sizeof(focus_completion_meta_state_t) <= 48U,
               "completion metadata update must stay on the small main-task stack");

static focus_completion_manager_t *manager;

static void record_key(uint8_t slot, char key[8])
{
    snprintf(key, 8U, "c%02u", (unsigned)slot);
}

static esp_err_t reserve_write(size_t bytes)
{
    focus_storage_capacity_t capacity;
    /* Account for the blob entry header and a possible first namespace entry. */
    return focus_storage_preflight_external_blob_write(manager->storage,
                                                       bytes + 64U, &capacity);
}

static esp_err_t persist_record(const focus_completion_record_t *record,
                                bool reclaim_write,
                                size_t completion_followup_writes)
{
    size_t encoded_size = focus_completion_record_encoded_size();
    uint8_t *encoded = heap_caps_malloc(encoded_size,
                                        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!encoded) return ESP_ERR_NO_MEM;
    size_t used = 0U;
    if (!focus_completion_record_encode(record, encoded, encoded_size, &used)) {
        heap_caps_free(encoded);
        return ESP_ERR_INVALID_STATE;
    }
    focus_storage_capacity_t capacity;
    esp_err_t error = reclaim_write ?
        focus_storage_preflight_reclaim_blob_write(
            manager->storage, used + 64U, completion_followup_writes,
            &capacity) : reserve_write(used);
    char key[8];
    record_key(record->slot, key);
    if (error == ESP_OK) error = nvs_set_blob(manager->handle, key, encoded, used);
    if (error == ESP_OK) error = nvs_commit(manager->handle);
    heap_caps_free(encoded);
    return error;
}

static esp_err_t persist_meta(const focus_completion_core_t *next)
{
    uint8_t encoded[FOCUS_COMPLETION_META_ENCODED_MAX];
    size_t used = 0U;
    uint32_t generation = manager->meta_generation + 1U;
    if (!generation || !focus_completion_meta_encode(next, generation, encoded,
                                                      sizeof(encoded), &used)) {
        return ESP_ERR_INVALID_STATE;
    }
    esp_err_t error = reserve_write(used);
    if (error == ESP_OK) {
        error = nvs_set_blob(manager->handle, FOCUS_COMPLETION_META_KEY,
                             encoded, used);
    }
    if (error == ESP_OK) error = nvs_commit(manager->handle);
    if (error == ESP_OK) manager->meta_generation = generation;
    return error;
}

static focus_completion_meta_state_t capture_meta(void)
{
    return (focus_completion_meta_state_t) {
        .overlay_epoch = manager->core.overlay_epoch,
        .authoritative_revision_valid =
            manager->core.authoritative_revision_valid,
        .authoritative_revision = manager->core.authoritative_revision,
        .pending_revision_valid = manager->core.pending_revision_valid,
        .pending_revision = manager->core.pending_revision,
    };
}

static void apply_meta(const focus_completion_meta_state_t *fields)
{
    manager->core.overlay_epoch = fields->overlay_epoch;
    manager->core.authoritative_revision_valid =
        fields->authoritative_revision_valid;
    manager->core.authoritative_revision = fields->authoritative_revision;
    manager->core.pending_revision_valid = fields->pending_revision_valid;
    manager->core.pending_revision = fields->pending_revision;
}

static bool meta_equal(const focus_completion_meta_state_t *left,
                       const focus_completion_meta_state_t *right)
{
    return left->overlay_epoch == right->overlay_epoch &&
        left->authoritative_revision_valid ==
            right->authoritative_revision_valid &&
        left->authoritative_revision == right->authoritative_revision &&
        left->pending_revision_valid == right->pending_revision_valid &&
        left->pending_revision == right->pending_revision;
}

static esp_err_t persist_meta_fields(const focus_completion_meta_state_t *next)
{
    focus_completion_meta_state_t prior = capture_meta();
    apply_meta(next);
    esp_err_t error = persist_meta(&manager->core);
    if (error != ESP_OK) apply_meta(&prior);
    return error;
}

static esp_err_t load_meta(focus_completion_manager_t *next)
{
    uint8_t encoded[FOCUS_COMPLETION_META_ENCODED_MAX];
    size_t size = sizeof(encoded);
    esp_err_t error = nvs_get_blob(next->handle, FOCUS_COMPLETION_META_KEY,
                                   encoded, &size);
    if (error == ESP_ERR_NVS_NOT_FOUND) return ESP_OK;
    if (error != ESP_OK) return error;
    uint32_t generation = 0U;
    uint32_t overlay_epoch = 0U;
    bool authoritative_valid = false;
    bool pending_valid = false;
    int64_t authoritative_revision = 0;
    int64_t pending_revision = 0;
    if (!focus_completion_meta_decode(encoded, size, &generation, &overlay_epoch,
                                      &authoritative_valid,
                                      &authoritative_revision, &pending_valid,
                                      &pending_revision)) {
        return ESP_ERR_INVALID_CRC;
    }
    next->meta_generation = generation;
    focus_completion_core_set_meta(&next->core, overlay_epoch,
                                   authoritative_valid, authoritative_revision,
                                   pending_valid, pending_revision);
    return ESP_OK;
}

static esp_err_t load_records(focus_completion_manager_t *next)
{
    size_t encoded_size = focus_completion_record_encoded_size();
    uint8_t *encoded = heap_caps_malloc(encoded_size,
                                        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!encoded) return ESP_ERR_NO_MEM;
    esp_err_t result = ESP_OK;
    bool any_record = false;
    for (uint8_t slot = 0U; slot < FOCUS_COMPLETION_MAX_RECORDS; ++slot) {
        char key[8];
        record_key(slot, key);
        size_t size = encoded_size;
        esp_err_t error = nvs_get_blob(next->handle, key, encoded, &size);
        if (error == ESP_ERR_NVS_NOT_FOUND) continue;
        if (error != ESP_OK) {
            result = error;
            break;
        }
        focus_completion_record_t record;
        if (!focus_completion_record_decode(encoded, size, slot, &record) ||
            record.overlay_epoch > next->core.overlay_epoch ||
            !focus_completion_core_import(&next->core, &record)) {
            result = ESP_ERR_INVALID_CRC;
            break;
        }
        any_record = true;
    }
    heap_caps_free(encoded);
    if (result == ESP_OK && any_record && next->meta_generation == 0U) {
        return ESP_ERR_INVALID_STATE;
    }
    if (result == ESP_OK && focus_completion_core_pending_count(&next->core) >
                                FOCUS_COMPLETION_MAX_PENDING) {
        return ESP_ERR_INVALID_STATE;
    }
    return result;
}

esp_err_t focus_completion_init(focus_storage_t *storage)
{
    if (!storage || !storage->ready || manager) return ESP_ERR_INVALID_STATE;
    focus_completion_manager_t *next = heap_caps_calloc(
        1U, sizeof(*next), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return ESP_ERR_NO_MEM;
    focus_completion_core_init(&next->core);
    next->storage = storage;
    esp_err_t error = nvs_open_from_partition(FOCUS_COMPLETION_PARTITION,
                                              FOCUS_COMPLETION_NAMESPACE,
                                              NVS_READWRITE, &next->handle);
    if (error == ESP_OK) error = load_meta(next);
    if (error == ESP_OK) error = load_records(next);
    if (error == ESP_OK) {
        snprintf(next->boot_id, sizeof(next->boot_id), "%s", storage->boot_id);
        if (!focus_completion_valid_uuid(next->boot_id)) error = ESP_FAIL;
    }
    if (error != ESP_OK) {
        if (next->handle) nvs_close(next->handle);
        heap_caps_free(next);
        return error;
    }
    next->ready = true;
    manager = next;
    return ESP_OK;
}

void focus_completion_connection_reset(void)
{
    if (manager) focus_completion_core_connection_reset(&manager->core);
}

void focus_completion_set_client_capability(bool enabled)
{
    if (manager) focus_completion_core_set_client_capability(&manager->core,
                                                              enabled);
}

bool focus_completion_client_capable(void)
{
    return manager && focus_completion_core_client_capable(&manager->core);
}

size_t focus_completion_pending_count(void)
{
    return manager ? focus_completion_core_pending_count(&manager->core) : 0U;
}

focus_completion_overlay_t focus_completion_overlay(const char *occurrence_id)
{
    return manager ? focus_completion_core_overlay(&manager->core, occurrence_id) :
        FOCUS_COMPLETION_OVERLAY_NONE;
}

bool focus_completion_display_completed(const focus_task_t *task)
{
    if (!task) return false;
    focus_completion_overlay_t overlay = focus_completion_overlay(
        task->occurrence_id);
    return task->completed || overlay == FOCUS_COMPLETION_OVERLAY_PENDING ||
        overlay == FOCUS_COMPLETION_OVERLAY_SYNCED;
}

bool focus_completion_can_submit(const focus_task_t *task)
{
    return manager && manager->ready && task && !task->completed &&
        focus_completion_client_capable() &&
        !focus_completion_core_occurrence_blocked(&manager->core,
                                                   task->occurrence_id) &&
        focus_completion_core_find_reusable_slot(&manager->core) >= 0;
}

esp_err_t focus_completion_submit(const focus_task_t *task,
                                  char event_id[FOCUS_COMPLETION_ID_BYTES])
{
    if (!manager || !manager->ready || !task) return ESP_ERR_INVALID_STATE;
    if (!focus_completion_client_capable()) return ESP_ERR_NOT_SUPPORTED;
    if (task->completed || focus_completion_core_occurrence_blocked(
            &manager->core, task->occurrence_id)) return ESP_ERR_INVALID_STATE;
    int slot = focus_completion_core_find_reusable_slot(&manager->core);
    if (slot < 0) return ESP_ERR_NO_MEM;

    focus_completion_record_t candidate;
    memset(&candidate, 0, sizeof(candidate));
    candidate.occupied = true;
    candidate.slot = (uint8_t)slot;
    const focus_completion_record_t *prior = &manager->core.records[slot];
    candidate.generation = prior->occupied ? prior->generation + 1U : 1U;
    if (!candidate.generation) return ESP_ERR_INVALID_STATE;
    candidate.order = manager->core.next_order;
    candidate.overlay_epoch = manager->core.overlay_epoch;
    candidate.state = FOCUS_COMPLETION_RECORD_PENDING;
    candidate.request.schema_version = FOCUS_COMPLETION_SCHEMA_VERSION;
    focus_storage_uuid(candidate.request.event_id,
                       sizeof(candidate.request.event_id));
    snprintf(candidate.request.device_id, sizeof(candidate.request.device_id),
             "%s", manager->storage->device_id);
    snprintf(candidate.request.world_id, sizeof(candidate.request.world_id),
             "%s", manager->storage->world_id);
    candidate.request.world_epoch = manager->storage->epoch;
    snprintf(candidate.request.task_id, sizeof(candidate.request.task_id), "%s",
             task->task_id);
    snprintf(candidate.request.occurrence_id,
             sizeof(candidate.request.occurrence_id), "%s", task->occurrence_id);
    candidate.request.task_revision = task->task_revision;
    candidate.request.completion_version = task->completion_version;
    candidate.request.clock_synced = focus_storage_now_utc_millis(
        &candidate.request.created_at_utc_millis);
    if (!candidate.request.clock_synced) {
        candidate.request.created_at_utc_millis = 0;
    }
    snprintf(candidate.request.boot_id, sizeof(candidate.request.boot_id), "%s",
             manager->boot_id);
    if (!focus_completion_request_valid(&candidate.request)) {
        return ESP_ERR_INVALID_ARG;
    }
    esp_err_t error = persist_record(&candidate, false, 0U);
    if (error != ESP_OK) return error;
    if (!focus_completion_core_insert(&manager->core, &candidate)) {
        return ESP_ERR_INVALID_STATE;
    }
    if (event_id) {
        snprintf(event_id, FOCUS_COMPLETION_ID_BYTES, "%s",
                 candidate.request.event_id);
    }
    return ESP_OK;
}

size_t focus_completion_list_pending(const focus_completion_request_t **items,
                                     size_t capacity)
{
    if (!manager || (!items && capacity)) return 0U;
    uint8_t slots[FOCUS_COMPLETION_MAX_RECORDS];
    size_t total = focus_completion_core_pending_slots(&manager->core, slots,
                                                       sizeof(slots));
    size_t copied = total < capacity ? total : capacity;
    for (size_t index = 0; index < copied; ++index) {
        items[index] = &manager->core.records[slots[index]].request;
    }
    return total;
}

bool focus_completion_mark_served(const char *event_id)
{
    return manager && focus_completion_core_mark_served(&manager->core, event_id);
}

esp_err_t focus_completion_ack(const focus_completion_receipt_t *receipts,
                               size_t count,
                               focus_completion_ack_issue_t *issue)
{
    if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_NONE;
    if (!manager || !receipts || count == 0U || count > 10U) {
        if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_INVALID;
        return ESP_ERR_INVALID_ARG;
    }
    uint8_t slots[10];
    focus_completion_ack_check_t checks[10];
    for (size_t index = 0; index < count; ++index) {
        if (!focus_completion_valid_uuid(receipts[index].event_id) ||
            !memchr(receipts[index].message, '\0',
                    sizeof(receipts[index].message))) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_INVALID;
            return ESP_ERR_INVALID_ARG;
        }
        for (size_t prior = 0; prior < index; ++prior) {
            if (strcmp(receipts[index].event_id, receipts[prior].event_id) == 0) {
                if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_INVALID;
                return ESP_ERR_INVALID_ARG;
            }
        }
        checks[index] = focus_completion_core_check_ack(
            &manager->core, receipts[index].event_id, receipts[index].status,
            receipts[index].message, &slots[index]);
        if (checks[index] == FOCUS_COMPLETION_ACK_INVALID) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_INVALID;
            return ESP_ERR_INVALID_ARG;
        }
        if (checks[index] == FOCUS_COMPLETION_ACK_NOT_SERVED) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_NOT_SERVED;
            return ESP_ERR_INVALID_STATE;
        }
        if (checks[index] == FOCUS_COMPLETION_ACK_CONFLICT) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_CONFLICT;
            return ESP_ERR_INVALID_STATE;
        }
    }
    /* Each durable record is independently replayable.  If a later write
     * fails, no ACK response is emitted and the identical retry resumes from
     * the first still-pending record. */
    for (size_t index = 0; index < count; ++index) {
        if (checks[index] == FOCUS_COMPLETION_ACK_REPLAY) continue;
        focus_completion_record_t candidate = manager->core.records[slots[index]];
        candidate.state = FOCUS_COMPLETION_RECORD_ACKED;
        candidate.archive_acked = false;
        candidate.receipt_status = receipts[index].status;
        candidate.overlay_epoch = manager->core.overlay_epoch;
        candidate.generation++;
        if (!candidate.generation) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_STORAGE;
            return ESP_ERR_INVALID_STATE;
        }
        snprintf(candidate.receipt_message, sizeof(candidate.receipt_message),
                 "%s", receipts[index].message);
        esp_err_t error = persist_record(&candidate, true, 1U);
        if (error != ESP_OK) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_STORAGE;
            return error;
        }
        if (!focus_completion_core_apply_ack(
                &manager->core, slots[index], receipts[index].status,
                receipts[index].message, candidate.generation)) {
            if (issue) *issue = FOCUS_COMPLETION_ACK_ISSUE_STORAGE;
            return ESP_ERR_INVALID_STATE;
        }
    }
    return ESP_OK;
}

size_t focus_completion_unarchived_count(void)
{
    if (!manager) return 0U;
    size_t count = 0U;
    for (size_t index = 0U; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        const focus_completion_record_t *record = &manager->core.records[index];
        if (record->occupied && record->state == FOCUS_COMPLETION_RECORD_ACKED &&
            !record->archive_acked) ++count;
    }
    return count;
}

esp_err_t focus_completion_load_unarchived(focus_completion_record_t *record)
{
    if (!manager || !record) return ESP_ERR_INVALID_ARG;
    const focus_completion_record_t *oldest = NULL;
    for (size_t index = 0U; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        const focus_completion_record_t *candidate = &manager->core.records[index];
        if (!candidate->occupied ||
            candidate->state != FOCUS_COMPLETION_RECORD_ACKED ||
            candidate->archive_acked) continue;
        if (!oldest || candidate->order < oldest->order) oldest = candidate;
    }
    if (!oldest) return ESP_ERR_NOT_FOUND;
    *record = *oldest;
    return ESP_OK;
}

esp_err_t focus_completion_mark_archive_ack(const char *event_id,
                                            uint32_t expected_generation)
{
    if (!manager || !event_id || !event_id[0] || !expected_generation) {
        return ESP_ERR_INVALID_ARG;
    }
    focus_completion_record_t *current =
        focus_completion_core_find_event_mutable(&manager->core, event_id);
    if (!current || current->state != FOCUS_COMPLETION_RECORD_ACKED) {
        return ESP_ERR_NOT_FOUND;
    }
    if (current->archive_acked) return ESP_OK;
    if (current->generation != expected_generation) return ESP_ERR_INVALID_STATE;
    focus_completion_record_t candidate = *current;
    candidate.archive_acked = true;
    candidate.generation++;
    if (!candidate.generation) return ESP_ERR_INVALID_STATE;
    esp_err_t error = persist_record(&candidate, true, 0U);
    if (error != ESP_OK) return error;
    return focus_completion_core_mark_archive_ack(
               &manager->core, event_id, candidate.generation) ? ESP_OK :
        ESP_ERR_INVALID_STATE;
}

esp_err_t focus_completion_prepare_authoritative_queue(int64_t task_revision)
{
    if (!manager) return ESP_ERR_INVALID_ARG;
    if (manager->core.pending_revision_valid &&
        manager->core.pending_revision == task_revision) return ESP_OK;
    focus_completion_meta_state_t next = capture_meta();
    if (!focus_completion_meta_prepare(&next, task_revision)) {
        return ESP_ERR_INVALID_STATE;
    }
    return persist_meta_fields(&next);
}

esp_err_t focus_completion_commit_authoritative_queue(int64_t task_revision)
{
    if (!manager) return ESP_ERR_INVALID_ARG;
    if (manager->core.authoritative_revision_valid &&
        manager->core.authoritative_revision == task_revision &&
        !manager->core.pending_revision_valid) return ESP_OK;
    focus_completion_meta_state_t next = capture_meta();
    if (!focus_completion_meta_commit(&next, task_revision)) {
        return ESP_ERR_INVALID_STATE;
    }
    return persist_meta_fields(&next);
}

esp_err_t focus_completion_reconcile_authoritative_queue(bool has_queue,
                                                         int64_t task_revision)
{
    if (!manager) return ESP_ERR_INVALID_ARG;
    focus_completion_meta_state_t before = capture_meta();
    focus_completion_meta_state_t next = before;
    if (!focus_completion_meta_reconcile(&next, has_queue, task_revision)) {
        return ESP_ERR_INVALID_STATE;
    }
    if (meta_equal(&before, &next) &&
        manager->meta_generation != 0U) return ESP_OK;
    return persist_meta_fields(&next);
}
