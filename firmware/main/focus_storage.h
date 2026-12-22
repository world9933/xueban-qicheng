#pragma once

#include "focus_model.h"
#include "focus_storage_codec.h"
#include "esp_err.h"
#include "nvs.h"

#define FOCUS_STORAGE_V3_SCHEMA_VERSION 3U
#define FOCUS_STORAGE_RAW_TASK_JSON_BYTES (FOCUS_MAX_QUEUE_JSON_BYTES + 1U)
#define FOCUS_STORAGE_GC_RESERVE_ENTRIES 126U
#define FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS (FOCUS_MAX_PENDING_EVENTS * 2U)

typedef enum {
    FOCUS_STORAGE_SESSION_NONE = 0,
    FOCUS_STORAGE_SESSION_ACTIVE = 1,
    FOCUS_STORAGE_SESSION_FROZEN = 2,
    FOCUS_STORAGE_SESSION_CLEARED = 3,
} focus_storage_session_state_t;

typedef enum {
    FOCUS_STORAGE_CLOCK_UNKNOWN = 0,
    FOCUS_STORAGE_CLOCK_SYNCED = 1,
} focus_storage_clock_quality_t;

typedef enum {
    FOCUS_STORAGE_BOOT_ID_NONE = 0,
    FOCUS_STORAGE_BOOT_ID_ACTUAL = 1,
    FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID = 2,
} focus_storage_boot_id_source_t;

typedef struct {
    uint32_t schema_version;
    uint32_t generation;
    focus_storage_session_state_t state;
    focus_mode_t mode;
    char session_id[FOCUS_ID_BYTES];
    char event_id[FOCUS_ID_BYTES];
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    int64_t start_utc_millis;
    focus_storage_clock_quality_t clock_quality;
    char boot_id[FOCUS_ID_BYTES];
    focus_storage_boot_id_source_t boot_id_source;
    char end_reason[FOCUS_REASON_BYTES];
    size_t raw_task_json_bytes;
    char raw_task_json[FOCUS_STORAGE_RAW_TASK_JSON_BYTES];
} focus_storage_session_record_t;

typedef struct {
    uint32_t schema_version;
    uint32_t generation;
    bool valid;
    char session_id[FOCUS_ID_BYTES];
    focus_mode_t mode;
    uint32_t planned_seconds;
    uint32_t effective_seconds;
} focus_storage_checkpoint_t;

typedef struct {
    size_t available_entries;
    size_t required_entries;
    size_t gc_reserve_entries;
    size_t active_record_entries;
    size_t frozen_record_entries;
    size_t cleared_record_entries;
    size_t checkpoint_entries;
    size_t event_entries;
    size_t event_index_entries;
    size_t legacy_state_entries;
    size_t session_utc_entries;
    size_t external_write_entries;
    size_t reclaim_headroom_entries;
    size_t measured_event_bytes;
    size_t retained_event_count;
} focus_storage_capacity_t;

typedef struct {
    uint32_t event_seq;
    char session_id[FOCUS_ID_BYTES];
    char json[FOCUS_EVENT_JSON_BYTES];
} focus_event_record_t;

typedef struct {
    uint32_t count;
    focus_event_record_t items[FOCUS_MAX_PENDING_EVENTS];
} focus_event_blob_t;

typedef struct {
    uint8_t slot;
    uint8_t flags;
    uint16_t reserved;
    uint32_t event_seq;
    char session_id[FOCUS_ID_BYTES];
    char event_id[FOCUS_ID_BYTES];
    uint8_t content_sha256[32];
} focus_storage_event_descriptor_t;

typedef struct {
    uint8_t flags;
    uint8_t content_sha256[32];
    focus_event_record_t event;
} focus_storage_archive_event_t;

typedef struct {
    uint32_t schema;
    uint32_t epoch;
    char device_id[FOCUS_ID_BYTES];
    char world_id[FOCUS_ID_BYTES];
    char boot_id[FOCUS_ID_BYTES];
    focus_persist_state_t state;
    size_t queue_bytes;
    char queue_json[FOCUS_MAX_QUEUE_JSON_BYTES + 1];
    uint32_t event_count;
    focus_event_record_t events[FOCUS_MAX_PENDING_EVENTS];
    nvs_handle_t handle;
    nvs_handle_t v3_handle;
    focus_storage_session_record_t session_record;
    focus_storage_checkpoint_t checkpoint;
    uint8_t event_sources[FOCUS_MAX_PENDING_EVENTS];
    uint8_t event_slots[FOCUS_MAX_PENDING_EVENTS];
    uint32_t v3_record_count;
    /* Native evNN records plus temporary legacy-blob tombstones.  A legacy
     * tombstone must survive until the monolithic blob can be erased after
     * every one of its records has both acknowledgements. */
    focus_storage_event_descriptor_t v3_records[FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS];
    uint32_t v3_event_generation;
    uint32_t legacy_event_count;
    bool start_reservation_active;
    size_t start_reserved_raw_task_json_bytes;
    size_t start_reserved_event_json_bytes;
    bool ready;
} focus_storage_t;

esp_err_t focus_storage_init(focus_storage_t *storage);
esp_err_t focus_storage_save_queue(focus_storage_t *storage, const focus_task_t *tasks, size_t count);
esp_err_t focus_storage_load_queue(const focus_storage_t *storage, focus_task_t *tasks, size_t capacity, size_t *count);
esp_err_t focus_storage_save_state(focus_storage_t *storage, const focus_persist_state_t *state);
esp_err_t focus_storage_finish(focus_storage_t *storage, const focus_persist_state_t *state, const focus_event_record_t *event);
esp_err_t focus_storage_append_event_v3(focus_storage_t *storage, const focus_event_record_t *event);
esp_err_t focus_storage_mark_archive_ack(focus_storage_t *storage,
                                         const char *event_id,
                                         const uint8_t content_sha256[32]);
esp_err_t focus_storage_load_retained_event(const focus_storage_t *storage,
                                            const char *event_id,
                                            focus_event_record_t *event);
size_t focus_storage_unarchived_event_count(const focus_storage_t *storage);
esp_err_t focus_storage_load_unarchived_event(
    const focus_storage_t *storage,
    focus_storage_archive_event_t *snapshot);
esp_err_t focus_storage_load_session_event(const focus_storage_t *storage,
                                           const char *session_id,
                                           focus_event_record_t *event);
esp_err_t focus_storage_build_event(const focus_storage_t *storage, focus_event_record_t *event,
                                    const char *session_id, uint32_t event_seq, const focus_task_t *task,
                                    focus_mode_t mode, uint32_t planned_seconds, uint32_t effective_seconds,
                                    const char *end_reason);
esp_err_t focus_storage_build_event_explicit(const focus_storage_t *storage,
                                             focus_event_record_t *event,
                                             const char *event_id,
                                             uint32_t event_seq,
                                             const focus_storage_session_record_t *session);
bool focus_storage_has_session_event(const focus_storage_t *storage, const char *session_id);
bool focus_storage_find_session_event_seq(const focus_storage_t *storage,
                                          const char *session_id,
                                          uint32_t *event_seq);
void focus_storage_uuid(char *out, size_t size);
esp_err_t focus_storage_ack(focus_storage_t *storage, uint32_t through);
esp_err_t focus_storage_set_queue_json(focus_storage_t *storage, const char *json);
void focus_storage_time_sync(int64_t utc_millis);
/* Trust is scoped to this boot.  Returns false until TIME_SYNC established a
 * monotonic UTC anchor in the current boot. */
bool focus_storage_now_utc_millis(int64_t *utc_millis);
esp_err_t focus_storage_begin_clock(focus_storage_t *storage);
size_t focus_storage_blob_entries(size_t bytes);
size_t focus_storage_retained_event_count(const focus_storage_t *storage);
esp_err_t focus_storage_capture_raw_task_json(const focus_storage_t *storage,
                                              const char *occurrence_id,
                                              char *out,
                                              size_t capacity,
                                              size_t *required);
esp_err_t focus_storage_preflight_start(focus_storage_t *storage,
                                        const char *occurrence_id,
                                        size_t event_json_bytes,
                                        focus_storage_capacity_t *capacity);
void focus_storage_release_start_reservation(focus_storage_t *storage);
esp_err_t focus_storage_preflight_finish(focus_storage_t *storage,
                                         size_t event_json_bytes,
                                         focus_storage_capacity_t *capacity);
esp_err_t focus_storage_preflight_external_blob_write(
    focus_storage_t *storage,
    size_t blob_bytes,
    focus_storage_capacity_t *capacity);
/* Capacity-consuming recovery write.  Unlike an ordinary external write this
 * may spend the reserved completion headroom, while still preserving study
 * descriptor/index reclamation and the requested number of completion
 * follow-up rewrites (normally 1 for receipt ACK, 0 for archive ACK). */
esp_err_t focus_storage_preflight_reclaim_blob_write(
    focus_storage_t *storage,
    size_t blob_bytes,
    size_t completion_followup_writes,
    focus_storage_capacity_t *capacity);
esp_err_t focus_storage_preflight_ack(focus_storage_t *storage,
                                      uint32_t through,
                                      size_t ack_history_blob_bytes,
                                      focus_storage_capacity_t *capacity);
esp_err_t focus_storage_save_active(focus_storage_t *storage,
                                    const char *session_id,
                                    focus_mode_t mode,
                                    uint32_t planned_seconds,
                                    const char *occurrence_id);
esp_err_t focus_storage_import_legacy_active(focus_storage_t *storage,
                                             const char *session_id,
                                             focus_mode_t mode,
                                             uint32_t planned_seconds,
                                             uint32_t effective_seconds,
                                             const char *occurrence_id);
esp_err_t focus_storage_save_checkpoint_v3(focus_storage_t *storage,
                                           const char *session_id,
                                           uint32_t planned_seconds,
                                           uint32_t effective_seconds,
                                           focus_mode_t mode);
esp_err_t focus_storage_save_frozen(focus_storage_t *storage,
                                    const char *session_id,
                                    const char *event_id,
                                    uint32_t effective_seconds,
                                    const char *end_reason);
esp_err_t focus_storage_load_recovery(const focus_storage_t *storage,
                                      focus_storage_session_record_t *session,
                                      focus_storage_checkpoint_t *checkpoint);
esp_err_t focus_storage_clear_session(focus_storage_t *storage, const char *session_id);
