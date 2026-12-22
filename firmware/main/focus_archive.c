#include "focus_archive.h"

#include "board_sd.h"
#include "focus_completion.h"

#include "cJSON.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"

#include <dirent.h>
#include <errno.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define FOCUS_ARCHIVE_QUEUE_LENGTH 2U
#define FOCUS_ARCHIVE_RETRY_US INT64_C(30000000)
#define FOCUS_ARCHIVE_WORKER_STACK 8192U
#define FOCUS_ARCHIVE_WORKER_PRIORITY 3U

typedef enum {
    ARCHIVE_ACK_STUDY = 1,
    ARCHIVE_ACK_COMPLETION = 2,
    ARCHIVE_ACK_DAILY_REBUILD = 3,
} archive_ack_kind_t;

typedef struct {
    archive_ack_kind_t ack_kind;
    char ack_id[FOCUS_ARCHIVE_ID_BYTES];
    uint32_t completion_generation;
    uint8_t study_source_sha256[32];
    focus_archive_item_t item;
    focus_archive_write_result_t result;
    focus_archive_status_t daily_status;
    uint8_t content[];
} focus_archive_job_t;

typedef struct {
    focus_storage_t *storage;
    QueueHandle_t request_queue;
    QueueHandle_t result_queue;
    TaskHandle_t worker_task;
    focus_archive_job_t *inflight;
    focus_archive_job_t *pending_ack;
    int64_t retry_after_us;
    bool daily_retry_needed;
    focus_archive_state_t public_state;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    focus_archive_test_counters_t test_counters;
#endif
} focus_archive_manager_t;

static focus_archive_manager_t *manager;

#if CONFIG_FOCUS_PROTOCOL_TEST_UART

static void increment_monotonic(uint32_t *value)
{
    if (*value != UINT32_MAX) ++*value;
}

static bool archive_result_succeeded(focus_archive_status_t status)
{
    return status == FOCUS_ARCHIVE_OK ||
           status == FOCUS_ARCHIVE_ALREADY_PRESENT;
}

static void count_worker_result(const focus_archive_job_t *completed)
{
    focus_archive_test_counters_t *counters = &manager->test_counters;
    bool result_ok = archive_result_succeeded(completed->result.status);
    if (completed->ack_kind == ARCHIVE_ACK_DAILY_REBUILD) {
        if (result_ok) {
            increment_monotonic(&counters->daily_rebuild_successes);
        } else {
            increment_monotonic(&counters->daily_rebuild_failures);
            increment_monotonic(&counters->tf_errors);
        }
        return;
    }

    if (!result_ok) {
        /* This includes mount and primary record-write failures. A daily
         * rebuild was not attempted, so account for exactly one TF error. */
        increment_monotonic(&counters->record_write_failures);
        increment_monotonic(&counters->tf_errors);
        return;
    }

    if (completed->result.status == FOCUS_ARCHIVE_OK) {
        /* Only OK proves that this worker invocation performed and verified
         * a new record write. ALREADY_PRESENT remains a durable success, but
         * cannot satisfy the acceptance workload's real-write delta. */
        increment_monotonic(&counters->record_write_successes);
    } else {
        increment_monotonic(&counters->record_already_present);
    }
    if (archive_result_succeeded(completed->daily_status)) {
        increment_monotonic(&counters->daily_rebuild_successes);
    } else {
        /* The primary record is durable even when its derived daily cache
         * rebuild fails; expose both facts without collapsing either event. */
        increment_monotonic(&counters->daily_rebuild_failures);
        increment_monotonic(&counters->tf_errors);
    }
}

#endif

static const cJSON *json_get(const cJSON *object, const char *key)
{
    return cJSON_GetObjectItemCaseSensitive(object, key);
}

static const char *json_string(const cJSON *object, const char *key)
{
    const cJSON *value = json_get(object, key);
    return cJSON_IsString(value) ? value->valuestring : NULL;
}

static bool local_date_from_utc(int64_t utc_millis,
                                char date[FOCUS_ARCHIVE_DATE_BYTES])
{
    if (utc_millis <= 0) return false;
    time_t stamp = (time_t)(utc_millis / 1000 + INT64_C(28800));
    struct tm local;
    if (!gmtime_r(&stamp, &local)) return false;
    return strftime(date, FOCUS_ARCHIVE_DATE_BYTES, "%Y-%m-%d", &local) == 10U;
}

static const char *completion_status_name(
    focus_completion_receipt_status_t status)
{
    return focus_completion_receipt_status_name(status);
}

static focus_archive_job_t *allocate_job(size_t content_bytes)
{
    if (!content_bytes || content_bytes > FOCUS_EVENT_JSON_BYTES + 4096U) {
        return NULL;
    }
    focus_archive_job_t *job = heap_caps_calloc(
        1U, sizeof(*job) + content_bytes + 1U,
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!job) return NULL;
    job->item.content = job->content;
    job->item.content_bytes = content_bytes;
    return job;
}

static focus_archive_job_t *make_daily_job(void)
{
    focus_archive_job_t *job = heap_caps_calloc(
        1U, sizeof(*job), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (job) job->ack_kind = ARCHIVE_ACK_DAILY_REBUILD;
    return job;
}

static char *print_archive_envelope(cJSON *manifest, cJSON *record)
{
    cJSON *root = cJSON_CreateObject();
    if (!root) {
        cJSON_Delete(manifest);
        cJSON_Delete(record);
        return NULL;
    }
    cJSON_AddItemToObject(root, "archiveManifest", manifest);
    cJSON_AddItemToObject(root, "record", record);
    char *encoded = cJSON_PrintUnformatted(root);
    cJSON_Delete(root);
    return encoded;
}

static cJSON *archive_manifest(const char *kind,
                               const char *record_id,
                               const uint8_t source_sha256[32],
                               const char *boot_id,
                               focus_archive_boot_source_t boot_source,
                               const char *local_date)
{
    char source_hex[65];
    focus_archive_sha256_hex(source_sha256, source_hex);
    cJSON *manifest = cJSON_CreateObject();
    if (!manifest) return NULL;
    cJSON_AddNumberToObject(manifest, "schemaVersion", 1);
    cJSON_AddStringToObject(manifest, "kind", kind);
    cJSON_AddStringToObject(manifest, "recordId", record_id);
    cJSON_AddStringToObject(manifest, "sourceSha256", source_hex);
    cJSON_AddStringToObject(manifest, "bootId", boot_id);
    cJSON_AddStringToObject(manifest, "bootIdSource",
        boot_source == FOCUS_ARCHIVE_BOOT_MIGRATED_EVENT_ID ?
            "MIGRATED_EVENT_ID" : "ACTUAL_BOOT");
    if (local_date && local_date[0]) {
        cJSON_AddStringToObject(manifest, "localDate", local_date);
    } else {
        cJSON_AddNullToObject(manifest, "localDate");
    }
    return manifest;
}

static bool study_identity(const cJSON *event,
                           const focus_storage_archive_event_t *snapshot,
                           char event_id[FOCUS_ARCHIVE_ID_BYTES],
                           char boot_id[FOCUS_ARCHIVE_ID_BYTES],
                           focus_archive_boot_source_t *boot_source,
                           char local_date[FOCUS_ARCHIVE_DATE_BYTES])
{
    const char *id = json_string(event, "eventId");
    const char *clock = json_string(event, "clockQuality");
    if (!id || !id[0] || !clock || !boot_source) return false;
    snprintf(event_id, FOCUS_ARCHIVE_ID_BYTES, "%s", id);
    const char *stored_boot = json_string(event, "bootId");
    const char *stored_source = json_string(event, "bootIdSource");
    if (stored_boot && stored_boot[0] && stored_source &&
        strcmp(stored_source, "ACTUAL_BOOT") == 0) {
        snprintf(boot_id, FOCUS_ARCHIVE_ID_BYTES, "%s", stored_boot);
        *boot_source = FOCUS_ARCHIVE_BOOT_ACTUAL;
    } else if (stored_boot && stored_boot[0] && stored_source &&
               strcmp(stored_source, "MIGRATED_EVENT_ID") == 0) {
        char derived_boot[FOCUS_ARCHIVE_ID_BYTES];
        if (!focus_archive_derive_migration_boot_id(id, derived_boot) ||
            strcmp(stored_boot, derived_boot) != 0) return false;
        snprintf(boot_id, FOCUS_ARCHIVE_ID_BYTES, "%s", derived_boot);
        *boot_source = FOCUS_ARCHIVE_BOOT_MIGRATED_EVENT_ID;
    } else {
        if (!focus_archive_derive_migration_boot_id(id, boot_id)) return false;
        *boot_source = FOCUS_ARCHIVE_BOOT_MIGRATED_EVENT_ID;
    }
    memset(local_date, 0, FOCUS_ARCHIVE_DATE_BYTES);
    if (strcmp(clock, "SYNCED") != 0) return strcmp(clock, "UNKNOWN") == 0;
    const cJSON *payload = json_get(event, "payload");
    const cJSON *session = json_get(payload, "session");
    const cJSON *segments = json_get(session, "segments");
    const cJSON *first = cJSON_IsArray(segments) ?
        cJSON_GetArrayItem(segments, 0) : NULL;
    const char *date = json_string(first, "localDate");
    if (!date || strlen(date) != 10U) return false;
    memcpy(local_date, date, 11U);
    (void)snapshot;
    return true;
}

static focus_archive_job_t *make_study_job(void)
{
    focus_storage_archive_event_t *snapshot = heap_caps_calloc(
        1U, sizeof(*snapshot), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!snapshot) return NULL;
    esp_err_t error = focus_storage_load_unarchived_event(manager->storage,
                                                          snapshot);
    if (error != ESP_OK) {
        heap_caps_free(snapshot);
        return NULL;
    }
    cJSON *event = cJSON_ParseWithLength(snapshot->event.json,
                                         strlen(snapshot->event.json));
    char event_id[FOCUS_ARCHIVE_ID_BYTES] = {0};
    char boot_id[FOCUS_ARCHIVE_ID_BYTES] = {0};
    char local_date[FOCUS_ARCHIVE_DATE_BYTES] = {0};
    focus_archive_boot_source_t boot_source = FOCUS_ARCHIVE_BOOT_ACTUAL;
    if (!cJSON_IsObject(event) || !study_identity(
            event, snapshot, event_id, boot_id, &boot_source, local_date)) {
        cJSON_Delete(event);
        heap_caps_free(snapshot);
        return NULL;
    }
    char *canonical_record = cJSON_PrintUnformatted(event);
    if (!canonical_record) {
        cJSON_Delete(event);
        heap_caps_free(snapshot);
        return NULL;
    }
    uint8_t manifest_source_sha256[32];
    focus_archive_sha256(canonical_record, strlen(canonical_record),
                         manifest_source_sha256);
    cJSON_free(canonical_record);
    cJSON *manifest = archive_manifest("FOCUS_SESSION_COMMITTED",
        snapshot->event.session_id, manifest_source_sha256, boot_id,
        boot_source, local_date);
    char *encoded = manifest ? print_archive_envelope(manifest, event) : NULL;
    if (!encoded) {
        if (!manifest) cJSON_Delete(event);
        heap_caps_free(snapshot);
        return NULL;
    }
    size_t bytes = strlen(encoded);
    focus_archive_job_t *job = allocate_job(bytes);
    if (job) {
        job->ack_kind = ARCHIVE_ACK_STUDY;
        snprintf(job->ack_id, sizeof(job->ack_id), "%s", event_id);
        memcpy(job->study_source_sha256, snapshot->content_sha256,
               sizeof(job->study_source_sha256));
        job->item.kind = FOCUS_ARCHIVE_KIND_STUDY;
        snprintf(job->item.record_id, sizeof(job->item.record_id), "%s",
                 snapshot->event.session_id);
        snprintf(job->item.local_date, sizeof(job->item.local_date), "%s",
                 local_date);
        snprintf(job->item.boot_id, sizeof(job->item.boot_id), "%s", boot_id);
        job->item.boot_id_source = boot_source;
        memcpy(job->content, encoded, bytes + 1U);
        focus_archive_sha256(job->content, bytes, job->item.content_sha256);
    }
    heap_caps_free(encoded);
    heap_caps_free(snapshot);
    return job;
}

static cJSON *completion_record_json(const focus_completion_record_t *record)
{
    cJSON *root = cJSON_CreateObject();
    cJSON *request = root ? cJSON_AddObjectToObject(root, "request") : NULL;
    cJSON *receipt = root ? cJSON_AddObjectToObject(root, "receipt") : NULL;
    if (!root || !request || !receipt) { cJSON_Delete(root); return NULL; }
    cJSON_AddNumberToObject(request, "schemaVersion", record->request.schema_version);
    cJSON_AddStringToObject(request, "eventId", record->request.event_id);
    cJSON_AddStringToObject(request, "deviceId", record->request.device_id);
    cJSON_AddStringToObject(request, "worldId", record->request.world_id);
    cJSON_AddNumberToObject(request, "worldEpoch", record->request.world_epoch);
    cJSON_AddStringToObject(request, "taskId", record->request.task_id);
    cJSON_AddStringToObject(request, "occurrenceId", record->request.occurrence_id);
    cJSON_AddNumberToObject(request, "taskRevision",
                            (double)record->request.task_revision);
    cJSON_AddNumberToObject(request, "completionVersion",
                            (double)record->request.completion_version);
    if (record->request.clock_synced) {
        cJSON_AddNumberToObject(request, "createdAtUtc",
                                (double)record->request.created_at_utc_millis);
    } else {
        cJSON_AddNullToObject(request, "createdAtUtc");
    }
    cJSON_AddStringToObject(request, "clockQuality",
                            record->request.clock_synced ? "SYNCED" : "UNKNOWN");
    cJSON_AddStringToObject(request, "bootId", record->request.boot_id);
    cJSON_AddStringToObject(receipt, "status",
                            completion_status_name(record->receipt_status));
    cJSON_AddStringToObject(receipt, "message", record->receipt_message);
    return root;
}

static focus_archive_job_t *make_completion_job(void)
{
    focus_completion_record_t record;
    esp_err_t error = focus_completion_load_unarchived(&record);
    if (error != ESP_OK) return NULL;
    cJSON *completion = completion_record_json(&record);
    char *source = completion ? cJSON_PrintUnformatted(completion) : NULL;
    if (!source) { cJSON_Delete(completion); return NULL; }
    uint8_t source_sha[32];
    focus_archive_sha256(source, strlen(source), source_sha);
    heap_caps_free(source);
    char local_date[FOCUS_ARCHIVE_DATE_BYTES] = {0};
    if (record.request.clock_synced && !local_date_from_utc(
            record.request.created_at_utc_millis, local_date)) {
        cJSON_Delete(completion);
        return NULL;
    }
    cJSON *manifest = archive_manifest("TASK_COMPLETION_RECEIPT",
        record.request.event_id, source_sha, record.request.boot_id,
        FOCUS_ARCHIVE_BOOT_ACTUAL, local_date);
    char *encoded = manifest ? print_archive_envelope(manifest, completion) : NULL;
    if (!encoded) {
        if (!manifest) cJSON_Delete(completion);
        return NULL;
    }
    size_t bytes = strlen(encoded);
    focus_archive_job_t *job = allocate_job(bytes);
    if (job) {
        job->ack_kind = ARCHIVE_ACK_COMPLETION;
        snprintf(job->ack_id, sizeof(job->ack_id), "%s",
                 record.request.event_id);
        job->completion_generation = record.generation;
        job->item.kind = FOCUS_ARCHIVE_KIND_COMPLETION;
        snprintf(job->item.record_id, sizeof(job->item.record_id), "%s",
                 record.request.event_id);
        snprintf(job->item.local_date, sizeof(job->item.local_date), "%s",
                 local_date);
        snprintf(job->item.boot_id, sizeof(job->item.boot_id), "%s",
                 record.request.boot_id);
        job->item.boot_id_source = FOCUS_ARCHIVE_BOOT_ACTUAL;
        memcpy(job->content, encoded, bytes + 1U);
        focus_archive_sha256(job->content, bytes, job->item.content_sha256);
    }
    heap_caps_free(encoded);
    return job;
}

static void recover_daily_backups(void)
{
    char directory[FOCUS_ARCHIVE_PATH_BYTES];
    snprintf(directory, sizeof(directory), "%s/StudyPal/daily",
             BOARD_SD_MOUNT_POINT);
    DIR *dir = opendir(directory);
    if (!dir) return;
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        if (!focus_archive_daily_backup_name_valid(entry->d_name)) continue;
        char path[FOCUS_ARCHIVE_PATH_BYTES];
        int written = snprintf(path, sizeof(path), "%s/%s", directory,
                               entry->d_name);
        if (written < 0 || (size_t)written >= sizeof(path)) continue;
        struct stat info;
        if (stat(path, &info) != 0) continue;
        if (S_ISDIR(info.st_mode)) continue;
        size_t bytes = strlen(path);
        char final_path[FOCUS_ARCHIVE_PATH_BYTES];
        if (bytes >= 4U && bytes - 4U < sizeof(final_path)) {
            memcpy(final_path, path, bytes - 4U);
            final_path[bytes - 4U] = '\0';
            if (access(final_path, F_OK) == 0) (void)remove(path);
            else (void)rename(path, final_path);
        }
    }
    closedir(dir);
}

static bool add_study_fact(focus_archive_study_fact_t **facts,
                           size_t *count,
                           const char *date,
                           uint32_t seconds)
{
    if (*count == SIZE_MAX / sizeof(**facts)) return false;
    focus_archive_study_fact_t *next = heap_caps_realloc(
        *facts, (*count + 1U) * sizeof(**facts),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return false;
    *facts = next;
    memset(&next[*count], 0, sizeof(next[*count]));
    snprintf(next[*count].local_date, sizeof(next[*count].local_date), "%s",
             date ? date : "");
    next[*count].effective_seconds = seconds;
    ++*count;
    return true;
}

static bool add_completion_fact(focus_archive_completion_fact_t **facts,
                                size_t *count,
                                const char *date,
                                const char *occurrence,
                                const char *event_id,
                                bool clock_synced,
                                int64_t created_at_utc_millis,
                                const char *status)
{
    if (*count == SIZE_MAX / sizeof(**facts)) return false;
    focus_archive_completion_status_t parsed = FOCUS_ARCHIVE_COMPLETION_NONE;
    if (!strcmp(status, "APPLIED")) parsed = FOCUS_ARCHIVE_COMPLETION_APPLIED;
    else if (!strcmp(status, "ALREADY_COMPLETED")) {
        parsed = FOCUS_ARCHIVE_COMPLETION_ALREADY_COMPLETED;
    } else if (!strcmp(status, "CONFLICT")) {
        parsed = FOCUS_ARCHIVE_COMPLETION_CONFLICT;
    } else if (!strcmp(status, "DELETED")) {
        parsed = FOCUS_ARCHIVE_COMPLETION_DELETED;
    }
    if (parsed == FOCUS_ARCHIVE_COMPLETION_NONE) return false;
    focus_archive_completion_fact_t *next = heap_caps_realloc(
        *facts, (*count + 1U) * sizeof(**facts),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return false;
    *facts = next;
    memset(&next[*count], 0, sizeof(next[*count]));
    snprintf(next[*count].local_date, sizeof(next[*count].local_date), "%s",
             date ? date : "");
    snprintf(next[*count].occurrence_id,
             sizeof(next[*count].occurrence_id), "%s", occurrence);
    snprintf(next[*count].event_id, sizeof(next[*count].event_id), "%s",
             event_id);
    next[*count].clock_synced = clock_synced;
    next[*count].created_at_utc_millis = created_at_utc_millis;
    next[*count].status = parsed;
    ++*count;
    return true;
}

typedef struct {
    focus_archive_study_fact_t **study;
    size_t *study_count;
    focus_archive_completion_fact_t **completion;
    size_t *completion_count;
} archive_fact_sink_t;

static bool consume_study_fact(void *context,
                               const focus_archive_study_fact_t *fact)
{
    archive_fact_sink_t *sink = context;
    return add_study_fact(sink->study, sink->study_count, fact->local_date,
                          fact->effective_seconds);
}

static bool consume_completion_fact(
    void *context,
    const focus_archive_completion_fact_t *fact)
{
    archive_fact_sink_t *sink = context;
    const char *status = NULL;
    switch (fact->status) {
        case FOCUS_ARCHIVE_COMPLETION_APPLIED: status = "APPLIED"; break;
        case FOCUS_ARCHIVE_COMPLETION_ALREADY_COMPLETED:
            status = "ALREADY_COMPLETED";
            break;
        case FOCUS_ARCHIVE_COMPLETION_CONFLICT: status = "CONFLICT"; break;
        case FOCUS_ARCHIVE_COMPLETION_DELETED: status = "DELETED"; break;
        default: return false;
    }
    return add_completion_fact(
        sink->completion, sink->completion_count, fact->local_date,
        fact->occurrence_id, fact->event_id, fact->clock_synced,
        fact->created_at_utc_millis, status);
}

static focus_archive_status_t rebuild_daily(void)
{
    focus_archive_study_fact_t *study = NULL;
    focus_archive_completion_fact_t *completion = NULL;
    size_t study_count = 0U, completion_count = 0U;
    archive_fact_sink_t sink = {
        .study = &study,
        .study_count = &study_count,
        .completion = &completion,
        .completion_count = &completion_count,
    };
    const focus_archive_scan_consumer_t consumer = {
        .study = consume_study_fact,
        .completion = consume_completion_fact,
    };
    focus_archive_status_t scan_status = focus_archive_scan_records(
        BOARD_SD_MOUNT_POINT, &consumer, &sink);
    if (scan_status != FOCUS_ARCHIVE_OK) {
        heap_caps_free(study);
        heap_caps_free(completion);
        return scan_status;
    }
    if (study_count > SIZE_MAX - completion_count) {
        heap_caps_free(study);
        heap_caps_free(completion);
        return FOCUS_ARCHIVE_IO_ERROR;
    }
    size_t row_capacity = study_count + completion_count;
    if (row_capacity == 0U) row_capacity = 1U;
    if (row_capacity > SIZE_MAX / sizeof(focus_archive_daily_row_t)) {
        heap_caps_free(study);
        heap_caps_free(completion);
        return FOCUS_ARCHIVE_IO_ERROR;
    }
    focus_archive_daily_row_t *rows = heap_caps_calloc(
        row_capacity, sizeof(*rows),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!rows) {
        heap_caps_free(study);
        heap_caps_free(completion);
        return FOCUS_ARCHIVE_IO_ERROR;
    }
    size_t row_count = focus_archive_rebuild_daily(
        study, study_count, completion, completion_count, rows,
        row_capacity);
    heap_caps_free(study);
    heap_caps_free(completion);
    if (row_count == SIZE_MAX) { heap_caps_free(rows); return FOCUS_ARCHIVE_IO_ERROR; }
    focus_archive_status_t result = FOCUS_ARCHIVE_OK;
    for (size_t index = 0U; index < row_count; ++index) {
        char json[192];
        int bytes = snprintf(json, sizeof(json),
            "{\"schemaVersion\":1,\"localDate\":\"%s\","
            "\"effectiveSeconds\":%llu,\"completedCount\":%lu}",
            rows[index].local_date,
            (unsigned long long)rows[index].effective_seconds,
            (unsigned long)rows[index].completed_count);
        if (bytes <= 0 || (size_t)bytes >= sizeof(json)) {
            result = FOCUS_ARCHIVE_IO_ERROR;
            break;
        }
        focus_archive_item_t item;
        memset(&item, 0, sizeof(item));
        item.kind = FOCUS_ARCHIVE_KIND_DAILY;
        snprintf(item.record_id, sizeof(item.record_id), "%s",
                 rows[index].local_date);
        snprintf(item.local_date, sizeof(item.local_date), "%s",
                 rows[index].local_date);
        item.content = (const uint8_t *)json;
        item.content_bytes = (size_t)bytes;
        focus_archive_sha256(json, (size_t)bytes, item.content_sha256);
        focus_archive_write_result_t write;
        focus_archive_status_t status = focus_archive_write_verified(
            BOARD_SD_MOUNT_POINT, &item, FOCUS_ARCHIVE_FAIL_NONE, &write);
        if (status != FOCUS_ARCHIVE_OK &&
            status != FOCUS_ARCHIVE_ALREADY_PRESENT) {
            result = status;
            break;
        }
    }
    if (result == FOCUS_ARCHIVE_OK) {
        result = focus_archive_prune_stale_daily(
            BOARD_SD_MOUNT_POINT, rows, row_count);
    }
    heap_caps_free(rows);
    return result;
}

static void archive_worker(void *argument)
{
    focus_archive_manager_t *owner = argument;
    bool scanned = false;
    for (;;) {
        focus_archive_job_t *job = NULL;
        if (xQueueReceive(owner->request_queue, &job, portMAX_DELAY) != pdTRUE ||
            !job) continue;
        esp_err_t mount_error = board_sd_acquire();
        if (mount_error != ESP_OK) {
            memset(&job->result, 0, sizeof(job->result));
            job->result.status = FOCUS_ARCHIVE_IO_ERROR;
        } else {
            if (!scanned) {
                /* Temp files are preserved and reconciled by immutable NVS
                 * jobs. Daily .bak files are either restored or retired. */
                recover_daily_backups();
                scanned = true;
            }
            if (job->ack_kind == ARCHIVE_ACK_DAILY_REBUILD) {
                job->daily_status = rebuild_daily();
                job->result.status = job->daily_status;
            } else {
                job->result.status = focus_archive_write_verified(
                    BOARD_SD_MOUNT_POINT, &job->item, FOCUS_ARCHIVE_FAIL_NONE,
                    &job->result);
                if (job->result.status == FOCUS_ARCHIVE_OK ||
                    job->result.status == FOCUS_ARCHIVE_ALREADY_PRESENT) {
                    job->daily_status = rebuild_daily();
                }
            }
            board_sd_release();
            if (job->result.status == FOCUS_ARCHIVE_IO_ERROR ||
                job->result.status == FOCUS_ARCHIVE_NO_SPACE) {
                (void)board_sd_unmount();
            }
        }
        (void)xQueueSend(owner->result_queue, &job, portMAX_DELAY);
    }
}

static esp_err_t commit_archive_ack(focus_archive_job_t *job)
{
    if (job->ack_kind == ARCHIVE_ACK_STUDY) {
        return focus_storage_mark_archive_ack(manager->storage, job->ack_id,
                                               job->study_source_sha256);
    }
    if (job->ack_kind == ARCHIVE_ACK_COMPLETION) {
        return focus_completion_mark_archive_ack(
            job->ack_id, job->completion_generation);
    }
    return ESP_ERR_INVALID_STATE;
}

static void refresh_public_state(void)
{
    manager->public_state.ready = true;
    manager->public_state.worker_busy = manager->inflight != NULL;
    manager->public_state.retry_waiting =
        manager->retry_after_us > esp_timer_get_time();
    manager->public_state.study_unarchived =
        focus_storage_unarchived_event_count(manager->storage);
    manager->public_state.completion_unarchived =
        focus_completion_unarchived_count();
    manager->public_state.start_blocked = focus_archive_study_start_blocked(
        focus_storage_retained_event_count(manager->storage),
        FOCUS_MAX_PENDING_EVENTS, focus_completion_pending_count());
}

esp_err_t focus_archive_init(focus_storage_t *storage)
{
    if (!storage || !storage->ready || manager) return ESP_ERR_INVALID_STATE;
    focus_archive_manager_t *next = heap_caps_calloc(
        1U, sizeof(*next), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return ESP_ERR_NO_MEM;
    next->storage = storage;
    next->request_queue = xQueueCreate(FOCUS_ARCHIVE_QUEUE_LENGTH,
                                       sizeof(focus_archive_job_t *));
    next->result_queue = xQueueCreate(FOCUS_ARCHIVE_QUEUE_LENGTH,
                                      sizeof(focus_archive_job_t *));
    if (!next->request_queue || !next->result_queue) {
        if (next->request_queue) vQueueDelete(next->request_queue);
        if (next->result_queue) vQueueDelete(next->result_queue);
        heap_caps_free(next);
        return ESP_ERR_NO_MEM;
    }
    manager = next;
    BaseType_t created = xTaskCreate(archive_worker, "focus_archive",
                                     FOCUS_ARCHIVE_WORKER_STACK, manager,
                                     FOCUS_ARCHIVE_WORKER_PRIORITY,
                                     &manager->worker_task);
    if (created != pdPASS) {
        manager = NULL;
        vQueueDelete(next->request_queue);
        vQueueDelete(next->result_queue);
        heap_caps_free(next);
        return ESP_ERR_NO_MEM;
    }
    manager->public_state.last_status = FOCUS_ARCHIVE_OK;
    /* Daily is a derived cache. Rebuild once each boot so a reset during a
     * prior replacement/prune cannot leave a stale date indefinitely. */
    manager->daily_retry_needed = true;
    refresh_public_state();
    return ESP_OK;
}

bool focus_archive_poll(bool ready_phase)
{
    if (!manager) return false;
    focus_archive_state_t before = manager->public_state;
    bool changed = false;
    int64_t now = esp_timer_get_time();
    focus_archive_job_t *completed = NULL;
    if (!manager->pending_ack &&
        xQueueReceive(manager->result_queue, &completed, 0) == pdTRUE) {
        manager->inflight = NULL;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
        count_worker_result(completed);
#endif
        manager->public_state.last_status = completed->result.status;
        snprintf(manager->public_state.last_record_id,
                 sizeof(manager->public_state.last_record_id), "%s",
                 completed->ack_id);
        snprintf(manager->public_state.last_path,
                 sizeof(manager->public_state.last_path), "%s",
                 completed->result.final_path);
        if (completed->ack_kind == ARCHIVE_ACK_DAILY_REBUILD) {
            bool daily_ok = completed->result.status == FOCUS_ARCHIVE_OK ||
                completed->result.status == FOCUS_ARCHIVE_ALREADY_PRESENT;
            manager->daily_retry_needed = !daily_ok;
            heap_caps_free(completed);
            manager->retry_after_us = daily_ok ? 0 :
                esp_timer_get_time() + FOCUS_ARCHIVE_RETRY_US;
        } else if (completed->result.status == FOCUS_ARCHIVE_OK ||
            completed->result.status == FOCUS_ARCHIVE_ALREADY_PRESENT) {
            if (completed->daily_status != FOCUS_ARCHIVE_OK &&
                completed->daily_status != FOCUS_ARCHIVE_ALREADY_PRESENT) {
                manager->daily_retry_needed = true;
            } else manager->daily_retry_needed = false;
            manager->pending_ack = completed;
            manager->retry_after_us = 0;
        } else {
            heap_caps_free(completed);
            manager->retry_after_us = esp_timer_get_time() +
                FOCUS_ARCHIVE_RETRY_US;
        }
    }
    if (manager->pending_ack && now >= manager->retry_after_us) {
        esp_err_t error = commit_archive_ack(manager->pending_ack);
        if (error == ESP_OK || error == ESP_ERR_NOT_FOUND) {
            focus_archive_status_t daily_status =
                manager->pending_ack->daily_status;
            heap_caps_free(manager->pending_ack);
            manager->pending_ack = NULL;
            if (manager->daily_retry_needed) {
                manager->public_state.last_status = daily_status;
                manager->retry_after_us = esp_timer_get_time() +
                    FOCUS_ARCHIVE_RETRY_US;
            } else {
                manager->retry_after_us = 0;
            }
            changed = true;
        } else {
            /* The verified file is already durable. Keep the immutable result
             * and retry only the main-task NVS acknowledgement. */
            manager->public_state.last_status = FOCUS_ARCHIVE_NO_SPACE;
            manager->retry_after_us = now + FOCUS_ARCHIVE_RETRY_US;
            refresh_public_state();
            return changed || memcmp(&before, &manager->public_state,
                                     sizeof(before)) != 0;
        }
    }
    if (!manager->inflight && !manager->pending_ack && ready_phase &&
        now >= manager->retry_after_us) {
        focus_archive_job_t *job = make_study_job();
        if (!job) job = make_completion_job();
        if (!job && manager->daily_retry_needed) job = make_daily_job();
        if (job) {
            if (xQueueSend(manager->request_queue, &job, 0) == pdTRUE) {
                manager->inflight = job;
            } else {
                heap_caps_free(job);
                manager->retry_after_us = now + FOCUS_ARCHIVE_RETRY_US;
            }
        }
    }
    refresh_public_state();
    /* Worker results, retry transitions and ACK failures all feed visible
     * status hints.  Compare the published projection so every such change
     * reaches the renderer, including error results that are not ACKed. */
    return changed || memcmp(&before, &manager->public_state,
                             sizeof(before)) != 0;
}

void focus_archive_get_state(focus_archive_state_t *state)
{
    if (!state) return;
    if (!manager) {
        memset(state, 0, sizeof(*state));
        return;
    }
    refresh_public_state();
    *state = manager->public_state;
}

bool focus_archive_can_start(void)
{
    if (!manager) return false;
    refresh_public_state();
    return !manager->public_state.start_blocked;
}

#if CONFIG_FOCUS_PROTOCOL_TEST_UART

void focus_archive_test_get_counters(focus_archive_test_counters_t *counters)
{
    if (!counters) return;
    if (!manager) {
        memset(counters, 0, sizeof(*counters));
        return;
    }
    /* The archive manager and acceptance UART run on the main task. The
     * worker only fills immutable jobs and never mutates these counters. */
    *counters = manager->test_counters;
}

#endif
