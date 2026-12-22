#include "focus_storage.h"
#include "focus_archive_core.h"

#include "nvs_flash.h"
#include "esp_log.h"
#include "esp_heap_caps.h"
#include "esp_random.h"
#include "cJSON.h"
#include "esp_timer.h"
#include "mbedtls/sha256.h"
#include <time.h>
#include <stddef.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define FOCUS_SCHEMA 1u
#define FOCUS_PARTITION "save"
#define FOCUS_DEVICE_ID "11111111-1111-4111-8111-111111111111"
#define FOCUS_WORLD_ID "22222222-2222-4222-8222-222222222222"
#define FOCUS_EVENTS_KEY "events"
#define FOCUS_EVENTS_V2_MAGIC 0x32564546u
#define FOCUS_V3_NAMESPACE "focus_v3"
#define FOCUS_V3_MAGIC 0x33564346u
#define FOCUS_V3_SESSION_KEY_0 "sess0"
#define FOCUS_V3_SESSION_KEY_1 "sess1"
#define FOCUS_V3_CHECKPOINT_KEY_0 "ckpt0"
#define FOCUS_V3_CHECKPOINT_KEY_1 "ckpt1"
#define FOCUS_V3_EVENT_INDEX_KEY_0 "evix0"
#define FOCUS_V3_EVENT_INDEX_KEY_1 "evix1"

enum {
    FOCUS_V3_KIND_SESSION = 1,
    FOCUS_V3_KIND_CHECKPOINT = 2,
    FOCUS_V3_KIND_EVENT = 3,
    FOCUS_V3_KIND_EVENT_INDEX = 4,
};

/* `focus_v1/state` is a shipped wire format. The runtime struct may grow, but
 * these bytes, offsets, namespace, schema and key must never change. */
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
} focus_legacy_state_v1_t;

_Static_assert(sizeof(focus_ui_state_t) == 4, "legacy ui enum width changed");
_Static_assert(sizeof(focus_mode_t) == 4, "legacy mode enum width changed");
_Static_assert(sizeof(focus_legacy_state_v1_t) == 108, "focus_v1/state must remain 108 bytes");
_Static_assert(sizeof(focus_persist_state_t) == 108,
               "focus_persist_state_t must remain the shipped 108-byte layout");
_Static_assert(offsetof(focus_legacy_state_v1_t, ui_state) == 0, "legacy ui_state offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, mode) == 4, "legacy mode offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, minutes) == 8, "legacy minutes offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, has_active_session) == 10, "legacy active offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, active_session_id) == 11, "legacy session offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, selected_task) == 92, "legacy selection offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, planned_seconds) == 96, "legacy planned offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, last_persisted_effective_seconds) == 100,
               "legacy checkpoint offset");
_Static_assert(offsetof(focus_legacy_state_v1_t, next_event_seq) == 104, "legacy sequence offset");
_Static_assert(offsetof(focus_persist_state_t, ui_state) == 0, "persist ui_state offset");
_Static_assert(offsetof(focus_persist_state_t, mode) == 4, "persist mode offset");
_Static_assert(offsetof(focus_persist_state_t, minutes) == 8, "persist minutes offset");
_Static_assert(offsetof(focus_persist_state_t, has_active_session) == 10,
               "persist active offset");
_Static_assert(offsetof(focus_persist_state_t, active_session_id) == 11,
               "persist session offset");
_Static_assert(offsetof(focus_persist_state_t, selected_task) == 92,
               "persist selection offset");
_Static_assert(offsetof(focus_persist_state_t, planned_seconds) == 96,
               "persist planned offset");
_Static_assert(offsetof(focus_persist_state_t, last_persisted_effective_seconds) == 100,
               "persist checkpoint offset");
_Static_assert(offsetof(focus_persist_state_t, next_event_seq) == 104,
               "persist sequence offset");

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint16_t schema_version;
    uint16_t kind;
    uint32_t total_bytes;
    uint32_t generation;
    uint32_t crc32;
} focus_v3_envelope_t;

typedef struct __attribute__((packed)) {
    uint32_t state;
    uint32_t mode;
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    int64_t start_utc_millis;
    uint32_t clock_quality;
    uint32_t raw_task_json_bytes;
    char session_id[FOCUS_ID_BYTES];
    char event_id[FOCUS_ID_BYTES];
    char end_reason[FOCUS_REASON_BYTES];
} focus_v3_session_wire_v1_t;

/* Length-versioned extension of the shipped v3 payload.  Keeping the old
 * fields as an exact prefix lets installed sess0/sess1 records decode without
 * rewriting them merely because firmware was upgraded. */
typedef struct __attribute__((packed)) {
    uint32_t state;
    uint32_t mode;
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    int64_t start_utc_millis;
    uint32_t clock_quality;
    uint32_t raw_task_json_bytes;
    char session_id[FOCUS_ID_BYTES];
    char event_id[FOCUS_ID_BYTES];
    char end_reason[FOCUS_REASON_BYTES];
    char boot_id[FOCUS_ID_BYTES];
    uint32_t boot_id_source;
} focus_v3_session_wire_t;

typedef struct __attribute__((packed)) {
    uint32_t valid;
    uint32_t mode;
    uint32_t planned_seconds;
    uint32_t effective_seconds;
    char session_id[FOCUS_ID_BYTES];
} focus_v3_checkpoint_wire_t;

typedef struct __attribute__((packed)) {
    uint32_t event_seq;
    uint32_t json_bytes;
    char session_id[FOCUS_ID_BYTES];
} focus_v3_event_wire_t;

typedef struct __attribute__((packed)) {
    uint8_t slot;
    uint8_t flags;
    uint8_t session_bytes;
    uint8_t event_bytes;
    uint32_t event_seq;
    uint8_t content_sha256[32];
} focus_v3_event_index_wire_t;

typedef struct {
    uint32_t generation;
    uint32_t count;
    focus_storage_event_descriptor_t entries[FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS];
} focus_v3_event_index_t;

#define FOCUS_BLOB_ENTRIES_CONST(bytes_) \
    (1U + (((bytes_) + 3999U) / 4000U) + (((bytes_) + 31U) / 32U))
_Static_assert(FOCUS_BLOB_ENTRIES_CONST(8192U) == 260U,
               "8192-byte multi-page NVS blob must reserve 260 entries");
_Static_assert(sizeof(focus_v3_envelope_t) == 20, "v3 envelope wire size changed");
_Static_assert(sizeof(focus_v3_session_wire_v1_t) ==
                   FOCUS_STORAGE_V3_SESSION_WIRE_V1_BYTES,
               "installed v3 session payload size changed");
_Static_assert(sizeof(focus_v3_session_wire_t) ==
                   FOCUS_STORAGE_V3_SESSION_WIRE_V2_BYTES,
               "extended v3 session payload size changed");
_Static_assert(sizeof(focus_v3_event_index_wire_t) == 40,
               "v3 event index descriptor header changed");
_Static_assert(offsetof(focus_v3_session_wire_t, boot_id) ==
                   sizeof(focus_v3_session_wire_v1_t),
               "session boot identity must be an appended payload tail");
_Static_assert(sizeof("TARGET_REACHED") > sizeof("EARLY_END"),
               "start preflight must measure the longest shipped end reason");
_Static_assert(sizeof("TARGET_REACHED") <= FOCUS_REASON_BYTES,
               "longest shipped end reason no longer fits the frozen record");

static const char *TAG = "focus_store";
static int64_t utc_anchor, monotonic_anchor;

size_t focus_storage_blob_entries(size_t bytes)
{
    return focus_storage_codec_blob_entries(bytes);
}

static uint32_t crc32_update(uint32_t crc, const void *data, size_t size)
{
    const uint8_t *bytes = data;
    while (size--) {
        crc ^= *bytes++;
        for (unsigned bit = 0; bit < 8; ++bit) {
            crc = (crc >> 1) ^ (UINT32_C(0xedb88320) & (uint32_t)-(int32_t)(crc & 1U));
        }
    }
    return crc;
}

static uint32_t envelope_crc(const focus_v3_envelope_t *header,
                             const void *payload,
                             size_t payload_bytes)
{
    focus_v3_envelope_t copy = *header;
    copy.crc32 = 0;
    uint32_t crc = crc32_update(UINT32_MAX, &copy, sizeof(copy));
    crc = crc32_update(crc, payload, payload_bytes);
    return ~crc;
}

static esp_err_t write_v3_envelope(nvs_handle_t handle,
                                   const char *key,
                                   uint16_t kind,
                                   uint32_t generation,
                                   const void *payload,
                                   size_t payload_bytes)
{
    if (!key || (!payload && payload_bytes) || payload_bytes > UINT32_MAX - sizeof(focus_v3_envelope_t)) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t total = sizeof(focus_v3_envelope_t) + payload_bytes;
    uint8_t *encoded = heap_caps_malloc(total, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!encoded) return ESP_ERR_NO_MEM;
    focus_v3_envelope_t header = {
        .magic = FOCUS_V3_MAGIC,
        .schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION,
        .kind = kind,
        .total_bytes = (uint32_t)total,
        .generation = generation,
        .crc32 = 0,
    };
    header.crc32 = envelope_crc(&header, payload, payload_bytes);
    memcpy(encoded, &header, sizeof(header));
    if (payload_bytes) memcpy(encoded + sizeof(header), payload, payload_bytes);
    esp_err_t error = nvs_set_blob(handle, key, encoded, total);
    if (error == ESP_OK) error = nvs_commit(handle);
    heap_caps_free(encoded);
    return error;
}

static esp_err_t read_v3_envelope(nvs_handle_t handle,
                                  const char *key,
                                  uint16_t expected_kind,
                                  size_t maximum_payload_bytes,
                                  uint32_t *generation,
                                  uint8_t **payload,
                                  size_t *payload_bytes)
{
    if (!key || !generation || !payload || !payload_bytes) return ESP_ERR_INVALID_ARG;
    *payload = NULL;
    *payload_bytes = 0;
    *generation = 0;
    size_t total = 0;
    esp_err_t error = nvs_get_blob(handle, key, NULL, &total);
    if (error != ESP_OK) return error;
    if (total < sizeof(focus_v3_envelope_t) ||
        total > sizeof(focus_v3_envelope_t) + maximum_payload_bytes) {
        return ESP_ERR_INVALID_SIZE;
    }
    uint8_t *encoded = heap_caps_malloc(total, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!encoded) return ESP_ERR_NO_MEM;
    error = nvs_get_blob(handle, key, encoded, &total);
    if (error != ESP_OK) {
        heap_caps_free(encoded);
        return error;
    }
    focus_v3_envelope_t header;
    memcpy(&header, encoded, sizeof(header));
    size_t body_bytes = total - sizeof(header);
    if (header.magic != FOCUS_V3_MAGIC ||
        header.schema_version != FOCUS_STORAGE_V3_SCHEMA_VERSION ||
        header.kind != expected_kind || header.total_bytes != total ||
        header.crc32 != envelope_crc(&header, encoded + sizeof(header), body_bytes)) {
        heap_caps_free(encoded);
        return ESP_ERR_INVALID_CRC;
    }
    uint8_t *body = heap_caps_malloc(body_bytes ? body_bytes : 1U,
                                     MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!body) {
        heap_caps_free(encoded);
        return ESP_ERR_NO_MEM;
    }
    if (body_bytes) memcpy(body, encoded + sizeof(header), body_bytes);
    heap_caps_free(encoded);
    *generation = header.generation;
    *payload = body;
    *payload_bytes = body_bytes;
    return ESP_OK;
}

static focus_legacy_state_v1_t legacy_state_from_runtime(const focus_persist_state_t *state)
{
    focus_legacy_state_v1_t legacy = {
        .ui_state = state->ui_state,
        .mode = state->mode,
        .minutes = state->minutes,
        .has_active_session = state->has_active_session,
        .selected_task = state->selected_task,
        .planned_seconds = state->planned_seconds,
        .last_persisted_effective_seconds = state->last_persisted_effective_seconds,
        .next_event_seq = state->next_event_seq,
    };
    snprintf(legacy.active_session_id, sizeof(legacy.active_session_id), "%s",
             state->active_session_id);
    return legacy;
}

static esp_err_t validate_legacy_state(const focus_legacy_state_v1_t *legacy)
{
    if (!legacy || ((const uint8_t *)legacy)[10] > 1U ||
        legacy->ui_state < FOCUS_STATE_SETUP || legacy->ui_state > FOCUS_STATE_RESULT ||
        legacy->mode < FOCUS_MODE_FREE || legacy->mode > FOCUS_MODE_TIMED ||
        legacy->minutes < FOCUS_MIN_MINUTES || legacy->minutes > FOCUS_MAX_MINUTES ||
        legacy->selected_task < -1 || legacy->selected_task >= FOCUS_MAX_TASKS ||
        !memchr(legacy->active_session_id, '\0', sizeof(legacy->active_session_id)) ||
        (legacy->has_active_session && !legacy->active_session_id[0]) ||
        !legacy->next_event_seq ||
        (legacy->mode == FOCUS_MODE_TIMED && legacy->has_active_session &&
         !legacy->planned_seconds)) {
        return ESP_ERR_INVALID_STATE;
    }
    return ESP_OK;
}

static void runtime_state_from_legacy(focus_persist_state_t *state,
                                      const focus_legacy_state_v1_t *legacy)
{
    memset(state, 0, sizeof(*state));
    state->ui_state = legacy->ui_state;
    state->mode = legacy->mode;
    state->minutes = legacy->minutes;
    state->has_active_session = legacy->has_active_session;
    memcpy(state->active_session_id, legacy->active_session_id,
           sizeof(state->active_session_id));
    state->selected_task = legacy->selected_task;
    state->planned_seconds = legacy->planned_seconds;
    state->last_persisted_effective_seconds = legacy->last_persisted_effective_seconds;
    state->next_event_seq = legacy->next_event_seq;
}
void focus_storage_time_sync(int64_t utc_millis) { utc_anchor=utc_millis; monotonic_anchor=esp_timer_get_time(); }
esp_err_t focus_storage_begin_clock(focus_storage_t *storage) {
    int64_t utc=utc_anchor?utc_anchor+(esp_timer_get_time()-monotonic_anchor)/1000:0;
    esp_err_t e=nvs_set_i64(storage->handle,"session_utc",utc);
    return e==ESP_OK?nvs_commit(storage->handle):e;
}

void focus_storage_uuid(char *out, size_t size) {
    uint8_t b[16]; esp_fill_random(b, sizeof(b));
    b[6] = (b[6] & 15) | 64; b[8] = (b[8] & 63) | 128;
    snprintf(out, size, "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
        b[0],b[1],b[2],b[3],b[4],b[5],b[6],b[7],b[8],b[9],b[10],b[11],b[12],b[13],b[14],b[15]);
}

static void copy_text(char *dst, size_t capacity, const char *src) { if (capacity) snprintf(dst, capacity, "%s", src ? src : ""); }

static esp_err_t validate_event_json(const focus_event_record_t *event,
                                     char event_id[FOCUS_ID_BYTES]);
static esp_err_t finish_retiring_events(focus_storage_t *storage);
static esp_err_t make_event_descriptor(const focus_event_record_t *event,
                                       uint8_t slot,
                                       uint8_t flags,
                                       focus_storage_event_descriptor_t *descriptor);
static esp_err_t commit_event_descriptors(
    focus_storage_t *storage,
    const focus_storage_event_descriptor_t *descriptors,
    uint32_t count);
static void sort_event_descriptors(focus_storage_event_descriptor_t *entries,
                                   uint32_t count);

static void event_content_sha256(const focus_event_record_t *event, uint8_t digest[32])
{
    mbedtls_sha256((const unsigned char *)event->json, strlen(event->json), digest, 0);
}

static bool generation_is_newer(uint32_t candidate, uint32_t current)
{
    return (int32_t)(candidate - current) > 0;
}

static esp_err_t encode_session_payload(const focus_storage_session_record_t *record,
                                        uint8_t **payload,
                                        size_t *payload_bytes)
{
    if (!record || !payload || !payload_bytes ||
        record->state < FOCUS_STORAGE_SESSION_ACTIVE ||
        record->state > FOCUS_STORAGE_SESSION_CLEARED ||
        strnlen(record->session_id, sizeof(record->session_id)) >= sizeof(record->session_id) ||
        strnlen(record->event_id, sizeof(record->event_id)) >= sizeof(record->event_id) ||
        strnlen(record->boot_id, sizeof(record->boot_id)) >= sizeof(record->boot_id) ||
        record->boot_id_source > FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID ||
        (record->boot_id_source == FOCUS_STORAGE_BOOT_ID_ACTUAL &&
         !record->boot_id[0]) ||
        strnlen(record->end_reason, sizeof(record->end_reason)) >= sizeof(record->end_reason) ||
        record->raw_task_json_bytes > FOCUS_MAX_QUEUE_JSON_BYTES) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t raw_bytes = record->state == FOCUS_STORAGE_SESSION_CLEARED ? 0U :
        record->raw_task_json_bytes;
    if (raw_bytes && (record->raw_task_json[raw_bytes] != '\0' ||
                      strnlen(record->raw_task_json, raw_bytes + 1U) != raw_bytes)) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t total = sizeof(focus_v3_session_wire_t) + (raw_bytes ? raw_bytes + 1U : 0U);
    uint8_t *encoded = heap_caps_calloc(1, total, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!encoded) return ESP_ERR_NO_MEM;
    focus_v3_session_wire_t wire = {
        .state = (uint32_t)record->state,
        .mode = (uint32_t)record->mode,
        .planned_seconds = record->planned_seconds,
        .effective_seconds = record->effective_seconds,
        .start_utc_millis = record->start_utc_millis,
        .clock_quality = (uint32_t)record->clock_quality,
        .raw_task_json_bytes = (uint32_t)raw_bytes,
        .boot_id_source = (uint32_t)record->boot_id_source,
    };
    copy_text(wire.session_id, sizeof(wire.session_id), record->session_id);
    copy_text(wire.event_id, sizeof(wire.event_id), record->event_id);
    copy_text(wire.end_reason, sizeof(wire.end_reason), record->end_reason);
    copy_text(wire.boot_id, sizeof(wire.boot_id), record->boot_id);
    memcpy(encoded, &wire, sizeof(wire));
    if (raw_bytes) memcpy(encoded + sizeof(wire), record->raw_task_json, raw_bytes + 1U);
    *payload = encoded;
    *payload_bytes = total;
    return ESP_OK;
}

static esp_err_t decode_session_payload(const uint8_t *payload,
                                        size_t payload_bytes,
                                        uint32_t generation,
                                        focus_storage_session_record_t *record)
{
    if (!payload || !record ||
        payload_bytes < sizeof(focus_v3_session_wire_v1_t)) {
        return ESP_ERR_INVALID_SIZE;
    }
    focus_v3_session_wire_v1_t prefix;
    memcpy(&prefix, payload, sizeof(prefix));
    size_t raw_bytes = prefix.raw_task_json_bytes;
    size_t legacy_expected = sizeof(prefix) +
        (raw_bytes ? raw_bytes + 1U : 0U);
    size_t current_expected = sizeof(focus_v3_session_wire_t) +
        (raw_bytes ? raw_bytes + 1U : 0U);
    bool legacy = payload_bytes == legacy_expected;
    if (!legacy && payload_bytes != current_expected) {
        return ESP_ERR_INVALID_SIZE;
    }
    focus_v3_session_wire_t wire;
    memset(&wire, 0, sizeof(wire));
    memcpy(&wire, payload, legacy ? sizeof(prefix) : sizeof(wire));
    if (wire.state < FOCUS_STORAGE_SESSION_ACTIVE ||
        wire.state > FOCUS_STORAGE_SESSION_CLEARED ||
        wire.mode > FOCUS_MODE_TIMED ||
        wire.clock_quality > FOCUS_STORAGE_CLOCK_SYNCED ||
        wire.raw_task_json_bytes > FOCUS_MAX_QUEUE_JSON_BYTES ||
        wire.boot_id_source > FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID ||
        strnlen(wire.session_id, sizeof(wire.session_id)) >= sizeof(wire.session_id) ||
        strnlen(wire.event_id, sizeof(wire.event_id)) >= sizeof(wire.event_id) ||
        strnlen(wire.end_reason, sizeof(wire.end_reason)) >= sizeof(wire.end_reason)) {
        return ESP_ERR_INVALID_STATE;
    }
    size_t header_bytes = legacy ? sizeof(prefix) : sizeof(wire);
    if ((raw_bytes && payload[header_bytes + raw_bytes] != '\0') ||
        (!legacy && wire.boot_id_source == FOCUS_STORAGE_BOOT_ID_ACTUAL &&
         !wire.boot_id[0])) {
        return ESP_ERR_INVALID_SIZE;
    }
    memset(record, 0, sizeof(*record));
    record->schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
    record->generation = generation;
    record->state = (focus_storage_session_state_t)wire.state;
    record->mode = (focus_mode_t)wire.mode;
    record->planned_seconds = wire.planned_seconds;
    record->effective_seconds = wire.effective_seconds;
    record->start_utc_millis = wire.start_utc_millis;
    record->clock_quality = (focus_storage_clock_quality_t)wire.clock_quality;
    record->boot_id_source = legacy ? FOCUS_STORAGE_BOOT_ID_NONE :
        (focus_storage_boot_id_source_t)wire.boot_id_source;
    memcpy(record->session_id, wire.session_id, sizeof(record->session_id));
    memcpy(record->event_id, wire.event_id, sizeof(record->event_id));
    memcpy(record->end_reason, wire.end_reason, sizeof(record->end_reason));
    if (!legacy) {
        memcpy(record->boot_id, wire.boot_id, sizeof(record->boot_id));
    }
    record->raw_task_json_bytes = raw_bytes;
    if (raw_bytes) {
        memcpy(record->raw_task_json, payload + header_bytes, raw_bytes + 1U);
    }
    return ESP_OK;
}

static esp_err_t save_session_record(focus_storage_t *storage,
                                     const focus_storage_session_record_t *record)
{
    uint8_t *payload = NULL;
    size_t payload_bytes = 0;
    esp_err_t error = encode_session_payload(record, &payload, &payload_bytes);
    if (error != ESP_OK) return error;
    uint32_t generation = storage->session_record.generation + 1U;
    if (generation == 0) generation = 1;
    const char *key = (generation & 1U) ? FOCUS_V3_SESSION_KEY_1 : FOCUS_V3_SESSION_KEY_0;
    error = write_v3_envelope(storage->v3_handle, key, FOCUS_V3_KIND_SESSION,
                              generation, payload, payload_bytes);
    heap_caps_free(payload);
    if (error == ESP_OK) {
        storage->session_record = *record;
        storage->session_record.schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
        storage->session_record.generation = generation;
    }
    return error;
}

static esp_err_t load_session_record(focus_storage_t *storage)
{
    const char *keys[2] = {FOCUS_V3_SESSION_KEY_0, FOCUS_V3_SESSION_KEY_1};
    bool found = false;
    bool corrupt = false;
    memset(&storage->session_record, 0, sizeof(storage->session_record));
    storage->session_record.schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
    focus_storage_session_record_t *decoded = heap_caps_calloc(
        1, sizeof(*decoded), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!decoded) return ESP_ERR_NO_MEM;
    for (size_t slot = 0; slot < 2; ++slot) {
        uint8_t *payload = NULL;
        size_t payload_bytes = 0;
        uint32_t generation = 0;
        esp_err_t error = read_v3_envelope(storage->v3_handle, keys[slot],
                                           FOCUS_V3_KIND_SESSION,
                                           sizeof(focus_v3_session_wire_t) +
                                               FOCUS_STORAGE_RAW_TASK_JSON_BYTES,
                                           &generation, &payload, &payload_bytes);
        if (error == ESP_ERR_NVS_NOT_FOUND) continue;
        if (error != ESP_OK) {
            corrupt = true;
            ESP_LOGW(TAG, "session slot %u invalid: %s", (unsigned)slot,
                     esp_err_to_name(error));
            continue;
        }
        error = decode_session_payload(payload, payload_bytes, generation, decoded);
        heap_caps_free(payload);
        if (error != ESP_OK) {
            corrupt = true;
            ESP_LOGW(TAG, "session slot %u payload invalid: %s", (unsigned)slot,
                     esp_err_to_name(error));
            continue;
        }
        if (!found || generation_is_newer(decoded->generation,
                                           storage->session_record.generation)) {
            storage->session_record = *decoded;
            found = true;
        }
    }
    heap_caps_free(decoded);
    if (!found && corrupt) return ESP_ERR_INVALID_CRC;
    return ESP_OK;
}

static esp_err_t encode_checkpoint_payload(const focus_storage_checkpoint_t *checkpoint,
                                           focus_v3_checkpoint_wire_t *wire)
{
    if (!checkpoint || !wire ||
        strnlen(checkpoint->session_id, sizeof(checkpoint->session_id)) >=
            sizeof(checkpoint->session_id)) {
        return ESP_ERR_INVALID_ARG;
    }
    memset(wire, 0, sizeof(*wire));
    wire->valid = checkpoint->valid ? 1U : 0U;
    wire->mode = (uint32_t)checkpoint->mode;
    wire->planned_seconds = checkpoint->planned_seconds;
    wire->effective_seconds = checkpoint->effective_seconds;
    copy_text(wire->session_id, sizeof(wire->session_id), checkpoint->session_id);
    return ESP_OK;
}

static esp_err_t save_checkpoint_record(focus_storage_t *storage,
                                        const focus_storage_checkpoint_t *checkpoint)
{
    focus_v3_checkpoint_wire_t wire;
    esp_err_t error = encode_checkpoint_payload(checkpoint, &wire);
    if (error != ESP_OK) return error;
    uint32_t generation = storage->checkpoint.generation + 1U;
    if (generation == 0) generation = 1;
    const char *key = (generation & 1U) ? FOCUS_V3_CHECKPOINT_KEY_1 :
        FOCUS_V3_CHECKPOINT_KEY_0;
    error = write_v3_envelope(storage->v3_handle, key, FOCUS_V3_KIND_CHECKPOINT,
                              generation, &wire, sizeof(wire));
    if (error == ESP_OK) {
        storage->checkpoint = *checkpoint;
        storage->checkpoint.schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
        storage->checkpoint.generation = generation;
    }
    return error;
}

static esp_err_t load_checkpoint_record(focus_storage_t *storage)
{
    const char *keys[2] = {FOCUS_V3_CHECKPOINT_KEY_0, FOCUS_V3_CHECKPOINT_KEY_1};
    bool found = false;
    bool corrupt = false;
    focus_storage_checkpoint_t newest = {0};
    for (size_t slot = 0; slot < 2; ++slot) {
        uint8_t *payload = NULL;
        size_t payload_bytes = 0;
        uint32_t generation = 0;
        esp_err_t error = read_v3_envelope(storage->v3_handle, keys[slot],
                                           FOCUS_V3_KIND_CHECKPOINT,
                                           sizeof(focus_v3_checkpoint_wire_t),
                                           &generation, &payload, &payload_bytes);
        if (error == ESP_ERR_NVS_NOT_FOUND) continue;
        if (error != ESP_OK || payload_bytes != sizeof(focus_v3_checkpoint_wire_t)) {
            corrupt = true;
            heap_caps_free(payload);
            continue;
        }
        focus_v3_checkpoint_wire_t wire;
        memcpy(&wire, payload, sizeof(wire));
        heap_caps_free(payload);
        if (wire.valid > 1U || wire.mode > FOCUS_MODE_TIMED ||
            strnlen(wire.session_id, sizeof(wire.session_id)) >= sizeof(wire.session_id)) {
            corrupt = true;
            continue;
        }
        focus_storage_checkpoint_t decoded = {
            .schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION,
            .generation = generation,
            .valid = wire.valid != 0,
            .mode = (focus_mode_t)wire.mode,
            .planned_seconds = wire.planned_seconds,
            .effective_seconds = wire.effective_seconds,
        };
        memcpy(decoded.session_id, wire.session_id, sizeof(decoded.session_id));
        if (!found || generation_is_newer(generation, newest.generation)) {
            newest = decoded;
            found = true;
        }
    }
    if (!found && corrupt) return ESP_ERR_INVALID_CRC;
    memset(&storage->checkpoint, 0, sizeof(storage->checkpoint));
    storage->checkpoint.schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
    if (found) storage->checkpoint = newest;
    return ESP_OK;
}

static esp_err_t write_blob(focus_storage_t *storage, const char *key, const void *data, size_t size) { esp_err_t error = nvs_set_blob(storage->handle, key, data, size); return error == ESP_OK ? nvs_commit(storage->handle) : error; }
static bool compact_read_u32(const uint8_t **cursor, const uint8_t *end, uint32_t *value) { if ((size_t)(end - *cursor) < sizeof(*value)) return false; memcpy(value, *cursor, sizeof(*value)); *cursor += sizeof(*value); return true; }
static bool compact_read_u16(const uint8_t **cursor, const uint8_t *end, uint16_t *value) { if ((size_t)(end - *cursor) < sizeof(*value)) return false; memcpy(value, *cursor, sizeof(*value)); *cursor += sizeof(*value); return true; }

static void event_key(uint8_t slot, char key[6])
{
    snprintf(key, 6, "ev%02u", (unsigned)slot);
}

static esp_err_t encode_event_payload(const focus_event_record_t *event,
                                      uint8_t **payload,
                                      size_t *payload_bytes)
{
    if (!event || !payload || !payload_bytes || !event->event_seq ||
        !event->session_id[0] ||
        strnlen(event->session_id, sizeof(event->session_id)) >= sizeof(event->session_id)) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t json_bytes = strnlen(event->json, sizeof(event->json));
    if (!json_bytes) return ESP_ERR_INVALID_ARG;
    if (json_bytes >= sizeof(event->json)) return ESP_ERR_INVALID_SIZE;
    size_t total = sizeof(focus_v3_event_wire_t) + json_bytes + 1U;
    uint8_t *encoded = heap_caps_calloc(1, total, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!encoded) return ESP_ERR_NO_MEM;
    focus_v3_event_wire_t wire = {
        .event_seq = event->event_seq,
        .json_bytes = (uint32_t)json_bytes,
    };
    copy_text(wire.session_id, sizeof(wire.session_id), event->session_id);
    memcpy(encoded, &wire, sizeof(wire));
    memcpy(encoded + sizeof(wire), event->json, json_bytes + 1U);
    *payload = encoded;
    *payload_bytes = total;
    return ESP_OK;
}

static esp_err_t decode_event_payload(const uint8_t *payload,
                                      size_t payload_bytes,
                                      focus_event_record_t *event)
{
    if (!payload || !event || payload_bytes < sizeof(focus_v3_event_wire_t) + 2U) {
        return ESP_ERR_INVALID_SIZE;
    }
    focus_v3_event_wire_t wire;
    memcpy(&wire, payload, sizeof(wire));
    if (!wire.event_seq || !wire.json_bytes || wire.json_bytes >= FOCUS_EVENT_JSON_BYTES ||
        strnlen(wire.session_id, sizeof(wire.session_id)) >= sizeof(wire.session_id) ||
        payload_bytes != sizeof(wire) + wire.json_bytes + 1U ||
        payload[sizeof(wire) + wire.json_bytes] != '\0') {
        return ESP_ERR_INVALID_STATE;
    }
    memset(event, 0, sizeof(*event));
    event->event_seq = wire.event_seq;
    memcpy(event->session_id, wire.session_id, sizeof(event->session_id));
    memcpy(event->json, payload + sizeof(wire), wire.json_bytes + 1U);
    return ESP_OK;
}

static esp_err_t read_event_index_slot(focus_storage_t *storage,
                                       const char *key,
                                       focus_v3_event_index_t *index)
{
    uint8_t *payload = NULL;
    size_t payload_bytes = 0;
    uint32_t generation = 0;
    esp_err_t error = read_v3_envelope(storage->v3_handle, key,
                                       FOCUS_V3_KIND_EVENT_INDEX,
                                       sizeof(uint32_t) + FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS *
                                           (sizeof(focus_v3_event_index_wire_t) +
                                            2U * FOCUS_ID_BYTES),
                                       &generation, &payload, &payload_bytes);
    if (error != ESP_OK) return error;
    if (payload_bytes < sizeof(uint32_t)) {
        heap_caps_free(payload);
        return ESP_ERR_INVALID_SIZE;
    }
    uint32_t count = 0;
    memcpy(&count, payload, sizeof(count));
    if (count > FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS) {
        heap_caps_free(payload);
        return ESP_ERR_INVALID_SIZE;
    }
    bool used_native[FOCUS_MAX_PENDING_EVENTS] = {0};
    bool used_legacy[FOCUS_MAX_PENDING_EVENTS] = {0};
    memset(index, 0, sizeof(*index));
    index->generation = generation;
    index->count = count;
    const uint8_t *cursor = payload + sizeof(count);
    const uint8_t *end = payload + payload_bytes;
    for (uint32_t i = 0; i < count; ++i) {
        if ((size_t)(end - cursor) < sizeof(focus_v3_event_index_wire_t)) {
            heap_caps_free(payload);
            return ESP_ERR_INVALID_SIZE;
        }
        focus_v3_event_index_wire_t wire;
        memcpy(&wire, cursor, sizeof(wire));
        cursor += sizeof(wire);
        size_t strings = (size_t)wire.session_bytes + wire.event_bytes;
        if (!wire.session_bytes || wire.session_bytes > FOCUS_ID_BYTES ||
            !wire.event_bytes || wire.event_bytes > FOCUS_ID_BYTES ||
            (size_t)(end - cursor) < strings ||
            cursor[wire.session_bytes - 1U] != '\0' ||
            cursor[strings - 1U] != '\0' ||
            !focus_storage_codec_flags_valid(wire.flags) ||
            !focus_storage_codec_slot_valid(wire.slot, FOCUS_MAX_PENDING_EVENTS) ||
            !wire.event_seq ||
            (i && wire.event_seq <= index->entries[i - 1].event_seq)) {
            heap_caps_free(payload);
            return ESP_ERR_INVALID_STATE;
        }
        focus_storage_event_descriptor_t *entry = &index->entries[i];
        bool legacy_slot = focus_storage_codec_legacy_slot(wire.slot);
        uint8_t ordinal = legacy_slot ?
            focus_storage_codec_legacy_ordinal(wire.slot) : wire.slot;
        if ((legacy_slot ? used_legacy[ordinal] : used_native[ordinal])) {
            heap_caps_free(payload);
            return ESP_ERR_INVALID_STATE;
        }
        entry->slot = wire.slot;
        entry->flags = wire.flags;
        entry->event_seq = wire.event_seq;
        memcpy(entry->content_sha256, wire.content_sha256,
               sizeof(entry->content_sha256));
        memcpy(entry->session_id, cursor, wire.session_bytes);
        cursor += wire.session_bytes;
        memcpy(entry->event_id, cursor, wire.event_bytes);
        cursor += wire.event_bytes;
        if (legacy_slot) used_legacy[ordinal] = true;
        else used_native[ordinal] = true;
    }
    if (cursor != end) {
        heap_caps_free(payload);
        return ESP_ERR_INVALID_SIZE;
    }
    for (uint32_t i = 0; i < count; ++i) {
        for (uint32_t j = i + 1U; j < count; ++j) {
            if (!strcmp(index->entries[i].session_id, index->entries[j].session_id) ||
                !strcmp(index->entries[i].event_id, index->entries[j].event_id)) {
                heap_caps_free(payload);
                return ESP_ERR_INVALID_STATE;
            }
        }
    }
    heap_caps_free(payload);
    return ESP_OK;
}

static esp_err_t write_event_index(focus_storage_t *storage,
                                   const focus_storage_event_descriptor_t *entries,
                                   uint32_t count)
{
    if (count > FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS || (count && !entries)) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t payload_bytes = sizeof(count);
    for (uint32_t i = 0; i < count; ++i) {
        size_t session_bytes = strnlen(entries[i].session_id, FOCUS_ID_BYTES) + 1U;
        size_t event_bytes = strnlen(entries[i].event_id, FOCUS_ID_BYTES) + 1U;
        if (session_bytes > FOCUS_ID_BYTES || event_bytes > FOCUS_ID_BYTES ||
            !focus_storage_codec_slot_valid(entries[i].slot,
                                             FOCUS_MAX_PENDING_EVENTS) ||
            !entries[i].event_seq ||
            entries[i].reserved ||
            !focus_storage_codec_flags_valid(entries[i].flags) ||
            (i && entries[i].event_seq <= entries[i - 1U].event_seq)) {
            return ESP_ERR_INVALID_ARG;
        }
        payload_bytes += sizeof(focus_v3_event_index_wire_t) +
            session_bytes + event_bytes;
    }
    uint8_t *payload = heap_caps_malloc(payload_bytes,
                                        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!payload) return ESP_ERR_NO_MEM;
    uint8_t *cursor = payload;
    memcpy(cursor, &count, sizeof(count));
    cursor += sizeof(count);
    for (uint32_t i = 0; i < count; ++i) {
        size_t session_bytes = strlen(entries[i].session_id) + 1U;
        size_t event_bytes = strlen(entries[i].event_id) + 1U;
        focus_v3_event_index_wire_t wire = {
            .slot = entries[i].slot,
            .flags = entries[i].flags,
            .session_bytes = (uint8_t)session_bytes,
            .event_bytes = (uint8_t)event_bytes,
            .event_seq = entries[i].event_seq,
        };
        memcpy(wire.content_sha256, entries[i].content_sha256,
               sizeof(wire.content_sha256));
        memcpy(cursor, &wire, sizeof(wire));
        cursor += sizeof(wire);
        memcpy(cursor, entries[i].session_id, session_bytes);
        cursor += session_bytes;
        memcpy(cursor, entries[i].event_id, event_bytes);
        cursor += event_bytes;
    }
    uint32_t generation = storage->v3_event_generation + 1U;
    if (!generation) generation = 1;
    const char *key = (generation & 1U) ? FOCUS_V3_EVENT_INDEX_KEY_1 :
        FOCUS_V3_EVENT_INDEX_KEY_0;
    esp_err_t error = write_v3_envelope(storage->v3_handle, key,
                                        FOCUS_V3_KIND_EVENT_INDEX,
                                        generation, payload, payload_bytes);
    heap_caps_free(payload);
    if (error == ESP_OK) storage->v3_event_generation = generation;
    return error;
}

static esp_err_t sort_event_view(focus_storage_t *storage)
{
    focus_event_record_t *record = heap_caps_malloc(
        sizeof(*record), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!record) return ESP_ERR_NO_MEM;
    for (uint32_t i = 1; i < storage->event_count; ++i) {
        *record = storage->events[i];
        uint8_t source = storage->event_sources[i];
        uint8_t slot = storage->event_slots[i];
        uint32_t j = i;
        while (j && storage->events[j - 1].event_seq > record->event_seq) {
            storage->events[j] = storage->events[j - 1];
            storage->event_sources[j] = storage->event_sources[j - 1];
            storage->event_slots[j] = storage->event_slots[j - 1];
            --j;
        }
        storage->events[j] = *record;
        storage->event_sources[j] = source;
        storage->event_slots[j] = slot;
    }
    heap_caps_free(record);
    return ESP_OK;
}

static esp_err_t load_index_event_blobs(
    focus_storage_t *storage,
    const focus_v3_event_index_t *index,
    focus_event_record_t **loaded)
{
    *loaded = NULL;
    size_t allocation = (index->count ? index->count : 1U) * sizeof(**loaded);
    focus_event_record_t *events = heap_caps_calloc(
        1, allocation, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!events) return ESP_ERR_NO_MEM;
    for (uint32_t i = 0; i < index->count; ++i) {
        if (focus_storage_codec_legacy_slot(index->entries[i].slot)) {
            uint8_t ordinal = focus_storage_codec_legacy_ordinal(
                index->entries[i].slot);
            if (ordinal >= storage->legacy_event_count) {
                if (focus_storage_codec_recyclable(index->entries[i].flags)) continue;
                heap_caps_free(events);
                return ESP_ERR_INVALID_STATE;
            }
            events[i] = storage->events[ordinal];
        } else {
            char key[6];
            event_key(index->entries[i].slot, key);
            uint8_t *payload = NULL;
            size_t payload_bytes = 0;
            uint32_t generation = 0;
            esp_err_t error = read_v3_envelope(storage->v3_handle, key,
                                               FOCUS_V3_KIND_EVENT,
                                               sizeof(focus_v3_event_wire_t) +
                                                   FOCUS_EVENT_JSON_BYTES,
                                               &generation, &payload, &payload_bytes);
            if (error != ESP_OK) {
                heap_caps_free(events);
                return error;
            }
            error = decode_event_payload(payload, payload_bytes, &events[i]);
            heap_caps_free(payload);
            if (error != ESP_OK) {
                heap_caps_free(events);
                return error;
            }
        }
        if (!events[i].event_seq &&
            focus_storage_codec_recyclable(index->entries[i].flags)) {
            continue;
        }
        char event_id[FOCUS_ID_BYTES] = {0};
        uint8_t digest[32];
        esp_err_t error = validate_event_json(&events[i], event_id);
        if (error == ESP_OK) event_content_sha256(&events[i], digest);
        if (error != ESP_OK || events[i].event_seq != index->entries[i].event_seq ||
            strcmp(events[i].session_id, index->entries[i].session_id) ||
            strcmp(event_id, index->entries[i].event_id) ||
            memcmp(digest, index->entries[i].content_sha256, sizeof(digest))) {
            heap_caps_free(events);
            return error == ESP_OK ? ESP_ERR_INVALID_STATE : error;
        }
    }
    *loaded = events;
    return ESP_OK;
}

static size_t retained_count_for_index(const focus_v3_event_index_t *index,
                                       uint32_t legacy_event_count)
{
    bool described_legacy[FOCUS_MAX_PENDING_EVENTS] = {0};
    size_t retained = 0;
    for (uint32_t i = 0; i < index->count; ++i) {
        const focus_storage_event_descriptor_t *entry = &index->entries[i];
        if (focus_storage_codec_legacy_slot(entry->slot)) {
            uint8_t ordinal = focus_storage_codec_legacy_ordinal(entry->slot);
            if (ordinal < legacy_event_count) described_legacy[ordinal] = true;
        }
        if (!focus_storage_codec_recyclable(entry->flags)) ++retained;
    }
    for (uint32_t i = 0; i < legacy_event_count; ++i) {
        if (!described_legacy[i]) ++retained;
    }
    return retained;
}

static esp_err_t migrate_legacy_event_descriptors(focus_storage_t *storage)
{
    if (!storage->legacy_event_count) return ESP_OK;
    bool described[FOCUS_MAX_PENDING_EVENTS] = {0};
    focus_storage_event_descriptor_t *next = heap_caps_calloc(
        FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS, sizeof(*next),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return ESP_ERR_NO_MEM;
    uint32_t count = storage->v3_record_count;
    if (count) memcpy(next, storage->v3_records, count * sizeof(next[0]));
    for (uint32_t i = 0; i < count; ++i) {
        if (!focus_storage_codec_legacy_slot(next[i].slot)) continue;
        uint8_t ordinal = focus_storage_codec_legacy_ordinal(next[i].slot);
        if (ordinal >= storage->legacy_event_count) {
            heap_caps_free(next);
            return ESP_ERR_INVALID_STATE;
        }
        described[ordinal] = true;
    }
    bool changed = false;
    for (uint8_t ordinal = 0; ordinal < storage->legacy_event_count; ++ordinal) {
        if (described[ordinal]) continue;
        if (count >= FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS) {
            heap_caps_free(next);
            return ESP_ERR_NO_MEM;
        }
        focus_storage_event_descriptor_t descriptor;
        esp_err_t error = make_event_descriptor(
            &storage->events[ordinal],
            (uint8_t)(FOCUS_STORAGE_LEGACY_SLOT_FLAG | ordinal), 0, &descriptor);
        if (error != ESP_OK) {
            heap_caps_free(next);
            return error;
        }
        for (uint32_t i = 0; i < count; ++i) {
            if (descriptor.event_seq == next[i].event_seq ||
                !strcmp(descriptor.session_id, next[i].session_id) ||
                !strcmp(descriptor.event_id, next[i].event_id)) {
                heap_caps_free(next);
                return ESP_ERR_INVALID_STATE;
            }
        }
        next[count++] = descriptor;
        changed = true;
    }
    if (changed) {
        sort_event_descriptors(next, count);
        esp_err_t error = commit_event_descriptors(storage, next, count);
        heap_caps_free(next);
        return error;
    }
    heap_caps_free(next);
    return ESP_OK;
}

static esp_err_t load_v3_events(focus_storage_t *storage)
{
    const char *keys[2] = {FOCUS_V3_EVENT_INDEX_KEY_0, FOCUS_V3_EVENT_INDEX_KEY_1};
    focus_v3_event_index_t *candidates = heap_caps_calloc(
        2, sizeof(*candidates), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!candidates) return ESP_ERR_NO_MEM;
    bool valid[2] = {false, false};
    bool corrupt = false;
    for (size_t slot = 0; slot < 2; ++slot) {
        esp_err_t error = read_event_index_slot(storage, keys[slot], &candidates[slot]);
        if (error == ESP_ERR_NVS_NOT_FOUND) continue;
        if (error != ESP_OK) {
            corrupt = true;
            ESP_LOGW(TAG, "event index slot %u invalid: %s", (unsigned)slot,
                     esp_err_to_name(error));
            continue;
        }
        valid[slot] = true;
    }
    if (!valid[0] && !valid[1]) {
        heap_caps_free(candidates);
        if (corrupt) return ESP_ERR_INVALID_CRC;
        esp_err_t error = migrate_legacy_event_descriptors(storage);
        if (error != ESP_OK) return error;
        for (uint32_t i = 0; i < storage->legacy_event_count; ++i) {
            storage->event_sources[i] = 2U;
            storage->event_slots[i] =
                (uint8_t)(FOCUS_STORAGE_LEGACY_SLOT_FLAG | i);
        }
        return sort_event_view(storage);
    }
    size_t order[2] = {0, 1};
    if (!valid[0] || (valid[1] && generation_is_newer(candidates[1].generation,
                                                       candidates[0].generation))) {
        order[0] = 1;
        order[1] = 0;
    }
    const focus_v3_event_index_t *chosen = NULL;
    focus_event_record_t *loaded = NULL;
    for (size_t attempt = 0; attempt < 2; ++attempt) {
        size_t slot = order[attempt];
        if (!valid[slot]) continue;
        if (retained_count_for_index(&candidates[slot],
                                     storage->legacy_event_count) >
            FOCUS_MAX_PENDING_EVENTS) {
            corrupt = true;
            continue;
        }
        esp_err_t error = load_index_event_blobs(storage, &candidates[slot], &loaded);
        if (error == ESP_OK) {
            chosen = &candidates[slot];
            break;
        }
        corrupt = true;
        ESP_LOGW(TAG, "event index slot %u references invalid blob: %s",
                 (unsigned)slot, esp_err_to_name(error));
    }
    if (!chosen) {
        heap_caps_free(candidates);
        return corrupt ? ESP_ERR_INVALID_CRC : ESP_ERR_INVALID_STATE;
    }

    /* If the newest index referenced a corrupt/torn blob, the next write must
     * overwrite that non-chosen slot. Advancing from the chosen generation
     * preserves the last known-good index across another power loss. */
    storage->v3_event_generation = chosen->generation;
    storage->v3_record_count = chosen->count;
    if (chosen->count) {
        memcpy(storage->v3_records, chosen->entries,
               chosen->count * sizeof(storage->v3_records[0]));
    }
    uint32_t chosen_count = chosen->count;
    heap_caps_free(candidates);
    for (uint32_t i = 0; i < chosen_count; ++i) {
        bool legacy_descriptor = focus_storage_codec_legacy_slot(
            storage->v3_records[i].slot);
        uint8_t legacy_ordinal = legacy_descriptor ?
            focus_storage_codec_legacy_ordinal(storage->v3_records[i].slot) : 0U;
        for (uint32_t j = 0; j < storage->legacy_event_count; ++j) {
            if (legacy_descriptor && j == legacy_ordinal) continue;
            if (loaded[i].event_seq == storage->events[j].event_seq ||
                !strcmp(loaded[i].session_id, storage->events[j].session_id)) {
                heap_caps_free(loaded);
                return ESP_ERR_INVALID_STATE;
            }
        }
    }

    /* Persist metadata for every old monolithic event before filtering any
     * phone-acked record from the protocol view.  The legacy blob remains
     * immutable until every one of its descriptors reaches both ACKs. */
    esp_err_t error = migrate_legacy_event_descriptors(storage);
    if (error != ESP_OK) {
        heap_caps_free(loaded);
        return error;
    }
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (!focus_storage_codec_legacy_slot(storage->v3_records[i].slot)) continue;
        uint8_t ordinal = focus_storage_codec_legacy_ordinal(
            storage->v3_records[i].slot);
        if (ordinal < storage->legacy_event_count) {
            storage->event_sources[ordinal] = 2U;
            storage->event_slots[ordinal] = storage->v3_records[i].slot;
        }
    }

    /* Compact old events first, then append visible native records.  This
     * avoids transiently overflowing the 20-record protocol view when some
     * retained events have already been phone-acked. */
    uint32_t visible = 0;
    for (uint32_t i = 0; i < storage->legacy_event_count; ++i) {
        bool keep = true;
        for (uint32_t j = 0; j < storage->v3_record_count; ++j) {
            if (storage->v3_records[j].slot ==
                (uint8_t)(FOCUS_STORAGE_LEGACY_SLOT_FLAG | i)) {
                keep = focus_storage_codec_protocol_visible(
                    storage->v3_records[j].flags);
                break;
            }
        }
        if (!keep) continue;
        if (visible != i) {
            storage->events[visible] = storage->events[i];
            storage->event_sources[visible] = storage->event_sources[i];
            storage->event_slots[visible] = storage->event_slots[i];
        }
        ++visible;
    }
    storage->event_count = visible;
    for (uint32_t i = 0; i < chosen_count; ++i) {
        if (!loaded[i].event_seq) continue;
        const focus_storage_event_descriptor_t *descriptor = NULL;
        for (uint32_t j = 0; j < storage->v3_record_count; ++j) {
            if (storage->v3_records[j].event_seq == loaded[i].event_seq &&
                !strcmp(storage->v3_records[j].session_id,
                        loaded[i].session_id)) {
                descriptor = &storage->v3_records[j];
                break;
            }
        }
        if (!descriptor) {
            heap_caps_free(loaded);
            return ESP_ERR_INVALID_STATE;
        }
        if (focus_storage_codec_legacy_slot(descriptor->slot) ||
            !focus_storage_codec_protocol_visible(descriptor->flags)) {
            continue;
        }
        if (storage->event_count >= FOCUS_MAX_PENDING_EVENTS) {
            heap_caps_free(loaded);
            return ESP_ERR_NO_MEM;
        }
        uint32_t target = storage->event_count++;
        storage->events[target] = loaded[i];
        storage->event_sources[target] = 1U;
        storage->event_slots[target] = descriptor->slot;
    }
    heap_caps_free(loaded);
    error = sort_event_view(storage);
    if (error != ESP_OK) return error;
    for (uint32_t i = 1; i < storage->event_count; ++i) {
        if (storage->events[i].event_seq == storage->events[i - 1].event_seq) {
            return ESP_ERR_INVALID_STATE;
        }
    }
    for (uint32_t i = 0; i < storage->event_count; ++i) {
        for (uint32_t j = i + 1U; j < storage->event_count; ++j) {
            if (!strcmp(storage->events[i].session_id, storage->events[j].session_id)) {
                return ESP_ERR_INVALID_STATE;
            }
        }
    }
    return ESP_OK;
}

static esp_err_t load_compact_events(focus_storage_t *storage) {
    size_t size = 0;
    esp_err_t error = nvs_get_blob(storage->handle, FOCUS_EVENTS_KEY, NULL, &size);
    if (error != ESP_OK) return error;
    const size_t maximum = 8u + FOCUS_MAX_PENDING_EVENTS * (8u + FOCUS_ID_BYTES + FOCUS_EVENT_JSON_BYTES);
    if (size < 8u) return ESP_ERR_NOT_SUPPORTED;
    if (size > maximum) return ESP_ERR_INVALID_SIZE;
    uint8_t *data = heap_caps_malloc(size, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!data) return ESP_ERR_NO_MEM;
    error = nvs_get_blob(storage->handle, FOCUS_EVENTS_KEY, data, &size);
    if (error != ESP_OK) { heap_caps_free(data); return error; }
    const uint8_t *cursor = data; const uint8_t *end = data + size; uint32_t magic = 0, count = 0;
    if (!compact_read_u32(&cursor, end, &magic) || magic != FOCUS_EVENTS_V2_MAGIC) error = ESP_ERR_NOT_SUPPORTED;
    else if (!compact_read_u32(&cursor, end, &count) || count > FOCUS_MAX_PENDING_EVENTS) error = ESP_ERR_INVALID_STATE;
    for (uint32_t i = 0; error == ESP_OK && i < count; i++) {
        uint32_t event_seq = 0; uint16_t session_bytes = 0, json_bytes = 0;
        if (!compact_read_u32(&cursor, end, &event_seq) || !compact_read_u16(&cursor, end, &session_bytes) || !compact_read_u16(&cursor, end, &json_bytes) || session_bytes == 0 || session_bytes > FOCUS_ID_BYTES || json_bytes == 0 || json_bytes > FOCUS_EVENT_JSON_BYTES || (size_t)(end - cursor) < (size_t)session_bytes + json_bytes || cursor[session_bytes - 1] != 0 || cursor[session_bytes + json_bytes - 1] != 0) { error = ESP_ERR_INVALID_STATE; break; }
        storage->events[i].event_seq = event_seq; memcpy(storage->events[i].session_id, cursor, session_bytes); cursor += session_bytes; memcpy(storage->events[i].json, cursor, json_bytes); cursor += json_bytes;
    }
    if (error == ESP_OK && cursor != end) error = ESP_ERR_INVALID_SIZE;
    if (error == ESP_OK) storage->event_count = count;
    heap_caps_free(data); return error;
}

static esp_err_t load_legacy_event_at(const focus_storage_t *storage,
                                      uint8_t ordinal,
                                      focus_event_record_t *event)
{
    if (!storage || !event || ordinal >= FOCUS_MAX_PENDING_EVENTS) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t size = 0;
    esp_err_t error = nvs_get_blob(storage->handle, FOCUS_EVENTS_KEY, NULL, &size);
    if (error != ESP_OK) return error;
    const size_t compact_maximum = 8U + FOCUS_MAX_PENDING_EVENTS *
        (8U + FOCUS_ID_BYTES + FOCUS_EVENT_JSON_BYTES);
    const size_t maximum = sizeof(focus_event_blob_t) > compact_maximum ?
        sizeof(focus_event_blob_t) : compact_maximum;
    if (size < sizeof(uint32_t) || size > maximum) return ESP_ERR_INVALID_SIZE;
    uint8_t *data = heap_caps_malloc(size, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!data) return ESP_ERR_NO_MEM;
    error = nvs_get_blob(storage->handle, FOCUS_EVENTS_KEY, data, &size);
    if (error != ESP_OK) {
        heap_caps_free(data);
        return error;
    }

    uint32_t first = 0;
    memcpy(&first, data, sizeof(first));
    if (first == FOCUS_EVENTS_V2_MAGIC) {
        const uint8_t *cursor = data;
        const uint8_t *end = data + size;
        uint32_t magic = 0;
        uint32_t count = 0;
        if (!compact_read_u32(&cursor, end, &magic) ||
            !compact_read_u32(&cursor, end, &count) ||
            count > FOCUS_MAX_PENDING_EVENTS || ordinal >= count) {
            error = ESP_ERR_INVALID_STATE;
        }
        for (uint32_t i = 0; error == ESP_OK && i < count; ++i) {
            uint32_t event_seq = 0;
            uint16_t session_bytes = 0;
            uint16_t json_bytes = 0;
            if (!compact_read_u32(&cursor, end, &event_seq) ||
                !compact_read_u16(&cursor, end, &session_bytes) ||
                !compact_read_u16(&cursor, end, &json_bytes) ||
                !event_seq || !session_bytes || session_bytes > FOCUS_ID_BYTES ||
                !json_bytes || json_bytes > FOCUS_EVENT_JSON_BYTES ||
                (size_t)(end - cursor) < (size_t)session_bytes + json_bytes ||
                cursor[session_bytes - 1U] != '\0' ||
                cursor[session_bytes + json_bytes - 1U] != '\0') {
                error = ESP_ERR_INVALID_STATE;
                break;
            }
            if (i == ordinal) {
                memset(event, 0, sizeof(*event));
                event->event_seq = event_seq;
                memcpy(event->session_id, cursor, session_bytes);
                memcpy(event->json, cursor + session_bytes, json_bytes);
            }
            cursor += (size_t)session_bytes + json_bytes;
        }
        if (error == ESP_OK && cursor != end) error = ESP_ERR_INVALID_SIZE;
    } else {
        uint32_t count = first;
        size_t required = offsetof(focus_event_blob_t, items) +
            (size_t)count * sizeof(focus_event_record_t);
        if (count > FOCUS_MAX_PENDING_EVENTS || ordinal >= count ||
            size < required || size > sizeof(focus_event_blob_t)) {
            error = ESP_ERR_INVALID_STATE;
        } else {
            memcpy(event, data + offsetof(focus_event_blob_t, items) +
                       (size_t)ordinal * sizeof(*event),
                   sizeof(*event));
        }
    }
    heap_caps_free(data);
    if (error != ESP_OK) return error;
    char event_id[FOCUS_ID_BYTES];
    return validate_event_json(event, event_id);
}

static esp_err_t load_event_for_descriptor(
    const focus_storage_t *storage,
    const focus_storage_event_descriptor_t *descriptor,
    focus_event_record_t *event)
{
    esp_err_t error;
    if (focus_storage_codec_legacy_slot(descriptor->slot)) {
        error = load_legacy_event_at(
            storage, focus_storage_codec_legacy_ordinal(descriptor->slot), event);
    } else {
        char key[6];
        event_key(descriptor->slot, key);
        uint8_t *payload = NULL;
        size_t payload_bytes = 0;
        uint32_t generation = 0;
        error = read_v3_envelope(storage->v3_handle, key, FOCUS_V3_KIND_EVENT,
                                 sizeof(focus_v3_event_wire_t) +
                                     FOCUS_EVENT_JSON_BYTES,
                                 &generation, &payload, &payload_bytes);
        if (error == ESP_OK) {
            error = decode_event_payload(payload, payload_bytes, event);
        }
        heap_caps_free(payload);
    }
    if (error != ESP_OK) return error;
    char event_id[FOCUS_ID_BYTES] = {0};
    uint8_t digest[32];
    error = validate_event_json(event, event_id);
    if (error == ESP_OK) event_content_sha256(event, digest);
    if (error != ESP_OK || event->event_seq != descriptor->event_seq ||
        strcmp(event->session_id, descriptor->session_id) ||
        strcmp(event_id, descriptor->event_id) ||
        memcmp(digest, descriptor->content_sha256, sizeof(digest))) {
        return error == ESP_OK ? ESP_ERR_INVALID_STATE : error;
    }
    return ESP_OK;
}

static void scan_event_orphans(focus_storage_t *storage)
{
    bool referenced[FOCUS_MAX_PENDING_EVENTS] = {0};
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (storage->v3_records[i].slot < FOCUS_MAX_PENDING_EVENTS) {
            referenced[storage->v3_records[i].slot] = true;
        }
    }
    for (uint8_t slot = 0; slot < FOCUS_MAX_PENDING_EVENTS; ++slot) {
        if (referenced[slot]) continue;
        char key[6];
        event_key(slot, key);
        size_t bytes = 0;
        esp_err_t error = nvs_get_blob(storage->v3_handle, key, NULL, &bytes);
        if (error == ESP_OK) {
            ESP_LOGW(TAG, "ignored orphan event slot %s (%u bytes); next append may overwrite",
                     key, (unsigned)bytes);
        }
    }
}

static esp_err_t initialize_v3_namespace(focus_storage_t *storage)
{
    esp_err_t error = nvs_open_from_partition(FOCUS_PARTITION, FOCUS_V3_NAMESPACE,
                                              NVS_READWRITE, &storage->v3_handle);
    if (error != ESP_OK) return error;
    uint32_t schema = 0;
    error = nvs_get_u32(storage->v3_handle, "schema", &schema);
    if (error == ESP_ERR_NVS_NOT_FOUND) {
        error = nvs_set_u32(storage->v3_handle, "schema", FOCUS_STORAGE_V3_SCHEMA_VERSION);
        if (error == ESP_OK) error = nvs_commit(storage->v3_handle);
    } else if (error == ESP_OK && schema != FOCUS_STORAGE_V3_SCHEMA_VERSION) {
        error = ESP_ERR_INVALID_VERSION;
    }
    if (error != ESP_OK) return error;
    error = load_session_record(storage);
    if (error != ESP_OK) return error;
    if (focus_storage_codec_needs_migrated_boot(
            storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN,
            storage->session_record.clock_quality == FOCUS_STORAGE_CLOCK_UNKNOWN,
            storage->session_record.boot_id_source,
            storage->session_record.event_id)) {
        bool derived = focus_archive_derive_migration_boot_id(
            storage->session_record.event_id,
            storage->session_record.boot_id);
        if (!derived) {
            return ESP_ERR_INVALID_STATE;
        }
        storage->session_record.boot_id_source =
            FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID;
        error = save_session_record(storage, &storage->session_record);
        focus_storage_migration_outcome_t outcome =
            focus_storage_codec_migration_outcome(derived, error == ESP_OK);
        if (outcome == FOCUS_STORAGE_MIGRATION_BLOCKED) {
            return ESP_ERR_INVALID_STATE;
        }
        if (outcome == FOCUS_STORAGE_MIGRATION_VOLATILE) {
            /* The deterministic identity is already usable in RAM. A full
             * NVS must not make an installed frozen result unbootable; the
             * same eventId will derive the same value on every restart. */
            ESP_LOGW(TAG, "session boot migration persistence deferred: %s",
                     esp_err_to_name(error));
        }
        error = ESP_OK;
    }
    error = load_checkpoint_record(storage);
    if (error != ESP_OK) return error;
    error = load_v3_events(storage);
    if (error != ESP_OK) return error;
    error = finish_retiring_events(storage);
    if (error != ESP_OK) {
        ESP_LOGW(TAG, "retiring event cleanup deferred: %s", esp_err_to_name(error));
    }
    scan_event_orphans(storage);
    return ESP_OK;
}
static void append_char(char **cursor, size_t *left, char value) { if (*left > 1) { **cursor = value; (*cursor)++; (*left)--; **cursor = 0; } }
static void append_text(char **cursor, size_t *left, const char *value) {
    while (value && *value) append_char(cursor, left, *value++);
}
static void append_json_escaped(char **cursor, size_t *left, const char *value) {
    while (value && *value) { unsigned char c = (unsigned char)*value++; if (c == '"' || c == '\\') { append_char(cursor, left, '\\'); append_char(cursor, left, (char)c); } else if (c == '\n') { append_char(cursor, left, '\\'); append_char(cursor, left, 'n'); } else append_char(cursor, left, (char)c); }
}
static void append_json_string(char **cursor, size_t *left, const char *value) { append_char(cursor, left, '"'); append_json_escaped(cursor, left, value); append_char(cursor, left, '"'); }
static void append_task_json(char **cursor, size_t *left, const focus_task_t *task) {
    char number[128]; append_char(cursor, left, '{');
    append_text(cursor, left, "\"occurrenceId\":"); append_json_string(cursor, left, task->occurrence_id);
    append_text(cursor, left, ",\"nodeId\":"); append_json_string(cursor, left, task->task_id);
    append_text(cursor, left, ",\"title\":"); append_json_string(cursor, left, task->title);
    append_text(cursor, left, ",\"listName\":"); append_json_string(cursor, left, task->list_name);
    append_text(cursor, left, ",\"ancestorPath\":"); append_json_string(cursor, left, task->ancestor_path);
    snprintf(number, sizeof(number), ",\"priority\":%ld,\"completed\":%s,\"taskRevision\":%lld,\"completionVersion\":%lld", (long)task->priority, task->completed ? "true" : "false", (long long)task->task_revision, (long long)task->completion_version); append_text(cursor, left, number);
    append_text(cursor, left, ",\"scheduledDate\":"); append_json_string(cursor, left, task->scheduled_date);
    append_text(cursor, left, ",\"lockRequired\":"); append_text(cursor, left, task->lock_required ? "true" : "false");
    append_text(cursor, left, ",\"projectId\":"); append_json_string(cursor, left, task->project_id);
    append_text(cursor, left, ",\"companionId\":"); append_json_string(cursor, left, task->companion_id);
    append_text(cursor, left, ",\"voyageGoalId\":"); append_json_string(cursor, left, task->voyage_goal_id);
    snprintf(number, sizeof(number), ",\"plannedMinutes\":%u}", (unsigned)task->planned_minutes); append_text(cursor, left, number);
}
static esp_err_t make_queue_json(const focus_task_t *tasks, size_t count, char *json, size_t capacity, size_t *used) {
    if (count > FOCUS_MAX_TASKS || !capacity) return ESP_ERR_INVALID_ARG;
    char *cursor = json; size_t left = capacity; append_char(&cursor, &left, '[');
    for (size_t i = 0; i < count; i++) { if (i) append_char(&cursor, &left, ','); append_task_json(&cursor, &left, &tasks[i]); }
    append_char(&cursor, &left, ']'); if (left <= 1 || cursor - json > FOCUS_MAX_QUEUE_JSON_BYTES) return ESP_ERR_NO_MEM; *used = (size_t)(cursor - json); return ESP_OK;
}
esp_err_t focus_storage_init(focus_storage_t *storage) {
    ESP_LOGI(TAG, "INIT nvs_begin");
    ESP_LOGI(TAG, "INIT storage_clear_begin bytes=%u", (unsigned)sizeof(*storage));
    memset(storage, 0, sizeof(*storage));
    ESP_LOGI(TAG, "INIT storage_clear_done");
    storage->schema = FOCUS_SCHEMA; storage->epoch = 1;
    focus_storage_uuid(storage->boot_id, sizeof(storage->boot_id));
    if (!storage->boot_id[0]) return ESP_FAIL;
    ESP_LOGI(TAG, "INIT storage_identity_begin");
    copy_text(storage->device_id, sizeof(storage->device_id), FOCUS_DEVICE_ID); copy_text(storage->world_id, sizeof(storage->world_id), FOCUS_WORLD_ID);
    ESP_LOGI(TAG, "INIT storage_identity_done");
    ESP_LOGI(TAG, "INIT nvs_call_begin partition=%s", FOCUS_PARTITION);
    esp_err_t error = nvs_flash_init_partition(FOCUS_PARTITION);
    ESP_LOGI(TAG, "INIT nvs_call_return error=%s", esp_err_to_name(error));
    /* Never erase user sessions to recover a full or incompatible partition. */
    if (error != ESP_OK) return error;
    ESP_LOGI(TAG, "INIT nvs_partition_done");
    error = nvs_open_from_partition(FOCUS_PARTITION, "focus_v1", NVS_READWRITE, &storage->handle); if (error != ESP_OK) return error;
    ESP_LOGI(TAG, "INIT nvs_open_done");
    uint32_t schema = 0; error = nvs_get_u32(storage->handle, "schema", &schema);
    if (error == ESP_ERR_NVS_NOT_FOUND) {
        focus_storage_uuid(storage->device_id, sizeof(storage->device_id));
        focus_storage_uuid(storage->world_id, sizeof(storage->world_id));
        storage->state.ui_state = FOCUS_STATE_SETUP;
        storage->state.mode = FOCUS_MODE_TIMED;
        storage->state.minutes = FOCUS_DEFAULT_MINUTES;
        storage->state.planned_seconds = FOCUS_DEFAULT_MINUTES * 60u;
        storage->state.selected_task = -1;
        storage->state.next_event_seq = 1;
        focus_legacy_state_v1_t legacy = legacy_state_from_runtime(&storage->state);
        error = nvs_set_u32(storage->handle, "schema", storage->schema);
        if (error == ESP_OK) error = nvs_set_str(storage->handle, "device_id", storage->device_id);
        if (error == ESP_OK) error = nvs_set_str(storage->handle, "world_id", storage->world_id);
        if (error == ESP_OK) error = nvs_set_u32(storage->handle, "epoch", storage->epoch);
        if (error == ESP_OK) error = write_blob(storage, "state", &legacy, sizeof(legacy));
        if (error == ESP_OK) error = initialize_v3_namespace(storage);
        if (error == ESP_OK) storage->ready = true;
        return error;
    }
    if (error != ESP_OK || schema != FOCUS_SCHEMA) return ESP_ERR_INVALID_STATE;
    size_t identity_size = sizeof(storage->device_id);
    error = nvs_get_str(storage->handle, "device_id", storage->device_id, &identity_size);
    if (error != ESP_OK) return error;
    identity_size = sizeof(storage->world_id);
    error = nvs_get_str(storage->handle, "world_id", storage->world_id, &identity_size);
    if (error != ESP_OK) return error;
    error = nvs_get_u32(storage->handle, "epoch", &storage->epoch);
    if (error != ESP_OK) return error;
    focus_legacy_state_v1_t legacy_state;
    size_t size = sizeof(legacy_state);
    error = nvs_get_blob(storage->handle, "state", &legacy_state, &size);
    if (error != ESP_OK || size != sizeof(legacy_state)) return ESP_ERR_INVALID_STATE;
    error = validate_legacy_state(&legacy_state);
    if (error != ESP_OK) return error;
    runtime_state_from_legacy(&storage->state, &legacy_state);
    size = sizeof(storage->queue_json); error = nvs_get_blob(storage->handle, "queue", storage->queue_json, &size); if (error == ESP_OK) storage->queue_bytes = size ? size - 1 : 0; else if (error != ESP_ERR_NVS_NOT_FOUND) return error;
    /* New transactional queues are one durable blob, including revision/hash.
     * Load before recovery so the active session keeps its original source. */
    size=0; error=nvs_get_blob(storage->handle,"qbundle",NULL,&size);
    if(error==ESP_OK) {
        if(!size||size>40000)return ESP_ERR_INVALID_SIZE;
        char *blob=heap_caps_malloc(size,MALLOC_CAP_SPIRAM|MALLOC_CAP_8BIT);
        if(!blob)return ESP_ERR_NO_MEM;
        error=nvs_get_blob(storage->handle,"qbundle",blob,&size);
        cJSON *bundle=error==ESP_OK?cJSON_ParseWithLength(blob,size):NULL;
        const cJSON *items=cJSON_GetObjectItemCaseSensitive(bundle,"items");
        char *raw=cJSON_IsArray(items)?cJSON_PrintUnformatted(items):NULL;
        if(error==ESP_OK)error=raw?focus_storage_set_queue_json(storage,raw):ESP_ERR_INVALID_STATE;
        free(raw);cJSON_Delete(bundle);heap_caps_free(blob);if(error!=ESP_OK)return error;
    } else if(error!=ESP_ERR_NVS_NOT_FOUND)return error;
    error = load_compact_events(storage);
    if (error == ESP_ERR_NVS_NOT_FOUND || error == ESP_ERR_NOT_SUPPORTED) {
        focus_event_blob_t *events = heap_caps_calloc(1, sizeof(*events), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
        if (!events) return ESP_ERR_NO_MEM;
        size = sizeof(*events); error = nvs_get_blob(storage->handle, "events", events, &size);
        if (error == ESP_OK) {
            size_t required = offsetof(focus_event_blob_t, items) +
                (size_t)events->count * sizeof(events->items[0]);
            if (size < sizeof(events->count) ||
                events->count > FOCUS_MAX_PENDING_EVENTS || size < required ||
                size > sizeof(*events)) {
                heap_caps_free(events);
                return ESP_ERR_INVALID_SIZE;
            }
            for (uint32_t i = 0; i < events->count; ++i) {
                char event_id[FOCUS_ID_BYTES];
                error = validate_event_json(&events->items[i], event_id);
                if (error != ESP_OK) {
                    heap_caps_free(events);
                    return error;
                }
            }
            storage->event_count = events->count;
            memcpy(storage->events, events->items,
                   events->count * sizeof(storage->events[0]));
        } else if (error != ESP_ERR_NVS_NOT_FOUND) {
            heap_caps_free(events);
            return error;
        }
        heap_caps_free(events);
    } else if (error != ESP_OK) return error;
    storage->legacy_event_count = storage->event_count;
    error = initialize_v3_namespace(storage);
    if (error != ESP_OK) return error;
    storage->ready = true;
    return ESP_OK;
}
esp_err_t focus_storage_save_queue(focus_storage_t *storage, const focus_task_t *tasks, size_t count) { size_t used = 0; esp_err_t error = make_queue_json(tasks, count, storage->queue_json, sizeof(storage->queue_json), &used); if (error != ESP_OK) return error; error = nvs_set_blob(storage->handle, "queue", storage->queue_json, used + 1); if (error == ESP_OK) error = nvs_commit(storage->handle); if (error == ESP_OK) storage->queue_bytes = used; return error; }
static void json_display_text(const cJSON *object, const char *name, char *out, size_t size) {
    const cJSON *v = cJSON_GetObjectItemCaseSensitive(object, name);
    copy_text(out, size, cJSON_IsString(v) ? v->valuestring : "");
    /* A display truncation must end at a complete UTF-8 codepoint. */
    size_t n = strlen(out);
    if (cJSON_IsString(v) && strlen(v->valuestring) >= size) {
        while (n && ((unsigned char)out[n - 1] & 0xc0) == 0x80) n--;
        if (n && (unsigned char)out[n - 1] >= 0xc0) n--;
        out[n] = 0;
    }
}
esp_err_t focus_storage_load_queue(const focus_storage_t *storage, focus_task_t *tasks, size_t capacity, size_t *count) {
    *count = 0;
    if (!storage->queue_bytes) return ESP_OK;
    cJSON *items = cJSON_Parse(storage->queue_json);
    if (!cJSON_IsArray(items) || cJSON_GetArraySize(items) > capacity) { cJSON_Delete(items); return ESP_ERR_INVALID_SIZE; }
    cJSON *item;
    cJSON_ArrayForEach(item, items) {
        focus_task_t *task = &tasks[(*count)++]; memset(task, 0, sizeof(*task));
        json_display_text(item,"occurrenceId",task->occurrence_id,sizeof(task->occurrence_id));
        json_display_text(item,"nodeId",task->task_id,sizeof(task->task_id));
        json_display_text(item,"title",task->title,sizeof(task->title));
        json_display_text(item,"listName",task->list_name,sizeof(task->list_name));
        json_display_text(item,"ancestorPath",task->ancestor_path,sizeof(task->ancestor_path));
        json_display_text(item,"scheduledDate",task->scheduled_date,sizeof(task->scheduled_date));
        json_display_text(item,"projectId",task->project_id,sizeof(task->project_id));
        json_display_text(item,"companionId",task->companion_id,sizeof(task->companion_id));
        json_display_text(item,"voyageGoalId",task->voyage_goal_id,sizeof(task->voyage_goal_id));
        const cJSON *v = cJSON_GetObjectItemCaseSensitive(item,"taskRevision"); task->task_revision = cJSON_IsNumber(v) ? (int64_t)v->valuedouble : 0;
        v = cJSON_GetObjectItemCaseSensitive(item,"completionVersion"); task->completion_version = cJSON_IsNumber(v) ? (int64_t)v->valuedouble : 0;
        v = cJSON_GetObjectItemCaseSensitive(item,"priority"); task->priority = cJSON_IsNumber(v) ? v->valueint : 0;
        v = cJSON_GetObjectItemCaseSensitive(item,"plannedMinutes"); task->planned_minutes = cJSON_IsNumber(v) ? v->valueint : 25;
        task->completed = cJSON_IsTrue(cJSON_GetObjectItemCaseSensitive(item,"completed"));
        task->lock_required = cJSON_IsTrue(cJSON_GetObjectItemCaseSensitive(item,"lockRequired"));
    }
    cJSON_Delete(items); return ESP_OK;
}
esp_err_t focus_storage_set_queue_json(focus_storage_t *storage, const char *json) {
    size_t n = strlen(json);
    if (n > FOCUS_MAX_QUEUE_JSON_BYTES) return ESP_ERR_INVALID_SIZE;
    memcpy(storage->queue_json,json,n+1); storage->queue_bytes=n; return ESP_OK;
}

esp_err_t focus_storage_capture_raw_task_json(const focus_storage_t *storage,
                                              const char *occurrence_id,
                                              char *out,
                                              size_t capacity,
                                              size_t *required)
{
    if (!storage || !occurrence_id || !occurrence_id[0] || !required) {
        return ESP_ERR_INVALID_ARG;
    }
    *required = 0;
    cJSON *queue = cJSON_ParseWithLength(storage->queue_json, storage->queue_bytes);
    if (!cJSON_IsArray(queue)) {
        cJSON_Delete(queue);
        return ESP_ERR_INVALID_STATE;
    }
    const cJSON *match = NULL;
    const cJSON *item = NULL;
    cJSON_ArrayForEach(item, queue) {
        const cJSON *id = cJSON_GetObjectItemCaseSensitive(item, "occurrenceId");
        if (cJSON_IsString(id) && !strcmp(id->valuestring, occurrence_id)) {
            match = item;
            break;
        }
    }
    if (!match) {
        cJSON_Delete(queue);
        return ESP_ERR_NOT_FOUND;
    }
    char *encoded = cJSON_PrintUnformatted(match);
    cJSON_Delete(queue);
    if (!encoded) return ESP_ERR_NO_MEM;
    size_t bytes = strlen(encoded) + 1U;
    *required = bytes;
    if (bytes > FOCUS_STORAGE_RAW_TASK_JSON_BYTES) {
        free(encoded);
        return ESP_ERR_INVALID_SIZE;
    }
    if (out) {
        if (capacity < bytes) {
            free(encoded);
            return ESP_ERR_INVALID_SIZE;
        }
        memcpy(out, encoded, bytes);
    }
    free(encoded);
    return ESP_OK;
}

static uint32_t v3_event_count(const focus_storage_t *storage)
{
    uint32_t count = 0;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (!focus_storage_codec_legacy_slot(storage->v3_records[i].slot)) ++count;
    }
    return count;
}

size_t focus_storage_retained_event_count(const focus_storage_t *storage)
{
    if (!storage) return 0U;
    size_t retained = v3_event_count(storage);
    size_t described_legacy = 0;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (!focus_storage_codec_legacy_slot(storage->v3_records[i].slot)) continue;
        ++described_legacy;
        if (!focus_storage_codec_recyclable(storage->v3_records[i].flags)) ++retained;
    }
    if (storage->legacy_event_count > described_legacy) {
        retained += storage->legacy_event_count - described_legacy;
    }
    return retained;
}

static size_t session_blob_bytes(size_t raw_task_json_bytes)
{
    return sizeof(focus_v3_envelope_t) + sizeof(focus_v3_session_wire_t) +
        (raw_task_json_bytes ? raw_task_json_bytes + 1U : 0U);
}

static size_t checkpoint_blob_bytes(void)
{
    return sizeof(focus_v3_envelope_t) + sizeof(focus_v3_checkpoint_wire_t);
}

static size_t event_blob_bytes(size_t event_json_bytes)
{
    return sizeof(focus_v3_envelope_t) + sizeof(focus_v3_event_wire_t) +
        event_json_bytes + 1U;
}

static size_t event_index_blob_bytes(uint32_t count)
{
    return focus_storage_codec_event_index_blob_bytes(count, FOCUS_ID_BYTES);
}

/* External writers (queue bundles and completion slots) must never consume
 * the entries needed to durably acknowledge and reclaim an existing record.
 * nvs_get_stats() already withholds one physical NVS page; this is the
 * transaction-specific headroom above that GC reserve.  It covers the flags
 * index, a second cleanup index, the largest ACK history blob, and one
 * completion-record rewrite. */
static size_t completion_rewrite_entries(void)
{
    const size_t completion_rewrite_bytes = 1088U;
    return focus_storage_blob_entries(completion_rewrite_bytes);
}

static size_t reclaim_headroom_entries_for_count(
    const focus_storage_t *storage,
    uint32_t count)
{
    /* A completion request needs one durable receipt rewrite and one durable
     * archiveAck rewrite before its slot can ever become reusable. */
    return focus_storage_codec_reclaim_headroom_entries(
        count, FOCUS_ID_BYTES, storage && storage->legacy_event_count != 0U,
        1088U, 256U);
}

static size_t reclaim_headroom_entries(const focus_storage_t *storage)
{
    return reclaim_headroom_entries_for_count(
        storage, storage ? storage->v3_record_count : 0U);
}

typedef struct {
    bool rewrite_index;
    bool erase_legacy_blob;
    uint32_t kept_count;
} focus_event_cleanup_capacity_plan_t;

typedef struct {
    focus_event_cleanup_capacity_plan_t immediate;
    focus_event_cleanup_capacity_plan_t deferred;
} focus_event_cleanup_capacity_stages_t;

static bool event_descriptor_is_frozen_pin(
    const focus_storage_t *storage,
    const focus_storage_event_descriptor_t *descriptor);

static focus_event_cleanup_capacity_plan_t event_cleanup_capacity_plan(
    const focus_storage_t *storage,
    const focus_storage_event_descriptor_t *entries,
    uint32_t count,
    bool respect_pins)
{
    bool legacy_seen[FOCUS_MAX_PENDING_EVENTS] = {0};
    bool all_legacy_recyclable = storage->legacy_event_count != 0;
    for (uint32_t i = 0; i < count; ++i) {
        const focus_storage_event_descriptor_t *entry = &entries[i];
        bool recyclable = focus_storage_codec_can_recycle(
            entry->flags,
            respect_pins && event_descriptor_is_frozen_pin(storage, entry));
        if (!focus_storage_codec_legacy_slot(entry->slot)) continue;
        uint8_t ordinal = focus_storage_codec_legacy_ordinal(entry->slot);
        if (ordinal >= storage->legacy_event_count) {
            if (storage->legacy_event_count) all_legacy_recyclable = false;
            continue;
        }
        legacy_seen[ordinal] = true;
        if (!recyclable) all_legacy_recyclable = false;
    }
    for (uint32_t i = 0; i < storage->legacy_event_count; ++i) {
        if (!legacy_seen[i]) all_legacy_recyclable = false;
    }
    focus_event_cleanup_capacity_plan_t plan = {
        .erase_legacy_blob = all_legacy_recyclable,
    };
    for (uint32_t i = 0; i < count; ++i) {
        const focus_storage_event_descriptor_t *entry = &entries[i];
        bool legacy = focus_storage_codec_legacy_slot(entry->slot);
        bool recyclable = focus_storage_codec_can_recycle(
            entry->flags,
            respect_pins && event_descriptor_is_frozen_pin(storage, entry));
        bool remove = recyclable &&
            (!legacy || !storage->legacy_event_count || all_legacy_recyclable);
        if (!remove) ++plan.kept_count;
    }
    plan.rewrite_index = plan.kept_count != count;
    return plan;
}

static focus_event_cleanup_capacity_stages_t event_cleanup_capacity_stages(
    const focus_storage_t *storage,
    const focus_storage_event_descriptor_t *entries,
    uint32_t count)
{
    focus_event_cleanup_capacity_stages_t stages = {
        .immediate = event_cleanup_capacity_plan(
            storage, entries, count, true),
        .deferred = event_cleanup_capacity_plan(
            storage, entries, count, false),
    };
    return stages;
}

static size_t pending_retiring_cleanup_entries(const focus_storage_t *storage)
{
    focus_event_cleanup_capacity_stages_t stages =
        event_cleanup_capacity_stages(
            storage, storage->v3_records, storage->v3_record_count);
    bool immediate_write = stages.immediate.kept_count !=
        storage->v3_record_count;
    bool deferred_write = stages.deferred.kept_count !=
        stages.immediate.kept_count;
    return focus_storage_codec_metadata_staged_entries(
        0, false,
        event_index_blob_bytes(stages.immediate.kept_count), immediate_write,
        event_index_blob_bytes(stages.deferred.kept_count), deferred_write,
        (stages.immediate.erase_legacy_blob ||
         stages.deferred.erase_legacy_blob) ? 1U : 0U);
}

static esp_err_t capacity_for_transaction(focus_storage_t *storage,
                                          size_t raw_task_json_bytes,
                                          size_t event_json_bytes,
                                          bool include_active_write,
                                          bool require_free_event_slot,
                                          focus_storage_capacity_t *capacity)
{
    if (!storage || !capacity || raw_task_json_bytes > FOCUS_MAX_QUEUE_JSON_BYTES ||
        event_json_bytes > FOCUS_EVENT_JSON_BYTES) {
        return ESP_ERR_INVALID_ARG;
    }
    memset(capacity, 0, sizeof(*capacity));
    capacity->retained_event_count = focus_storage_retained_event_count(storage);
    if (require_free_event_slot &&
        capacity->retained_event_count >= FOCUS_MAX_PENDING_EVENTS) {
        return ESP_ERR_NO_MEM;
    }
    nvs_stats_t stats;
    esp_err_t error = nvs_get_stats(FOCUS_PARTITION, &stats);
    if (error != ESP_OK) return error;
    capacity->available_entries = stats.available_entries;
    capacity->gc_reserve_entries = FOCUS_STORAGE_GC_RESERVE_ENTRIES;
    uint32_t future_descriptor_count = storage->v3_record_count +
        (require_free_event_slot ? 1U : 0U);
    capacity->reclaim_headroom_entries = reclaim_headroom_entries_for_count(
        storage, future_descriptor_count);
    size_t session_entries = focus_storage_blob_entries(session_blob_bytes(raw_task_json_bytes));
    capacity->active_record_entries = include_active_write ? session_entries : 0U;
    capacity->frozen_record_entries = session_entries;
    capacity->cleared_record_entries = focus_storage_blob_entries(session_blob_bytes(0));
    /* One slot write covers the next activity checkpoint, and another covers
     * the invalid checkpoint written after the result/cleared session. */
    capacity->checkpoint_entries = 2U * focus_storage_blob_entries(
        checkpoint_blob_bytes());
    capacity->event_entries = focus_storage_blob_entries(event_blob_bytes(event_json_bytes));
    capacity->event_index_entries = focus_storage_blob_entries(
        event_index_blob_bytes(storage->v3_record_count + 1U));
    size_t legacy_state_write = focus_storage_blob_entries(
        sizeof(focus_legacy_state_v1_t));
    capacity->legacy_state_entries = legacy_state_write +
        (include_active_write ? legacy_state_write : 0U);
    capacity->session_utc_entries = include_active_write ? 1U : 0U;
    capacity->required_entries = capacity->active_record_entries +
        capacity->frozen_record_entries + capacity->cleared_record_entries +
        capacity->checkpoint_entries +
        capacity->event_entries + capacity->event_index_entries +
        capacity->legacy_state_entries + capacity->session_utc_entries +
        capacity->gc_reserve_entries + capacity->reclaim_headroom_entries;
    return capacity->available_entries >= capacity->required_entries ? ESP_OK : ESP_ERR_NO_MEM;
}

static esp_err_t capacity_for_start(focus_storage_t *storage,
                                    size_t raw_task_json_bytes,
                                    size_t event_json_bytes,
                                    bool include_active_write,
                                    focus_storage_capacity_t *capacity)
{
    return capacity_for_transaction(storage, raw_task_json_bytes,
                                    event_json_bytes, include_active_write,
                                    true, capacity);
}

static esp_err_t capacity_for_frozen_record(focus_storage_t *storage,
                                            size_t raw_task_json_bytes,
                                            focus_storage_capacity_t *capacity)
{
    if (!storage || !capacity || raw_task_json_bytes > FOCUS_MAX_QUEUE_JSON_BYTES) {
        return ESP_ERR_INVALID_ARG;
    }
    memset(capacity, 0, sizeof(*capacity));
    nvs_stats_t stats;
    esp_err_t error = nvs_get_stats(FOCUS_PARTITION, &stats);
    if (error != ESP_OK) return error;
    capacity->available_entries = stats.available_entries;
    capacity->gc_reserve_entries = FOCUS_STORAGE_GC_RESERVE_ENTRIES;
    capacity->reclaim_headroom_entries = reclaim_headroom_entries(storage);
    capacity->frozen_record_entries = focus_storage_blob_entries(
        session_blob_bytes(raw_task_json_bytes));
    capacity->required_entries = capacity->frozen_record_entries +
        capacity->gc_reserve_entries + capacity->reclaim_headroom_entries;
    return capacity->available_entries >= capacity->required_entries ?
        ESP_OK : ESP_ERR_NO_MEM;
}

static esp_err_t measure_session_event_json(
    const focus_storage_t *storage,
    const focus_storage_session_record_t *session,
    size_t *event_json_bytes)
{
    if (!event_json_bytes) return ESP_ERR_INVALID_ARG;
    focus_event_record_t *event = heap_caps_calloc(
        1, sizeof(*event), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!event) return ESP_ERR_NO_MEM;
    esp_err_t error = focus_storage_build_event_explicit(
        storage, event, session->event_id, UINT32_C(2147483647), session);
    if (error == ESP_OK) *event_json_bytes = strlen(event->json);
    heap_caps_free(event);
    return error;
}

esp_err_t focus_storage_preflight_start(focus_storage_t *storage,
                                        const char *occurrence_id,
                                        size_t event_json_bytes,
                                        focus_storage_capacity_t *capacity)
{
    size_t required = 0;
    esp_err_t error = focus_storage_capture_raw_task_json(storage, occurrence_id,
                                                          NULL, 0, &required);
    if (error != ESP_OK) return error;
    focus_storage_session_record_t *candidate = heap_caps_calloc(
        1, sizeof(*candidate), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!candidate) return ESP_ERR_NO_MEM;
    candidate->schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
    candidate->state = FOCUS_STORAGE_SESSION_FROZEN;
    candidate->mode = FOCUS_MODE_TIMED;
    candidate->planned_seconds = storage->state.planned_seconds ?
        storage->state.planned_seconds : FOCUS_DEFAULT_MINUTES * 60U;
    candidate->effective_seconds = candidate->planned_seconds;
    /* Measure with a synced start one second before local midnight so normal
     * timed sessions exercise the cross-day segment shape before start. */
    candidate->start_utc_millis = INT64_C(1735747199000);
    candidate->clock_quality = FOCUS_STORAGE_CLOCK_SYNCED;
    copy_text(candidate->boot_id, sizeof(candidate->boot_id), storage->boot_id);
    candidate->boot_id_source = FOCUS_STORAGE_BOOT_ID_ACTUAL;
    copy_text(candidate->session_id, sizeof(candidate->session_id),
              "00000000-0000-4000-8000-000000000000");
    copy_text(candidate->event_id, sizeof(candidate->event_id),
              "ffffffff-ffff-4fff-8fff-ffffffffffff");
    copy_text(candidate->end_reason, sizeof(candidate->end_reason), "TARGET_REACHED");
    size_t raw_capacity = sizeof(candidate->raw_task_json);
    error = focus_storage_capture_raw_task_json(storage, occurrence_id,
                                                candidate->raw_task_json,
                                                raw_capacity, &raw_capacity);
    candidate->raw_task_json_bytes = error == ESP_OK ? raw_capacity - 1U : 0U;
    size_t measured = 0;
    if (error == ESP_OK) error = measure_session_event_json(storage, candidate, &measured);
    heap_caps_free(candidate);
    if (error != ESP_OK) return error;
    if (measured >= FOCUS_EVENT_JSON_BYTES || measured > event_json_bytes) {
        return ESP_ERR_INVALID_SIZE;
    }
    size_t reserved_event_bytes = event_json_bytes > measured ? event_json_bytes : measured;
    error = capacity_for_start(storage, required - 1U, reserved_event_bytes, true,
                               capacity);
    if (error == ESP_OK) {
        capacity->measured_event_bytes = measured;
        storage->start_reservation_active = true;
        storage->start_reserved_raw_task_json_bytes = required - 1U;
        storage->start_reserved_event_json_bytes = reserved_event_bytes;
    }
    return error;
}

void focus_storage_release_start_reservation(focus_storage_t *storage)
{
    if (!storage) return;
    storage->start_reservation_active = false;
    storage->start_reserved_raw_task_json_bytes = 0;
    storage->start_reserved_event_json_bytes = 0;
}

esp_err_t focus_storage_preflight_finish(focus_storage_t *storage,
                                         size_t event_json_bytes,
                                         focus_storage_capacity_t *capacity)
{
    if (!storage || storage->session_record.state == FOCUS_STORAGE_SESSION_NONE ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_CLEARED) {
        return ESP_ERR_INVALID_STATE;
    }
    bool include_frozen = storage->session_record.state != FOCUS_STORAGE_SESSION_FROZEN;
    size_t measured = 0;
    if (!include_frozen) {
        esp_err_t measure_error = measure_session_event_json(
            storage, &storage->session_record, &measured);
        if (measure_error != ESP_OK) return measure_error;
        if (measured >= FOCUS_EVENT_JSON_BYTES || measured > event_json_bytes) {
            return ESP_ERR_INVALID_SIZE;
        }
        event_json_bytes = measured;
    }
    esp_err_t error = capacity_for_start(storage,
                                         storage->session_record.raw_task_json_bytes,
                                         event_json_bytes, false, capacity);
    if (error != ESP_OK && error != ESP_ERR_NO_MEM) return error;
    if (!include_frozen) {
        capacity->required_entries -= capacity->frozen_record_entries;
        capacity->frozen_record_entries = 0;
    }
    capacity->measured_event_bytes = measured;
    return capacity->available_entries >= capacity->required_entries ? ESP_OK : ESP_ERR_NO_MEM;
}

esp_err_t focus_storage_preflight_external_blob_write(
    focus_storage_t *storage,
    size_t blob_bytes,
    focus_storage_capacity_t *capacity)
{
    if (!storage || !capacity || !blob_bytes || blob_bytes > UINT32_MAX) {
        return ESP_ERR_INVALID_ARG;
    }
    bool persistent_session = storage->session_record.state ==
            FOCUS_STORAGE_SESSION_ACTIVE ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN;
    bool legacy_result_pending = storage->state.has_active_session &&
        focus_storage_find_session_event_seq(
            storage, storage->state.active_session_id, NULL);
    size_t cleanup_entries = pending_retiring_cleanup_entries(storage);
    if (!persistent_session && !storage->start_reservation_active) {
        memset(capacity, 0, sizeof(*capacity));
        nvs_stats_t stats;
        esp_err_t error = nvs_get_stats(FOCUS_PARTITION, &stats);
        if (error != ESP_OK) return error;
        capacity->available_entries = stats.available_entries;
        capacity->external_write_entries = focus_storage_blob_entries(blob_bytes);
        capacity->reclaim_headroom_entries = reclaim_headroom_entries(storage);
        if (legacy_result_pending) {
            capacity->legacy_state_entries = focus_storage_blob_entries(
                sizeof(focus_legacy_state_v1_t));
            capacity->gc_reserve_entries = FOCUS_STORAGE_GC_RESERVE_ENTRIES;
        }
        capacity->required_entries = capacity->external_write_entries +
            capacity->legacy_state_entries + capacity->gc_reserve_entries +
            capacity->reclaim_headroom_entries + cleanup_entries;
        return capacity->available_entries >= capacity->required_entries ?
            ESP_OK : ESP_ERR_NO_MEM;
    }

    size_t raw_bytes = persistent_session ? storage->session_record.raw_task_json_bytes :
        storage->start_reserved_raw_task_json_bytes;
    size_t event_bytes = persistent_session ? FOCUS_EVENT_JSON_BYTES :
        storage->start_reserved_event_json_bytes;
    bool include_active = !persistent_session && storage->start_reservation_active;
    esp_err_t error = capacity_for_start(storage, raw_bytes, event_bytes,
                                         include_active, capacity);
    if (error != ESP_OK && error != ESP_ERR_NO_MEM) return error;
    if (persistent_session &&
        storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN) {
        capacity->required_entries -= capacity->frozen_record_entries;
        capacity->frozen_record_entries = 0;
    }
    capacity->external_write_entries = focus_storage_blob_entries(blob_bytes);
    capacity->required_entries += capacity->external_write_entries +
        cleanup_entries;
    return capacity->available_entries >= capacity->required_entries ?
        ESP_OK : ESP_ERR_NO_MEM;
}

esp_err_t focus_storage_preflight_reclaim_blob_write(
    focus_storage_t *storage,
    size_t blob_bytes,
    size_t completion_followup_writes,
    focus_storage_capacity_t *capacity)
{
    if (!storage || !capacity || !blob_bytes ||
        completion_followup_writes > 1U) {
        return ESP_ERR_INVALID_ARG;
    }
    esp_err_t error = focus_storage_preflight_external_blob_write(
        storage, blob_bytes, capacity);
    if (error != ESP_OK && error != ESP_ERR_NO_MEM) return error;
    size_t replacement_required = focus_storage_codec_reclaim_write_required(
        capacity->required_entries, capacity->reclaim_headroom_entries,
        completion_rewrite_entries(), completion_followup_writes);
    if (replacement_required == SIZE_MAX) {
        return ESP_ERR_INVALID_STATE;
    }
    size_t completion_reserve = 2U * completion_rewrite_entries();
    size_t replacement = completion_followup_writes * completion_rewrite_entries();
    capacity->required_entries = replacement_required;
    capacity->reclaim_headroom_entries =
        capacity->reclaim_headroom_entries - completion_reserve + replacement;
    return capacity->available_entries >= capacity->required_entries ?
        ESP_OK : ESP_ERR_NO_MEM;
}

bool focus_storage_now_utc_millis(int64_t *utc_millis)
{
    if (!utc_millis) return false;
    if (!utc_anchor) {
        *utc_millis = 0;
        return false;
    }
    *utc_millis = utc_anchor + (esp_timer_get_time() - monotonic_anchor) / 1000;
    return true;
}

static esp_err_t save_active_with_start(focus_storage_t *storage,
                                        const char *session_id,
                                        focus_mode_t mode,
                                        uint32_t planned_seconds,
                                        const char *occurrence_id,
                                        int64_t start_utc_millis,
                                        bool allow_legacy_free_zero)
{
    if (!storage || !session_id || !session_id[0] || !occurrence_id ||
        !occurrence_id[0] || mode > FOCUS_MODE_TIMED ||
        (!allow_legacy_free_zero && mode != FOCUS_MODE_TIMED) ||
        (!planned_seconds && !(allow_legacy_free_zero && mode == FOCUS_MODE_FREE)) ||
        strnlen(session_id, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES) {
        return ESP_ERR_INVALID_ARG;
    }
    if (storage->session_record.state == FOCUS_STORAGE_SESSION_ACTIVE &&
        !strcmp(storage->session_record.session_id, session_id)) {
        if (storage->session_record.mode != mode ||
            storage->session_record.planned_seconds != planned_seconds) {
            return ESP_ERR_INVALID_STATE;
        }
        esp_err_t error = nvs_set_i64(storage->handle, "session_utc",
                                      storage->session_record.start_utc_millis);
        if (error == ESP_OK) error = nvs_commit(storage->handle);
        if (error == ESP_OK) focus_storage_release_start_reservation(storage);
        return error;
    }
    if (storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN) {
        return ESP_ERR_INVALID_STATE;
    }
    focus_storage_capacity_t capacity;
    esp_err_t error = focus_storage_preflight_start(storage, occurrence_id,
                                                    FOCUS_EVENT_JSON_BYTES, &capacity);
    if (error != ESP_OK) return error;
    focus_storage_session_record_t *record = heap_caps_calloc(
        1, sizeof(*record), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!record) return ESP_ERR_NO_MEM;
    record->schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
    record->state = FOCUS_STORAGE_SESSION_ACTIVE;
    record->mode = mode;
    record->planned_seconds = planned_seconds;
    record->start_utc_millis = start_utc_millis;
    record->clock_quality = start_utc_millis > 0 ? FOCUS_STORAGE_CLOCK_SYNCED :
        FOCUS_STORAGE_CLOCK_UNKNOWN;
    if (!allow_legacy_free_zero) {
        copy_text(record->boot_id, sizeof(record->boot_id), storage->boot_id);
        record->boot_id_source = FOCUS_STORAGE_BOOT_ID_ACTUAL;
    }
    copy_text(record->session_id, sizeof(record->session_id), session_id);
    size_t raw_capacity = sizeof(record->raw_task_json);
    error = focus_storage_capture_raw_task_json(storage, occurrence_id,
                                                record->raw_task_json, raw_capacity,
                                                &raw_capacity);
    if (error == ESP_OK) record->raw_task_json_bytes = raw_capacity - 1U;
    if (error == ESP_OK) error = save_session_record(storage, record);
    if (error == ESP_OK) {
        error = nvs_set_i64(storage->handle, "session_utc", start_utc_millis);
        if (error == ESP_OK) error = nvs_commit(storage->handle);
    }
    heap_caps_free(record);
    if (error == ESP_OK) focus_storage_release_start_reservation(storage);
    return error;
}

esp_err_t focus_storage_save_active(focus_storage_t *storage,
                                    const char *session_id,
                                    focus_mode_t mode,
                                    uint32_t planned_seconds,
                                    const char *occurrence_id)
{
    int64_t start = 0;
    (void)focus_storage_now_utc_millis(&start);
    if (storage && storage->state.has_active_session &&
        !strcmp(storage->state.active_session_id, session_id)) {
        int64_t legacy_start = 0;
        esp_err_t error = nvs_get_i64(storage->handle, "session_utc", &legacy_start);
        if (error == ESP_OK) start = legacy_start;
        else if (error != ESP_ERR_NVS_NOT_FOUND) return error;
    }
    return save_active_with_start(storage, session_id, mode, planned_seconds,
                                  occurrence_id, start, false);
}

esp_err_t focus_storage_import_legacy_active(focus_storage_t *storage,
                                             const char *session_id,
                                             focus_mode_t mode,
                                             uint32_t planned_seconds,
                                             uint32_t effective_seconds,
                                             const char *occurrence_id)
{
    if (!storage || !storage->state.has_active_session ||
        strcmp(storage->state.active_session_id, session_id)) {
        return ESP_ERR_INVALID_STATE;
    }
    int64_t legacy_start = 0;
    esp_err_t error = nvs_get_i64(storage->handle, "session_utc", &legacy_start);
    if (error == ESP_ERR_NVS_NOT_FOUND) legacy_start = 0;
    else if (error != ESP_OK) return error;
    error = save_active_with_start(storage, session_id, mode, planned_seconds,
                                   occurrence_id, legacy_start, true);
    if (error != ESP_OK) return error;
    return focus_storage_save_checkpoint_v3(storage, session_id, planned_seconds,
                                            effective_seconds, mode);
}

esp_err_t focus_storage_save_checkpoint_v3(focus_storage_t *storage,
                                           const char *session_id,
                                           uint32_t planned_seconds,
                                           uint32_t effective_seconds,
                                           focus_mode_t mode)
{
    if (!storage || !session_id || !session_id[0] || mode > FOCUS_MODE_TIMED ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_NONE ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_CLEARED ||
        strcmp(storage->session_record.session_id, session_id)) {
        return ESP_ERR_INVALID_STATE;
    }
    focus_storage_checkpoint_t checkpoint = {
        .schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION,
        .valid = true,
        .mode = mode,
        .planned_seconds = planned_seconds,
        .effective_seconds = effective_seconds,
    };
    copy_text(checkpoint.session_id, sizeof(checkpoint.session_id), session_id);
    return save_checkpoint_record(storage, &checkpoint);
}

esp_err_t focus_storage_save_frozen(focus_storage_t *storage,
                                    const char *session_id,
                                    const char *event_id,
                                    uint32_t effective_seconds,
                                    const char *end_reason)
{
    if (!storage || !session_id || !event_id || !event_id[0] || !end_reason ||
        strnlen(session_id, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES ||
        strnlen(event_id, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES ||
        strnlen(end_reason, FOCUS_REASON_BYTES) >= FOCUS_REASON_BYTES ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_NONE ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_CLEARED ||
        strcmp(storage->session_record.session_id, session_id)) {
        return ESP_ERR_INVALID_STATE;
    }
    if (storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN) {
        bool identical = !strcmp(storage->session_record.event_id, event_id) &&
            storage->session_record.effective_seconds == effective_seconds &&
            !strcmp(storage->session_record.end_reason, end_reason);
        if (!identical) return ESP_ERR_INVALID_STATE;
        if (focus_storage_codec_needs_migrated_boot(
                true,
                storage->session_record.clock_quality ==
                    FOCUS_STORAGE_CLOCK_UNKNOWN,
                storage->session_record.boot_id_source,
                storage->session_record.event_id)) {
            focus_storage_session_record_t *upgrade = heap_caps_malloc(
                sizeof(*upgrade), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            if (!upgrade) return ESP_ERR_NO_MEM;
            *upgrade = storage->session_record;
            if (!focus_archive_derive_migration_boot_id(
                    upgrade->event_id, upgrade->boot_id)) {
                heap_caps_free(upgrade);
                return ESP_ERR_INVALID_STATE;
            }
            upgrade->boot_id_source =
                FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID;
            esp_err_t upgrade_error = save_session_record(storage, upgrade);
            heap_caps_free(upgrade);
            return upgrade_error;
        }
        return ESP_OK;
    }
    focus_storage_session_record_t *candidate = heap_caps_malloc(
        sizeof(*candidate), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!candidate) return ESP_ERR_NO_MEM;
    *candidate = storage->session_record;
    candidate->state = FOCUS_STORAGE_SESSION_FROZEN;
    candidate->effective_seconds = effective_seconds;
    copy_text(candidate->event_id, sizeof(candidate->event_id), event_id);
    copy_text(candidate->end_reason, sizeof(candidate->end_reason), end_reason);
    if (focus_storage_codec_needs_migrated_boot(
            true, candidate->clock_quality == FOCUS_STORAGE_CLOCK_UNKNOWN,
            candidate->boot_id_source, event_id)) {
        if (!focus_archive_derive_migration_boot_id(
                event_id, candidate->boot_id)) {
            heap_caps_free(candidate);
            return ESP_ERR_INVALID_STATE;
        }
        candidate->boot_id_source = FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID;
    }
    size_t measured_event_bytes = 0;
    esp_err_t error = measure_session_event_json(storage, candidate,
                                                 &measured_event_bytes);
    bool event_too_large = error == ESP_ERR_INVALID_SIZE;
    focus_storage_capacity_t capacity;
    if (error == ESP_OK) {
        error = capacity_for_start(storage, candidate->raw_task_json_bytes,
                                   measured_event_bytes, false, &capacity);
    } else if (event_too_large) {
        /* Freeze identity/time/reason first even when the derived JSON cannot
         * fit 8192 bytes. COMMIT_EVENT will then return the recoverable size
         * error while reboot recovery retains this exact frozen result. */
        error = capacity_for_frozen_record(storage,
                                           candidate->raw_task_json_bytes,
                                           &capacity);
    }
    heap_caps_free(candidate);
    if (error != ESP_OK) return error;
    focus_storage_session_state_t old_state = storage->session_record.state;
    uint32_t old_effective = storage->session_record.effective_seconds;
    char old_event[FOCUS_ID_BYTES];
    char old_reason[FOCUS_REASON_BYTES];
    memcpy(old_event, storage->session_record.event_id, sizeof(old_event));
    memcpy(old_reason, storage->session_record.end_reason, sizeof(old_reason));
    storage->session_record.state = FOCUS_STORAGE_SESSION_FROZEN;
    storage->session_record.effective_seconds = effective_seconds;
    copy_text(storage->session_record.event_id, sizeof(storage->session_record.event_id), event_id);
    copy_text(storage->session_record.end_reason, sizeof(storage->session_record.end_reason), end_reason);
    error = save_session_record(storage, &storage->session_record);
    if (error != ESP_OK) {
        storage->session_record.state = old_state;
        storage->session_record.effective_seconds = old_effective;
        memcpy(storage->session_record.event_id, old_event, sizeof(old_event));
        memcpy(storage->session_record.end_reason, old_reason, sizeof(old_reason));
    }
    if (error == ESP_OK && event_too_large) {
        ESP_LOGW(TAG, "frozen result exceeds event JSON limit; commit remains retryable");
    }
    return error;
}

esp_err_t focus_storage_load_recovery(const focus_storage_t *storage,
                                      focus_storage_session_record_t *session,
                                      focus_storage_checkpoint_t *checkpoint)
{
    if (!storage || (!session && !checkpoint)) return ESP_ERR_INVALID_ARG;
    bool prepared_orphan = storage->session_record.state == FOCUS_STORAGE_SESSION_ACTIVE &&
        (!storage->state.has_active_session ||
         strcmp(storage->state.active_session_id, storage->session_record.session_id));
    if (session) {
        *session = storage->session_record;
        if (prepared_orphan) {
            memset(session, 0, sizeof(*session));
            session->schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION;
            session->state = FOCUS_STORAGE_SESSION_NONE;
        }
    }
    if (checkpoint) {
        *checkpoint = storage->checkpoint;
        if (prepared_orphan ||
            storage->session_record.state == FOCUS_STORAGE_SESSION_CLEARED ||
            (checkpoint->valid && strcmp(checkpoint->session_id,
                                         storage->session_record.session_id))) {
            checkpoint->valid = false;
        }
    }
    return ESP_OK;
}

esp_err_t focus_storage_clear_session(focus_storage_t *storage, const char *session_id)
{
    if (!storage || !session_id || !session_id[0] ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_NONE ||
        strcmp(storage->session_record.session_id, session_id)) {
        return ESP_ERR_INVALID_STATE;
    }
    if (storage->session_record.state != FOCUS_STORAGE_SESSION_CLEARED) {
        focus_storage_session_state_t old_state = storage->session_record.state;
        size_t old_raw_bytes = storage->session_record.raw_task_json_bytes;
        storage->session_record.state = FOCUS_STORAGE_SESSION_CLEARED;
        storage->session_record.raw_task_json_bytes = 0;
        esp_err_t error = save_session_record(storage, &storage->session_record);
        if (error != ESP_OK) {
            storage->session_record.state = old_state;
            storage->session_record.raw_task_json_bytes = old_raw_bytes;
            return error;
        }
        storage->session_record.raw_task_json[0] = '\0';
    }
    focus_storage_checkpoint_t cleared = {
        .schema_version = FOCUS_STORAGE_V3_SCHEMA_VERSION,
        .valid = false,
    };
    copy_text(cleared.session_id, sizeof(cleared.session_id), session_id);
    esp_err_t error = save_checkpoint_record(storage, &cleared);
    return error == ESP_OK ? finish_retiring_events(storage) : error;
}

static esp_err_t validate_event_json(const focus_event_record_t *event,
                                     char event_id[FOCUS_ID_BYTES])
{
    if (!event || !event_id || !event->event_seq || !event->session_id[0] ||
        strnlen(event->session_id, sizeof(event->session_id)) >= sizeof(event->session_id)) {
        return ESP_ERR_INVALID_ARG;
    }
    size_t json_bytes = strnlen(event->json, sizeof(event->json));
    if (!json_bytes) return ESP_ERR_INVALID_ARG;
    if (json_bytes >= sizeof(event->json)) return ESP_ERR_INVALID_SIZE;
    cJSON *root = cJSON_ParseWithLength(event->json, json_bytes);
    if (!cJSON_IsObject(root)) {
        cJSON_Delete(root);
        return ESP_ERR_INVALID_STATE;
    }
    const cJSON *id = cJSON_GetObjectItemCaseSensitive(root, "eventId");
    const cJSON *session = cJSON_GetObjectItemCaseSensitive(root, "sessionId");
    const cJSON *sequence = cJSON_GetObjectItemCaseSensitive(root, "eventSeq");
    if (!cJSON_IsString(id) || !id->valuestring[0] ||
        strnlen(id->valuestring, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES ||
        !cJSON_IsString(session) || strcmp(session->valuestring, event->session_id) ||
        !cJSON_IsNumber(sequence) || sequence->valuedouble != (double)event->event_seq) {
        cJSON_Delete(root);
        return ESP_ERR_INVALID_STATE;
    }
    copy_text(event_id, FOCUS_ID_BYTES, id->valuestring);
    cJSON_Delete(root);
    return ESP_OK;
}

static void sort_event_descriptors(focus_storage_event_descriptor_t *entries,
                                   uint32_t count)
{
    for (uint32_t i = 1; i < count; ++i) {
        focus_storage_event_descriptor_t entry = entries[i];
        uint32_t j = i;
        while (j && entries[j - 1U].event_seq > entry.event_seq) {
            entries[j] = entries[j - 1U];
            --j;
        }
        entries[j] = entry;
    }
}

static esp_err_t make_event_descriptor(const focus_event_record_t *event,
                                       uint8_t slot,
                                       uint8_t flags,
                                       focus_storage_event_descriptor_t *descriptor)
{
    if (!descriptor ||
        !focus_storage_codec_slot_valid(slot, FOCUS_MAX_PENDING_EVENTS)) {
        return ESP_ERR_INVALID_ARG;
    }
    char event_id[FOCUS_ID_BYTES];
    esp_err_t error = validate_event_json(event, event_id);
    if (error != ESP_OK) return error;
    memset(descriptor, 0, sizeof(*descriptor));
    descriptor->slot = slot;
    descriptor->flags = flags;
    descriptor->event_seq = event->event_seq;
    copy_text(descriptor->session_id, sizeof(descriptor->session_id), event->session_id);
    copy_text(descriptor->event_id, sizeof(descriptor->event_id), event_id);
    event_content_sha256(event, descriptor->content_sha256);
    return ESP_OK;
}

static esp_err_t commit_event_descriptors(
    focus_storage_t *storage,
    const focus_storage_event_descriptor_t *descriptors,
    uint32_t count)
{
    esp_err_t error = write_event_index(storage, descriptors, count);
    if (error != ESP_OK) return error;
    storage->v3_record_count = count;
    if (count) {
        memcpy(storage->v3_records, descriptors,
               count * sizeof(storage->v3_records[0]));
    }
    return ESP_OK;
}

static bool event_descriptor_is_frozen_pin(
    const focus_storage_t *storage,
    const focus_storage_event_descriptor_t *descriptor)
{
    bool frozen = storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN &&
        !strcmp(storage->session_record.session_id, descriptor->session_id) &&
        !strcmp(storage->session_record.event_id, descriptor->event_id);
    /* Legacy finish wrote the event before switching focus_v1/state to RESULT.
     * If power failed in that window, the old ACTIVE state is also a durable
     * pin. Recovery must read and adopt this event instead of generating a new
     * eventId/effectiveSeconds pair. */
    bool legacy_active = storage->state.has_active_session &&
        !strcmp(storage->state.active_session_id, descriptor->session_id);
    return frozen || legacy_active;
}

typedef struct {
    bool flags_index_write;
    focus_event_cleanup_capacity_stages_t cleanup;
} focus_event_metadata_plan_t;

static focus_event_metadata_plan_t event_metadata_plan(
    const focus_storage_t *storage,
    const focus_storage_event_descriptor_t *entries,
    uint32_t count,
    bool flags_changed)
{
    focus_event_metadata_plan_t plan = {
        .flags_index_write = flags_changed,
        .cleanup = event_cleanup_capacity_stages(storage, entries, count),
    };
    return plan;
}

static esp_err_t preflight_event_metadata_write(
    focus_storage_t *storage,
    const focus_storage_event_descriptor_t *entries,
    uint32_t count,
    bool flags_changed,
    size_t external_blob_bytes,
    focus_storage_capacity_t *capacity_out)
{
    focus_event_metadata_plan_t plan = event_metadata_plan(
        storage, entries, count, flags_changed);
    bool immediate_write = plan.cleanup.immediate.kept_count != count;
    bool deferred_write = plan.cleanup.deferred.kept_count !=
        plan.cleanup.immediate.kept_count;
    bool erase_legacy_blob = plan.cleanup.immediate.erase_legacy_blob ||
        plan.cleanup.deferred.erase_legacy_blob;
    if (!plan.flags_index_write && !immediate_write && !deferred_write &&
        !erase_legacy_blob && !external_blob_bytes) {
        if (capacity_out) memset(capacity_out, 0, sizeof(*capacity_out));
        return ESP_OK;
    }
    size_t flags_index_blob_bytes = event_index_blob_bytes(count);
    size_t immediate_index_blob_bytes = event_index_blob_bytes(
        plan.cleanup.immediate.kept_count);
    size_t deferred_index_blob_bytes = event_index_blob_bytes(
        plan.cleanup.deferred.kept_count);
    size_t metadata_entries = focus_storage_codec_metadata_staged_entries(
        flags_index_blob_bytes, plan.flags_index_write,
        immediate_index_blob_bytes, immediate_write,
        deferred_index_blob_bytes, deferred_write,
        erase_legacy_blob ? 1U : 0U);
    size_t additional_entries = external_blob_bytes ?
        focus_storage_codec_ack_staged_entries(
            external_blob_bytes, flags_index_blob_bytes,
            plan.flags_index_write,
            immediate_index_blob_bytes, immediate_write,
            deferred_index_blob_bytes, deferred_write,
            erase_legacy_blob ? 1U : 0U) : metadata_entries;

    bool countdown = storage->start_reservation_active;
    bool persistent_session = storage->session_record.state ==
            FOCUS_STORAGE_SESSION_ACTIVE ||
        storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN;
    bool legacy_result_pending = storage->state.has_active_session &&
        focus_storage_find_session_event_seq(
            storage, storage->state.active_session_id, NULL);
    focus_storage_capacity_t capacity;
    if (!countdown && !persistent_session) {
        memset(&capacity, 0, sizeof(capacity));
        nvs_stats_t stats;
        esp_err_t error = nvs_get_stats(FOCUS_PARTITION, &stats);
        if (error != ESP_OK) return error;
        capacity.available_entries = stats.available_entries;
        capacity.external_write_entries = additional_entries;
        if (legacy_result_pending) {
            capacity.legacy_state_entries = focus_storage_blob_entries(
                sizeof(focus_legacy_state_v1_t));
            capacity.gc_reserve_entries = FOCUS_STORAGE_GC_RESERVE_ENTRIES;
        }
        capacity.required_entries = additional_entries +
            capacity.legacy_state_entries + capacity.gc_reserve_entries;
        if (capacity_out) *capacity_out = capacity;
        return capacity.available_entries >= capacity.required_entries ?
            ESP_OK : ESP_ERR_NO_MEM;
    }

    size_t raw_bytes = persistent_session ?
        storage->session_record.raw_task_json_bytes :
        storage->start_reserved_raw_task_json_bytes;
    size_t event_bytes = persistent_session ? FOCUS_EVENT_JSON_BYTES :
        storage->start_reserved_event_json_bytes;
    bool frozen = storage->session_record.state == FOCUS_STORAGE_SESSION_FROZEN;
    bool event_already_durable = frozen && focus_storage_find_session_event_seq(
        storage, storage->session_record.session_id, NULL);
    esp_err_t error = capacity_for_transaction(
        storage, raw_bytes, event_bytes, countdown,
        !event_already_durable, &capacity);
    if (error != ESP_OK && error != ESP_ERR_NO_MEM) return error;
    if (frozen) {
        capacity.required_entries -= capacity.frozen_record_entries;
        capacity.frozen_record_entries = 0;
        if (event_already_durable) {
            capacity.required_entries -= capacity.event_entries;
            capacity.required_entries -= capacity.event_index_entries;
            capacity.event_entries = 0;
            capacity.event_index_entries = 0;
        }
    }
    capacity.external_write_entries = additional_entries;
    capacity.required_entries += additional_entries;
    if (capacity_out) *capacity_out = capacity;
    return capacity.available_entries >= capacity.required_entries ?
        ESP_OK : ESP_ERR_NO_MEM;
}

static esp_err_t finish_retiring_events(focus_storage_t *storage)
{
    esp_err_t preflight_error = preflight_event_metadata_write(
        storage, storage->v3_records, storage->v3_record_count, false, 0, NULL);
    if (preflight_error != ESP_OK) return preflight_error;
    bool legacy_seen[FOCUS_MAX_PENDING_EVENTS] = {0};
    bool all_legacy_recyclable = storage->legacy_event_count != 0;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        const focus_storage_event_descriptor_t *entry = &storage->v3_records[i];
        if (!focus_storage_codec_legacy_slot(entry->slot)) continue;
        uint8_t ordinal = focus_storage_codec_legacy_ordinal(entry->slot);
        if (ordinal >= storage->legacy_event_count) {
            if (storage->legacy_event_count) all_legacy_recyclable = false;
            continue;
        }
        legacy_seen[ordinal] = true;
        if (!focus_storage_codec_can_recycle(
                entry->flags, event_descriptor_is_frozen_pin(storage, entry))) {
            all_legacy_recyclable = false;
        }
    }
    for (uint32_t i = 0; i < storage->legacy_event_count; ++i) {
        if (!legacy_seen[i]) all_legacy_recyclable = false;
    }

    /* The old `events` value is one monolithic blob.  Never rewrite it on a
     * phone ACK.  Once every member has both ACKs, erase it first; a crash
     * before the following index commit is recoverable because RETIRING
     * legacy descriptors are valid tombstones without a backing blob. */
    bool erased_legacy_blob = false;
    if (all_legacy_recyclable) {
        esp_err_t error = nvs_erase_key(storage->handle, FOCUS_EVENTS_KEY);
        if (error != ESP_OK && error != ESP_ERR_NVS_NOT_FOUND) return error;
        if (error == ESP_OK) {
            error = nvs_commit(storage->handle);
            if (error != ESP_OK) return error;
        }
        storage->legacy_event_count = 0;
        erased_legacy_blob = true;
    }

    focus_storage_event_descriptor_t *kept = heap_caps_calloc(
        FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS, sizeof(*kept),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!kept) return ESP_ERR_NO_MEM;
    uint32_t kept_count = 0;
    bool needs_index_commit = false;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        const focus_storage_event_descriptor_t *entry = &storage->v3_records[i];
        bool legacy = focus_storage_codec_legacy_slot(entry->slot);
        if (focus_storage_codec_can_recycle(
                entry->flags, event_descriptor_is_frozen_pin(storage, entry)) &&
            (!legacy || !storage->legacy_event_count)) {
            needs_index_commit = true;
            continue;
        }
        kept[kept_count++] = *entry;
    }
    if (!needs_index_commit && !erased_legacy_blob) {
        heap_caps_free(kept);
        return ESP_OK;
    }
    /* Excluding a RETIRING descriptor is the atomic recycle point. The evNN
     * blob is deliberately left as an ignored orphan and is overwritten only
     * when that free slot is chosen by a later append. */
    esp_err_t error = commit_event_descriptors(storage, kept, kept_count);
    heap_caps_free(kept);
    return error;
}

static void filter_phone_acked_view(focus_storage_t *storage, uint32_t through)
{
    uint32_t kept = 0;
    for (uint32_t i = 0; i < storage->event_count; ++i) {
        if (storage->events[i].event_seq <= through) continue;
        if (kept != i) {
            storage->events[kept] = storage->events[i];
            storage->event_sources[kept] = storage->event_sources[i];
            storage->event_slots[kept] = storage->event_slots[i];
        }
        ++kept;
    }
    storage->event_count = kept;
}

esp_err_t focus_storage_append_event_v3(focus_storage_t *storage,
                                        const focus_event_record_t *event)
{
    if (!storage || !event) return ESP_ERR_INVALID_ARG;
    focus_storage_event_descriptor_t proposed;
    esp_err_t error = make_event_descriptor(event, 0, 0, &proposed);
    if (error != ESP_OK) return error;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        const focus_storage_event_descriptor_t *existing = &storage->v3_records[i];
        if (!strcmp(existing->session_id, proposed.session_id) ||
            !strcmp(existing->event_id, proposed.event_id)) {
            if (strcmp(existing->session_id, proposed.session_id) ||
                strcmp(existing->event_id, proposed.event_id) ||
                existing->event_seq != proposed.event_seq ||
                memcmp(existing->content_sha256, proposed.content_sha256,
                       sizeof(existing->content_sha256))) {
                return ESP_ERR_INVALID_STATE;
            }
            return ESP_OK;
        }
        if (existing->event_seq == proposed.event_seq) {
            return ESP_ERR_INVALID_STATE;
        }
    }
    for (uint32_t i = 0; i < storage->event_count; ++i) {
        if (storage->event_sources[i] == 1U) continue;
        if (storage->events[i].event_seq == event->event_seq ||
            !strcmp(storage->events[i].session_id, event->session_id)) {
            return ESP_ERR_INVALID_STATE;
        }
    }
    if (focus_storage_retained_event_count(storage) >= FOCUS_MAX_PENDING_EVENTS) {
        return ESP_ERR_NO_MEM;
    }

    bool used[FOCUS_MAX_PENDING_EVENTS] = {0};
    focus_storage_event_descriptor_t *entries = heap_caps_calloc(
        FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS, sizeof(*entries),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!entries) return ESP_ERR_NO_MEM;
    uint32_t index_count = storage->v3_record_count;
    if (index_count) {
        memcpy(entries, storage->v3_records,
               index_count * sizeof(entries[0]));
    }
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        uint8_t slot = storage->v3_records[i].slot;
        if (focus_storage_codec_legacy_slot(slot)) continue;
        if (slot >= FOCUS_MAX_PENDING_EVENTS || used[slot]) {
            heap_caps_free(entries);
            return ESP_ERR_INVALID_STATE;
        }
        used[slot] = true;
    }
    uint32_t used_mask = 0;
    for (uint8_t slot = 0; slot < FOCUS_MAX_PENDING_EVENTS; ++slot) {
        if (used[slot]) used_mask |= UINT32_C(1) << slot;
    }
    uint8_t free_slot = focus_storage_codec_first_free_slot(
        used_mask, FOCUS_MAX_PENDING_EVENTS);
    if (free_slot == FOCUS_MAX_PENDING_EVENTS) {
        heap_caps_free(entries);
        return ESP_ERR_NO_MEM;
    }
    if (index_count >= FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS) {
        heap_caps_free(entries);
        return ESP_ERR_NO_MEM;
    }

    uint8_t *payload = NULL;
    size_t payload_bytes = 0;
    error = encode_event_payload(event, &payload, &payload_bytes);
    if (error != ESP_OK) {
        heap_caps_free(entries);
        return error;
    }
    char key[6];
    event_key(free_slot, key);
    uint32_t generation = storage->v3_event_generation + 1U;
    if (!generation) generation = 1U;
    error = write_v3_envelope(storage->v3_handle, key, FOCUS_V3_KIND_EVENT,
                              generation, payload, payload_bytes);
    heap_caps_free(payload);
    if (error != ESP_OK) {
        heap_caps_free(entries);
        return error;
    }

    proposed.slot = free_slot;
    entries[index_count++] = proposed;
    sort_event_descriptors(entries, index_count);
    error = commit_event_descriptors(storage, entries, index_count);
    heap_caps_free(entries);
    if (error != ESP_OK) return error;

    uint32_t position = 0;
    while (position < storage->event_count &&
           storage->events[position].event_seq < event->event_seq) {
        ++position;
    }
    if (position < storage->event_count) {
        memmove(&storage->events[position + 1U], &storage->events[position],
                (storage->event_count - position) * sizeof(storage->events[0]));
        memmove(&storage->event_sources[position + 1U], &storage->event_sources[position],
                storage->event_count - position);
        memmove(&storage->event_slots[position + 1U], &storage->event_slots[position],
                storage->event_count - position);
    }
    storage->events[position] = *event;
    storage->event_sources[position] = 1U;
    storage->event_slots[position] = free_slot;
    storage->event_count++;
    return ESP_OK;
}

esp_err_t focus_storage_preflight_ack(focus_storage_t *storage,
                                      uint32_t through,
                                      size_t ack_history_blob_bytes,
                                      focus_storage_capacity_t *capacity)
{
    if (!storage || !ack_history_blob_bytes || !capacity) {
        return ESP_ERR_INVALID_ARG;
    }
    focus_storage_event_descriptor_t *next = heap_caps_calloc(
        FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS, sizeof(*next),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return ESP_ERR_NO_MEM;
    if (storage->v3_record_count) {
        memcpy(next, storage->v3_records,
               storage->v3_record_count * sizeof(next[0]));
    }
    bool changed = false;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (next[i].event_seq > through) continue;
        uint8_t flags = focus_storage_codec_mark_phone_ack(next[i].flags);
        if (flags != next[i].flags) {
            next[i].flags = flags;
            changed = true;
        }
    }
    esp_err_t error = preflight_event_metadata_write(
        storage, next, storage->v3_record_count, changed,
        ack_history_blob_bytes, capacity);
    heap_caps_free(next);
    return error;
}

esp_err_t focus_storage_ack(focus_storage_t *storage, uint32_t through)
{
    if (!storage) return ESP_ERR_INVALID_ARG;
    focus_storage_event_descriptor_t *next = heap_caps_calloc(
        FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS, sizeof(*next),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return ESP_ERR_NO_MEM;
    if (storage->v3_record_count) {
        memcpy(next, storage->v3_records,
               storage->v3_record_count * sizeof(next[0]));
    }
    bool changed = false;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (next[i].event_seq > through) continue;
        uint8_t flags = focus_storage_codec_mark_phone_ack(next[i].flags);
        if (flags != next[i].flags) {
            next[i].flags = flags;
            changed = true;
        }
    }
    esp_err_t error = preflight_event_metadata_write(
        storage, next, storage->v3_record_count, changed, 0, NULL);
    if (error != ESP_OK) {
        heap_caps_free(next);
        return error;
    }
    if (changed) {
        error = commit_event_descriptors(storage, next,
                                         storage->v3_record_count);
        if (error != ESP_OK) {
            heap_caps_free(next);
            return error;
        }
    }
    heap_caps_free(next);
    filter_phone_acked_view(storage, through);
    return finish_retiring_events(storage);
}

esp_err_t focus_storage_mark_archive_ack(focus_storage_t *storage,
                                         const char *event_id,
                                         const uint8_t content_sha256[32])
{
    if (!storage || !event_id || !event_id[0] || !content_sha256) {
        return ESP_ERR_INVALID_ARG;
    }
    focus_storage_event_descriptor_t *next = heap_caps_calloc(
        FOCUS_STORAGE_MAX_EVENT_DESCRIPTORS, sizeof(*next),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!next) return ESP_ERR_NO_MEM;
    if (storage->v3_record_count) {
        memcpy(next, storage->v3_records,
               storage->v3_record_count * sizeof(next[0]));
    }
    int found = -1;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (strcmp(next[i].event_id, event_id)) continue;
        if (memcmp(next[i].content_sha256, content_sha256,
                   sizeof(next[i].content_sha256))) {
            heap_caps_free(next);
            return ESP_ERR_INVALID_STATE;
        }
        found = (int)i;
        break;
    }
    if (found < 0) {
        heap_caps_free(next);
        return ESP_ERR_NOT_FOUND;
    }
    uint8_t flags = focus_storage_codec_mark_archive_ack(next[found].flags);
    bool changed = flags != next[found].flags;
    if (changed) next[found].flags = flags;
    esp_err_t error = preflight_event_metadata_write(
        storage, next, storage->v3_record_count, changed, 0, NULL);
    if (error != ESP_OK) {
        heap_caps_free(next);
        return error;
    }
    if (changed) {
        error = commit_event_descriptors(storage, next,
                                         storage->v3_record_count);
        if (error != ESP_OK) {
            heap_caps_free(next);
            return error;
        }
    }
    heap_caps_free(next);
    return finish_retiring_events(storage);
}

esp_err_t focus_storage_load_retained_event(const focus_storage_t *storage,
                                            const char *event_id,
                                            focus_event_record_t *event)
{
    if (!storage || !event_id || !event_id[0] || !event) {
        return ESP_ERR_INVALID_ARG;
    }
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        const focus_storage_event_descriptor_t *descriptor =
            &storage->v3_records[i];
        if (strcmp(descriptor->event_id, event_id)) continue;
        if (focus_storage_codec_recyclable(descriptor->flags)) {
            return ESP_ERR_NOT_FOUND;
        }
        return load_event_for_descriptor(storage, descriptor, event);
    }
    return ESP_ERR_NOT_FOUND;
}

size_t focus_storage_unarchived_event_count(const focus_storage_t *storage)
{
    if (!storage) return 0U;
    size_t count = 0U;
    for (uint32_t index = 0U; index < storage->v3_record_count; ++index) {
        if (!(storage->v3_records[index].flags &
              FOCUS_STORAGE_EVENT_ARCHIVE_ACK)) ++count;
    }
    return count;
}

esp_err_t focus_storage_load_unarchived_event(
    const focus_storage_t *storage,
    focus_storage_archive_event_t *snapshot)
{
    if (!storage || !snapshot) return ESP_ERR_INVALID_ARG;
    const focus_storage_event_descriptor_t *oldest = NULL;
    for (uint32_t index = 0U; index < storage->v3_record_count; ++index) {
        const focus_storage_event_descriptor_t *candidate =
            &storage->v3_records[index];
        if (candidate->flags & FOCUS_STORAGE_EVENT_ARCHIVE_ACK) continue;
        if (!oldest || candidate->event_seq < oldest->event_seq) {
            oldest = candidate;
        }
    }
    if (!oldest) return ESP_ERR_NOT_FOUND;
    memset(snapshot, 0, sizeof(*snapshot));
    snapshot->flags = oldest->flags;
    memcpy(snapshot->content_sha256, oldest->content_sha256,
           sizeof(snapshot->content_sha256));
    esp_err_t error = load_event_for_descriptor(storage, oldest,
                                                 &snapshot->event);
    if (error != ESP_OK) memset(snapshot, 0, sizeof(*snapshot));
    return error;
}

esp_err_t focus_storage_load_session_event(const focus_storage_t *storage,
                                           const char *session_id,
                                           focus_event_record_t *event)
{
    if (!storage || !session_id || !session_id[0] || !event) {
        return ESP_ERR_INVALID_ARG;
    }
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        const focus_storage_event_descriptor_t *descriptor =
            &storage->v3_records[i];
        if (strcmp(descriptor->session_id, session_id)) continue;
        return load_event_for_descriptor(storage, descriptor, event);
    }
    return ESP_ERR_NOT_FOUND;
}

esp_err_t focus_storage_save_state(focus_storage_t *storage,
                                   const focus_persist_state_t *state)
{
    if (!storage || !state) return ESP_ERR_INVALID_ARG;
    focus_legacy_state_v1_t legacy = legacy_state_from_runtime(state);
    esp_err_t error = write_blob(storage, "state", &legacy, sizeof(legacy));
    if (error == ESP_OK) storage->state = *state;
    return error;
}

bool focus_storage_has_session_event(const focus_storage_t *storage,
                                     const char *session_id)
{
    return focus_storage_find_session_event_seq(storage, session_id, NULL);
}

bool focus_storage_find_session_event_seq(const focus_storage_t *storage,
                                          const char *session_id,
                                          uint32_t *event_seq)
{
    if (!storage || !session_id) return false;
    for (uint32_t i = 0; i < storage->v3_record_count; ++i) {
        if (!strcmp(storage->v3_records[i].session_id, session_id)) {
            if (event_seq) *event_seq = storage->v3_records[i].event_seq;
            return true;
        }
    }
    for (uint32_t i = 0; i < storage->event_count; ++i) {
        if (!strcmp(storage->events[i].session_id, session_id)) {
            if (event_seq) *event_seq = storage->events[i].event_seq;
            return true;
        }
    }
    return false;
}

esp_err_t focus_storage_finish(focus_storage_t *storage,
                               const focus_persist_state_t *state,
                               const focus_event_record_t *event)
{
    if (!storage || !state) return ESP_ERR_INVALID_ARG;
    esp_err_t error = event ? focus_storage_append_event_v3(storage, event) : ESP_OK;
    return error == ESP_OK ? focus_storage_save_state(storage, state) : error;
}
static void event_string(cJSON *dst,const char *key,const cJSON *task,const char *field,const char *fallback) {
    const cJSON *v=cJSON_GetObjectItemCaseSensitive(task,field);
    if(cJSON_IsString(v))cJSON_AddStringToObject(dst,key,v->valuestring);
    else if(fallback)cJSON_AddStringToObject(dst,key,fallback);
}

static esp_err_t build_event_from_raw(const focus_storage_t *storage,
                                      focus_event_record_t *event,
                                      const char *event_id,
                                      uint32_t event_seq,
                                      const char *session_id,
                                      const cJSON *raw,
                                      const focus_task_t *fallback_task,
                                      uint32_t planned_seconds,
                                      uint32_t effective_seconds,
                                      const char *end_reason,
                                      int64_t start_utc_millis,
                                      focus_storage_clock_quality_t clock_quality,
                                      const char *boot_id,
                                      focus_storage_boot_id_source_t boot_id_source)
{
    if (!storage || !event || !event_id || !event_id[0] || !event_seq ||
        !session_id || !session_id[0] || !cJSON_IsObject(raw) || !end_reason ||
        strnlen(event_id, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES ||
        strnlen(session_id, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES ||
        strnlen(end_reason, FOCUS_REASON_BYTES) >= FOCUS_REASON_BYTES ||
        clock_quality > FOCUS_STORAGE_CLOCK_SYNCED ||
        boot_id_source > FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID ||
        (boot_id_source == FOCUS_STORAGE_BOOT_ID_ACTUAL &&
         (!boot_id || !boot_id[0] ||
          strnlen(boot_id, FOCUS_ID_BYTES) >= FOCUS_ID_BYTES))) {
        return ESP_ERR_INVALID_ARG;
    }
    bool synced = clock_quality == FOCUS_STORAGE_CLOCK_SYNCED;
    const char *quality = synced ? "SYNCED" : "UNKNOWN";
    cJSON *root = cJSON_CreateObject();
    if (!root) return ESP_ERR_NO_MEM;
    cJSON_AddStringToObject(root, "eventId", event_id);
    cJSON_AddNumberToObject(root, "eventSeq", event_seq);
    cJSON_AddStringToObject(root, "worldId", storage->world_id);
    cJSON_AddNumberToObject(root, "worldEpoch", storage->epoch);
    cJSON_AddNumberToObject(root, "worldRevision", event_seq);
    cJSON_AddStringToObject(root, "kind", "FOCUS_SESSION_COMMITTED");
    cJSON_AddStringToObject(root, "sessionId", session_id);
    cJSON_AddNumberToObject(root, "rulesVersion", 6);
    if (synced) {
        cJSON_AddNumberToObject(root, "occurredAt",
                                start_utc_millis + (int64_t)effective_seconds * 1000);
    } else {
        cJSON_AddNullToObject(root, "occurredAt");
    }
    cJSON_AddStringToObject(root, "clockQuality", quality);
    if (boot_id_source != FOCUS_STORAGE_BOOT_ID_NONE) {
        cJSON_AddStringToObject(root, "bootId", boot_id);
        cJSON_AddStringToObject(root, "bootIdSource",
            boot_id_source == FOCUS_STORAGE_BOOT_ID_MIGRATED_EVENT_ID ?
                "MIGRATED_EVENT_ID" : "ACTUAL_BOOT");
    }

    cJSON *payload = cJSON_AddObjectToObject(root, "payload");
    cJSON *session = payload ? cJSON_AddObjectToObject(payload, "session") : NULL;
    if (!session) {
        cJSON_Delete(root);
        return ESP_ERR_NO_MEM;
    }
    cJSON_AddStringToObject(session, "sessionId", session_id);
    cJSON_AddStringToObject(session, "deviceId", storage->device_id);
    cJSON_AddStringToObject(session, "worldId", storage->world_id);
    event_string(session, "occurrenceId", raw, "occurrenceId",
                 fallback_task ? fallback_task->occurrence_id : "");
    event_string(session, "taskId", raw, "nodeId",
                 fallback_task ? fallback_task->task_id : "");
    event_string(session, "taskTitle", raw, "title",
                 fallback_task ? fallback_task->title : "");
    event_string(session, "listName", raw, "listName",
                 fallback_task ? fallback_task->list_name : "");

    cJSON *path = cJSON_AddArrayToObject(session, "taskPath");
    const cJSON *ancestor = cJSON_GetObjectItemCaseSensitive(raw, "ancestorPath");
    const char *path_text = cJSON_IsString(ancestor) ? ancestor->valuestring :
        (fallback_task ? fallback_task->ancestor_path : "");
    size_t path_bytes = strlen(path_text) + 1U;
    char *path_copy = heap_caps_malloc(path_bytes, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!path || !path_copy) {
        heap_caps_free(path_copy);
        cJSON_Delete(root);
        return ESP_ERR_NO_MEM;
    }
    memcpy(path_copy, path_text, path_bytes);
    char *cursor = path_copy;
    while (*cursor) {
        char *separator = strstr(cursor, " / ");
        if (separator) *separator = '\0';
        if (*cursor) cJSON_AddItemToArray(path, cJSON_CreateString(cursor));
        if (!separator) break;
        cursor = separator + 3;
    }
    heap_caps_free(path_copy);

    const cJSON *revision = cJSON_GetObjectItemCaseSensitive(raw, "taskRevision");
    cJSON_AddNumberToObject(session, "taskRevision", cJSON_IsNumber(revision) ?
                            revision->valuedouble :
                            (fallback_task ? (double)fallback_task->task_revision : 0));
    cJSON_AddNumberToObject(session, "plannedSeconds", planned_seconds);
    cJSON_AddNumberToObject(session, "effectiveSeconds", effective_seconds);
    cJSON_AddNumberToObject(session, "committedEffectiveSeconds", effective_seconds);
    cJSON_AddStringToObject(session, "lockMode", "UNLOCKED");
    cJSON_AddBoolToObject(session, "lockFlowEligible", false);
    cJSON_AddStringToObject(session, "endReason", end_reason);
    cJSON_AddNumberToObject(session, "rulesVersion", 6);
    cJSON_AddStringToObject(session, "timezone", "Asia/Shanghai");
    cJSON_AddStringToObject(session, "clockQuality", quality);

    cJSON *segments = cJSON_AddArrayToObject(session, "segments");
    if (!segments) {
        cJSON_Delete(root);
        return ESP_ERR_NO_MEM;
    }
    uint32_t remaining = effective_seconds;
    uint32_t elapsed = 0;
    uint32_t index = 0;
    do {
        uint32_t seconds = remaining;
        int64_t utc = start_utc_millis + (int64_t)elapsed * 1000;
        if (synced) {
            int64_t local_millis = utc + INT64_C(28800000);
            int64_t day_millis = local_millis % INT64_C(86400000);
            if (day_millis < 0) day_millis += INT64_C(86400000);
            uint32_t until_midnight = (uint32_t)(
                (INT64_C(86400000) - day_millis + 999) / 1000);
            if (seconds > until_midnight) seconds = until_midnight;
        }
        cJSON *segment = cJSON_CreateObject();
        if (!segment) {
            cJSON_Delete(root);
            return ESP_ERR_NO_MEM;
        }
        cJSON_AddItemToArray(segments, segment);
        char segment_id[FOCUS_ID_BYTES + 16U];
        snprintf(segment_id, sizeof(segment_id), "%s:%lu", session_id,
                 (unsigned long)index);
        cJSON_AddStringToObject(segment, "segmentId", segment_id);
        cJSON_AddNumberToObject(segment, "sequence", index++);
        cJSON_AddNumberToObject(segment, "effectiveSeconds", seconds);
        if (synced) {
            cJSON_AddNumberToObject(segment, "startedAtUtc", utc);
            cJSON_AddNumberToObject(segment, "endedAtUtc",
                                    utc + (int64_t)seconds * 1000);
            time_t stamp = (time_t)(utc / 1000 + 28800);
            struct tm local_time;
            gmtime_r(&stamp, &local_time);
            char date[16];
            strftime(date, sizeof(date), "%Y-%m-%d", &local_time);
            cJSON_AddStringToObject(segment, "localDate", date);
        } else {
            cJSON_AddNullToObject(segment, "startedAtUtc");
            cJSON_AddNullToObject(segment, "endedAtUtc");
            cJSON_AddNullToObject(segment, "localDate");
        }
        cJSON_AddNumberToObject(segment, "monotonicStartMillis",
                                (double)elapsed * 1000.0);
        cJSON_AddNumberToObject(segment, "verifiedLockSeconds", 0);
        cJSON_AddBoolToObject(segment, "lockVerified", false);
        cJSON_AddStringToObject(segment, "verificationSource",
                                synced ? "TIME_SYNC" : "UNKNOWN");
        elapsed += seconds;
        remaining -= seconds;
    } while (remaining);

    cJSON_AddNumberToObject(session, "baseStardust", 0);
    cJSON_AddNumberToObject(session, "lockBonusStardust", 0);
    cJSON_AddBoolToObject(session, "settled", true);
    cJSON_AddNumberToObject(session, "verifiedLockSeconds", 0);
    cJSON_AddNumberToObject(session, "committedVerifiedLockSeconds", 0);
    event_string(session, "projectId", raw, "projectId", NULL);
    event_string(session, "companionId", raw, "companionId", NULL);
    event_string(session, "voyageGoalId", raw, "voyageGoalId", NULL);
    cJSON_AddBoolToObject(session, "lockRequested", false);
    cJSON_AddStringToObject(session, "currentSegmentMode", "UNLOCKED");
    cJSON_AddStringToObject(session, "verificationSource",
                            synced ? "TIME_SYNC" : "UNKNOWN");
    cJSON_AddNumberToObject(session, "initialLockRemainderSeconds", 0);

    char *encoded = cJSON_PrintUnformatted(root);
    cJSON_Delete(root);
    if (!encoded) return ESP_ERR_NO_MEM;
    size_t encoded_bytes = strlen(encoded);
    if (!focus_storage_codec_event_size_valid(encoded_bytes, sizeof(event->json))) {
        free(encoded);
        return ESP_ERR_INVALID_SIZE;
    }
    memset(event, 0, sizeof(*event));
    event->event_seq = event_seq;
    copy_text(event->session_id, sizeof(event->session_id), session_id);
    memcpy(event->json, encoded, encoded_bytes + 1U);
    free(encoded);
    return ESP_OK;
}

esp_err_t focus_storage_build_event_explicit(
    const focus_storage_t *storage,
    focus_event_record_t *event,
    const char *event_id,
    uint32_t event_seq,
    const focus_storage_session_record_t *session)
{
    if (!storage || !event || !event_id || !session ||
        session->state != FOCUS_STORAGE_SESSION_FROZEN ||
        strcmp(session->event_id, event_id) || !session->raw_task_json_bytes ||
        session->raw_task_json_bytes > FOCUS_MAX_QUEUE_JSON_BYTES ||
        session->raw_task_json[session->raw_task_json_bytes] != '\0' ||
        strnlen(session->raw_task_json, session->raw_task_json_bytes + 1U) !=
            session->raw_task_json_bytes) {
        return ESP_ERR_INVALID_STATE;
    }
    cJSON *raw = cJSON_ParseWithLength(session->raw_task_json,
                                       session->raw_task_json_bytes);
    if (!cJSON_IsObject(raw)) {
        cJSON_Delete(raw);
        return ESP_ERR_INVALID_STATE;
    }
    esp_err_t error = build_event_from_raw(
        storage, event, event_id, event_seq, session->session_id, raw, NULL,
        session->planned_seconds, session->effective_seconds, session->end_reason,
        session->start_utc_millis, session->clock_quality, session->boot_id,
        session->boot_id_source);
    cJSON_Delete(raw);
    return error;
}

esp_err_t focus_storage_build_event(const focus_storage_t *storage,
                                    focus_event_record_t *event,
                                    const char *session_id,
                                    uint32_t event_seq,
                                    const focus_task_t *task,
                                    focus_mode_t mode,
                                    uint32_t planned_seconds,
                                    uint32_t effective_seconds,
                                    const char *end_reason)
{
    (void)mode;
    if (!storage || !event || !task || !session_id) return ESP_ERR_INVALID_ARG;
    cJSON *queue = cJSON_ParseWithLength(storage->queue_json, storage->queue_bytes);
    if (!cJSON_IsArray(queue)) {
        cJSON_Delete(queue);
        return ESP_ERR_INVALID_STATE;
    }
    cJSON *raw = NULL;
    cJSON *item = NULL;
    cJSON_ArrayForEach(item, queue) {
        const cJSON *id = cJSON_GetObjectItemCaseSensitive(item, "occurrenceId");
        if (cJSON_IsString(id) && !strcmp(id->valuestring, task->occurrence_id)) {
            raw = item;
            break;
        }
    }
    if (!raw) {
        cJSON_Delete(queue);
        return ESP_ERR_NOT_FOUND;
    }
    char event_id[FOCUS_ID_BYTES];
    focus_storage_uuid(event_id, sizeof(event_id));
    int64_t start = 0;
    esp_err_t clock_error = nvs_get_i64(storage->handle, "session_utc", &start);
    if (clock_error == ESP_ERR_NVS_NOT_FOUND) start = 0;
    else if (clock_error != ESP_OK) {
        cJSON_Delete(queue);
        return clock_error;
    }
    esp_err_t error = build_event_from_raw(
        storage, event, event_id, event_seq, session_id, raw, task,
        planned_seconds, effective_seconds, end_reason, start,
        start > 0 ? FOCUS_STORAGE_CLOCK_SYNCED : FOCUS_STORAGE_CLOCK_UNKNOWN,
        storage->boot_id, FOCUS_STORAGE_BOOT_ID_ACTUAL);
    cJSON_Delete(queue);
    return error;
}
