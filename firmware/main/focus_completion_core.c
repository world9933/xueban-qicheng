#include "focus_completion_core.h"

#include <stddef.h>
#include <string.h>

#define FOCUS_COMPLETION_RECORD_MAGIC UINT32_C(0x31504d43)
#define FOCUS_COMPLETION_META_MAGIC UINT32_C(0x314d4d43)
#define FOCUS_COMPLETION_RECORD_WIRE_VERSION_V1 1U
#define FOCUS_COMPLETION_RECORD_WIRE_VERSION 2U
#define FOCUS_COMPLETION_META_WIRE_VERSION 1U
#define FOCUS_COMPLETION_MAX_SAFE_INTEGER INT64_C(9007199254740991)

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t wire_version;
    uint32_t generation;
    uint8_t slot;
    uint8_t state;
    uint8_t receipt_status;
    uint8_t clock_synced;
    uint32_t overlay_epoch;
    uint64_t order;
    uint32_t request_schema_version;
    uint32_t world_epoch;
    int64_t task_revision;
    int64_t completion_version;
    int64_t created_at_utc_millis;
    char event_id[FOCUS_COMPLETION_ID_BYTES];
    char device_id[FOCUS_COMPLETION_ID_BYTES];
    char world_id[FOCUS_COMPLETION_ID_BYTES];
    char task_id[FOCUS_COMPLETION_ID_BYTES];
    char occurrence_id[FOCUS_COMPLETION_ID_BYTES];
    char boot_id[FOCUS_COMPLETION_ID_BYTES];
    char receipt_message[FOCUS_COMPLETION_MESSAGE_BYTES];
    uint32_t crc32;
} focus_completion_record_wire_v1_t;

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t wire_version;
    uint32_t generation;
    uint8_t slot;
    uint8_t state;
    uint8_t receipt_status;
    uint8_t clock_synced;
    uint32_t overlay_epoch;
    uint64_t order;
    uint32_t request_schema_version;
    uint32_t world_epoch;
    int64_t task_revision;
    int64_t completion_version;
    int64_t created_at_utc_millis;
    char event_id[FOCUS_COMPLETION_ID_BYTES];
    char device_id[FOCUS_COMPLETION_ID_BYTES];
    char world_id[FOCUS_COMPLETION_ID_BYTES];
    char task_id[FOCUS_COMPLETION_ID_BYTES];
    char occurrence_id[FOCUS_COMPLETION_ID_BYTES];
    char boot_id[FOCUS_COMPLETION_ID_BYTES];
    char receipt_message[FOCUS_COMPLETION_MESSAGE_BYTES];
    uint8_t archive_acked;
    uint32_t crc32;
} focus_completion_record_wire_t;

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t wire_version;
    uint32_t generation;
    uint32_t overlay_epoch;
    uint8_t authoritative_revision_valid;
    uint8_t pending_revision_valid;
    uint8_t reserved[6];
    int64_t authoritative_revision;
    int64_t pending_revision;
    uint32_t crc32;
} focus_completion_meta_wire_t;

_Static_assert(sizeof(focus_completion_record_wire_t) <=
                   FOCUS_COMPLETION_RECORD_ENCODED_MAX,
               "completion record exceeds host/firmware codec budget");
_Static_assert(sizeof(focus_completion_meta_wire_t) <=
                   FOCUS_COMPLETION_META_ENCODED_MAX,
               "completion metadata exceeds codec budget");
_Static_assert(sizeof(focus_completion_record_wire_v1_t) == 736U,
               "shipped completion v1 record layout changed");
_Static_assert(sizeof(focus_completion_record_wire_t) == 737U,
               "completion v2 record layout changed");
_Static_assert(FOCUS_COMPLETION_MAX_RECORDS <= 64U,
               "served set uses one uint64_t");

static bool terminated(const char *value, size_t capacity)
{
    return value && memchr(value, '\0', capacity) != NULL;
}

bool focus_completion_valid_uuid(const char *value)
{
    if (!value || strlen(value) != 36U) return false;
    for (size_t index = 0; index < 36U; ++index) {
        if (index == 8U || index == 13U || index == 18U || index == 23U) {
            if (value[index] != '-') return false;
        } else {
            char character = value[index];
            bool digit = character >= '0' && character <= '9';
            bool lower = character >= 'a' && character <= 'f';
            bool upper = character >= 'A' && character <= 'F';
            if (!digit && !lower && !upper) return false;
        }
    }
    return true;
}

bool focus_completion_valid_identifier(const char *value)
{
    if (!value) return false;
    size_t size = strlen(value);
    if (size == 0U || size >= FOCUS_COMPLETION_ID_BYTES) return false;
    for (size_t index = 0; index < size; ++index) {
        char character = value[index];
        bool alpha = (character >= 'a' && character <= 'z') ||
            (character >= 'A' && character <= 'Z');
        bool digit = character >= '0' && character <= '9';
        if (!alpha && !digit && character != '-' && character != '_' &&
            character != ':' && character != '.') return false;
    }
    return true;
}

bool focus_completion_request_valid(const focus_completion_request_t *request)
{
    if (!request || request->schema_version != FOCUS_COMPLETION_SCHEMA_VERSION ||
        !terminated(request->event_id, sizeof(request->event_id)) ||
        !terminated(request->device_id, sizeof(request->device_id)) ||
        !terminated(request->world_id, sizeof(request->world_id)) ||
        !terminated(request->task_id, sizeof(request->task_id)) ||
        !terminated(request->occurrence_id, sizeof(request->occurrence_id)) ||
        !terminated(request->boot_id, sizeof(request->boot_id)) ||
        !focus_completion_valid_uuid(request->event_id) ||
        !focus_completion_valid_uuid(request->device_id) ||
        !focus_completion_valid_uuid(request->world_id) ||
        !focus_completion_valid_uuid(request->boot_id) ||
        !focus_completion_valid_identifier(request->task_id) ||
        !focus_completion_valid_identifier(request->occurrence_id) ||
        request->world_epoch == 0U ||
        request->task_revision < 0 ||
        request->task_revision > FOCUS_COMPLETION_MAX_SAFE_INTEGER ||
        request->completion_version < 0 ||
        request->completion_version > FOCUS_COMPLETION_MAX_SAFE_INTEGER) {
        return false;
    }
    if (request->clock_synced) {
        return request->created_at_utc_millis > 0 &&
            request->created_at_utc_millis <= FOCUS_COMPLETION_MAX_SAFE_INTEGER;
    }
    return request->created_at_utc_millis == 0;
}

static bool unicode_white_space(uint32_t codepoint)
{
    return (codepoint >= 0x0009U && codepoint <= 0x000dU) ||
        (codepoint >= 0x001cU && codepoint <= 0x001fU) ||
        codepoint == 0x0020U || codepoint == 0x0085U ||
        codepoint == 0x00a0U || codepoint == 0x1680U ||
        (codepoint >= 0x2000U && codepoint <= 0x200aU) ||
        codepoint == 0x2028U || codepoint == 0x2029U ||
        codepoint == 0x202fU || codepoint == 0x205fU ||
        codepoint == 0x3000U;
}

static bool receipt_message_valid(const char *message)
{
    if (!message) return false;
    size_t size = strlen(message);
    if (size == 0U || size >= FOCUS_COMPLETION_MESSAGE_BYTES) return false;
    size_t cursor = 0U;
    bool has_non_whitespace = false;
    while (cursor < size) {
        uint8_t first = (uint8_t)message[cursor++];
        uint32_t codepoint = first;
        if (first < 0x80U) {
            if (!unicode_white_space(codepoint)) has_non_whitespace = true;
            continue;
        }
        unsigned trailing = 0U;
        uint32_t minimum = 0U;
        if (first >= 0xc2U && first <= 0xdfU) {
            trailing = 1U;
            codepoint = first & 0x1fU;
            minimum = 0x80U;
        } else if (first >= 0xe0U && first <= 0xefU) {
            trailing = 2U;
            codepoint = first & 0x0fU;
            minimum = 0x800U;
        } else if (first >= 0xf0U && first <= 0xf4U) {
            trailing = 3U;
            codepoint = first & 0x07U;
            minimum = 0x10000U;
        } else {
            return false;
        }
        if (size - cursor < trailing) return false;
        for (unsigned index = 0U; index < trailing; ++index) {
            uint8_t byte = (uint8_t)message[cursor++];
            if ((byte & 0xc0U) != 0x80U) return false;
            codepoint = (codepoint << 6U) | (byte & 0x3fU);
        }
        if (codepoint < minimum || codepoint > 0x10ffffU ||
            (codepoint >= 0xd800U && codepoint <= 0xdfffU)) return false;
        if (!unicode_white_space(codepoint)) has_non_whitespace = true;
    }
    return has_non_whitespace;
}

const char *focus_completion_receipt_status_name(
    focus_completion_receipt_status_t status)
{
    switch (status) {
    case FOCUS_COMPLETION_RECEIPT_APPLIED: return "APPLIED";
    case FOCUS_COMPLETION_RECEIPT_ALREADY_COMPLETED: return "ALREADY_COMPLETED";
    case FOCUS_COMPLETION_RECEIPT_CONFLICT: return "CONFLICT";
    case FOCUS_COMPLETION_RECEIPT_DELETED: return "DELETED";
    default: return "";
    }
}

focus_completion_receipt_status_t focus_completion_receipt_status_parse(
    const char *value)
{
    if (!value) return FOCUS_COMPLETION_RECEIPT_NONE;
    if (strcmp(value, "APPLIED") == 0) return FOCUS_COMPLETION_RECEIPT_APPLIED;
    if (strcmp(value, "ALREADY_COMPLETED") == 0) {
        return FOCUS_COMPLETION_RECEIPT_ALREADY_COMPLETED;
    }
    if (strcmp(value, "CONFLICT") == 0) return FOCUS_COMPLETION_RECEIPT_CONFLICT;
    if (strcmp(value, "DELETED") == 0) return FOCUS_COMPLETION_RECEIPT_DELETED;
    return FOCUS_COMPLETION_RECEIPT_NONE;
}

bool focus_completion_response_within_limit(size_t actual_utf8_bytes,
                                            size_t max_bytes)
{
    return max_bytes >= 1U && max_bytes <= 8192U &&
        actual_utf8_bytes <= max_bytes;
}

static bool revision_valid(int64_t revision)
{
    return revision >= 0 && revision <= FOCUS_COMPLETION_MAX_SAFE_INTEGER;
}

bool focus_completion_meta_prepare(focus_completion_meta_state_t *meta,
                                   int64_t task_revision)
{
    if (!meta || !meta->overlay_epoch || !revision_valid(task_revision) ||
        (meta->authoritative_revision_valid &&
         task_revision < meta->authoritative_revision)) return false;
    meta->pending_revision_valid = true;
    meta->pending_revision = task_revision;
    return true;
}

bool focus_completion_meta_commit(focus_completion_meta_state_t *meta,
                                  int64_t task_revision)
{
    if (!meta || !meta->overlay_epoch || !revision_valid(task_revision) ||
        !meta->pending_revision_valid ||
        meta->pending_revision != task_revision ||
        (meta->authoritative_revision_valid &&
         task_revision < meta->authoritative_revision)) return false;
    if (!meta->authoritative_revision_valid ||
        meta->authoritative_revision != task_revision) {
        meta->overlay_epoch++;
        if (!meta->overlay_epoch) return false;
    }
    meta->authoritative_revision_valid = true;
    meta->authoritative_revision = task_revision;
    meta->pending_revision_valid = false;
    meta->pending_revision = 0;
    return true;
}

bool focus_completion_meta_reconcile(focus_completion_meta_state_t *meta,
                                     bool has_queue,
                                     int64_t task_revision)
{
    if (!meta || !meta->overlay_epoch ||
        (has_queue && !revision_valid(task_revision))) return false;
    if (meta->pending_revision_valid) {
        if (has_queue && task_revision == meta->pending_revision &&
            (!meta->authoritative_revision_valid ||
             meta->authoritative_revision != task_revision)) {
            meta->overlay_epoch++;
            if (!meta->overlay_epoch) return false;
            meta->authoritative_revision_valid = true;
            meta->authoritative_revision = task_revision;
        }
        meta->pending_revision_valid = false;
        meta->pending_revision = 0;
    }
    if (has_queue && !meta->authoritative_revision_valid) {
        meta->authoritative_revision_valid = true;
        meta->authoritative_revision = task_revision;
    } else if (has_queue && meta->authoritative_revision != task_revision) {
        if (task_revision < meta->authoritative_revision) return false;
        meta->overlay_epoch++;
        if (!meta->overlay_epoch) return false;
        meta->authoritative_revision = task_revision;
    }
    return true;
}

static bool record_valid(const focus_completion_record_t *record)
{
    if (!record || !record->occupied ||
        record->slot >= FOCUS_COMPLETION_MAX_RECORDS ||
        record->generation == 0U || record->order == 0U ||
        record->overlay_epoch == 0U ||
        !focus_completion_request_valid(&record->request) ||
        !terminated(record->receipt_message, sizeof(record->receipt_message))) {
        return false;
    }
    if (record->state == FOCUS_COMPLETION_RECORD_PENDING) {
        return record->receipt_status == FOCUS_COMPLETION_RECEIPT_NONE &&
            record->receipt_message[0] == '\0' && !record->archive_acked;
    }
    return record->state == FOCUS_COMPLETION_RECORD_ACKED &&
        record->receipt_status >= FOCUS_COMPLETION_RECEIPT_APPLIED &&
        record->receipt_status <= FOCUS_COMPLETION_RECEIPT_DELETED &&
        receipt_message_valid(record->receipt_message);
}

void focus_completion_core_init(focus_completion_core_t *core)
{
    if (!core) return;
    memset(core, 0, sizeof(*core));
    core->next_order = 1U;
    core->overlay_epoch = 1U;
}

void focus_completion_core_set_meta(focus_completion_core_t *core,
                                    uint32_t overlay_epoch,
                                    bool authoritative_revision_valid,
                                    int64_t authoritative_revision,
                                    bool pending_revision_valid,
                                    int64_t pending_revision)
{
    if (!core) return;
    core->overlay_epoch = overlay_epoch ? overlay_epoch : 1U;
    core->authoritative_revision_valid = authoritative_revision_valid;
    core->authoritative_revision = authoritative_revision;
    core->pending_revision_valid = pending_revision_valid;
    core->pending_revision = pending_revision;
}

const focus_completion_record_t *focus_completion_core_find_event(
    const focus_completion_core_t *core, const char *event_id)
{
    if (!core || !event_id) return NULL;
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        const focus_completion_record_t *record = &core->records[index];
        if (record->occupied && strcmp(record->request.event_id, event_id) == 0) {
            return record;
        }
    }
    return NULL;
}

focus_completion_record_t *focus_completion_core_find_event_mutable(
    focus_completion_core_t *core, const char *event_id)
{
    return (focus_completion_record_t *)focus_completion_core_find_event(core,
                                                                          event_id);
}

bool focus_completion_core_import(focus_completion_core_t *core,
                                  const focus_completion_record_t *record)
{
    if (!core || !record_valid(record) ||
        core->records[record->slot].occupied ||
        focus_completion_core_find_event(core, record->request.event_id)) {
        return false;
    }
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        if (core->records[index].occupied &&
            core->records[index].order == record->order) return false;
    }
    core->records[record->slot] = *record;
    if (record->order >= core->next_order) core->next_order = record->order + 1U;
    return true;
}

size_t focus_completion_core_pending_count(const focus_completion_core_t *core)
{
    if (!core) return 0U;
    size_t count = 0U;
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        if (core->records[index].occupied &&
            core->records[index].state == FOCUS_COMPLETION_RECORD_PENDING) ++count;
    }
    return count;
}

int focus_completion_core_find_reusable_slot(const focus_completion_core_t *core)
{
    if (!core || focus_completion_core_pending_count(core) >=
                     FOCUS_COMPLETION_MAX_PENDING) return -1;
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        if (!core->records[index].occupied) return (int)index;
    }
    int oldest = -1;
    uint64_t oldest_order = UINT64_MAX;
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        const focus_completion_record_t *record = &core->records[index];
        if (record->state == FOCUS_COMPLETION_RECORD_ACKED &&
            record->archive_acked &&
            record->overlay_epoch != core->overlay_epoch &&
            record->order < oldest_order) {
            oldest = (int)index;
            oldest_order = record->order;
        }
    }
    return oldest;
}

bool focus_completion_core_insert(focus_completion_core_t *core,
                                  const focus_completion_record_t *record)
{
    if (!core || !record_valid(record) ||
        focus_completion_core_pending_count(core) >= FOCUS_COMPLETION_MAX_PENDING ||
        focus_completion_core_find_event(core, record->request.event_id)) {
        return false;
    }
    const focus_completion_record_t *prior = &core->records[record->slot];
    if (prior->occupied && !(prior->state == FOCUS_COMPLETION_RECORD_ACKED &&
                             prior->archive_acked &&
                             prior->overlay_epoch != core->overlay_epoch)) {
        return false;
    }
    core->records[record->slot] = *record;
    if (record->order >= core->next_order) core->next_order = record->order + 1U;
    return true;
}

size_t focus_completion_core_pending_slots(const focus_completion_core_t *core,
                                           uint8_t *slots,
                                           size_t capacity)
{
    if (!core || (!slots && capacity)) return 0U;
    size_t count = 0U;
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        const focus_completion_record_t *record = &core->records[index];
        if (record->occupied && record->state == FOCUS_COMPLETION_RECORD_PENDING) {
            if (count < capacity) slots[count] = (uint8_t)index;
            ++count;
        }
    }
    size_t sortable = count < capacity ? count : capacity;
    for (size_t index = 1U; index < sortable; ++index) {
        uint8_t slot = slots[index];
        size_t cursor = index;
        while (cursor > 0U &&
               core->records[slots[cursor - 1U]].order >
                   core->records[slot].order) {
            slots[cursor] = slots[cursor - 1U];
            --cursor;
        }
        slots[cursor] = slot;
    }
    return count;
}

focus_completion_overlay_t focus_completion_core_overlay(
    const focus_completion_core_t *core, const char *occurrence_id)
{
    if (!core || !occurrence_id) return FOCUS_COMPLETION_OVERLAY_NONE;
    const focus_completion_record_t *latest = NULL;
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_RECORDS; ++index) {
        const focus_completion_record_t *record = &core->records[index];
        if (!record->occupied ||
            strcmp(record->request.occurrence_id, occurrence_id) != 0 ||
            (latest && latest->order >= record->order)) continue;
        latest = record;
    }
    if (!latest) return FOCUS_COMPLETION_OVERLAY_NONE;
    if (latest->state == FOCUS_COMPLETION_RECORD_PENDING) {
        return FOCUS_COMPLETION_OVERLAY_PENDING;
    }
    if (latest->overlay_epoch != core->overlay_epoch) {
        return FOCUS_COMPLETION_OVERLAY_NONE;
    }
    switch (latest->receipt_status) {
    case FOCUS_COMPLETION_RECEIPT_APPLIED:
    case FOCUS_COMPLETION_RECEIPT_ALREADY_COMPLETED:
        return FOCUS_COMPLETION_OVERLAY_SYNCED;
    case FOCUS_COMPLETION_RECEIPT_CONFLICT:
        return FOCUS_COMPLETION_OVERLAY_CONFLICT;
    case FOCUS_COMPLETION_RECEIPT_DELETED:
        return FOCUS_COMPLETION_OVERLAY_DELETED;
    default:
        return FOCUS_COMPLETION_OVERLAY_NONE;
    }
}

bool focus_completion_core_occurrence_blocked(const focus_completion_core_t *core,
                                              const char *occurrence_id)
{
    return focus_completion_core_overlay(core, occurrence_id) !=
        FOCUS_COMPLETION_OVERLAY_NONE;
}

void focus_completion_core_connection_reset(focus_completion_core_t *core)
{
    if (!core) return;
    core->client_capable = false;
    core->served_slots = 0U;
}

void focus_completion_core_set_client_capability(focus_completion_core_t *core,
                                                 bool enabled)
{
    if (!core) return;
    core->client_capable = enabled;
    if (!enabled) core->served_slots = 0U;
}

bool focus_completion_core_client_capable(const focus_completion_core_t *core)
{
    return core && core->client_capable;
}

bool focus_completion_core_mark_served(focus_completion_core_t *core,
                                       const char *event_id)
{
    focus_completion_record_t *record = focus_completion_core_find_event_mutable(
        core, event_id);
    if (!record || record->state != FOCUS_COMPLETION_RECORD_PENDING ||
        !core->client_capable) return false;
    core->served_slots |= UINT64_C(1) << record->slot;
    return true;
}

focus_completion_ack_check_t focus_completion_core_check_ack(
    const focus_completion_core_t *core,
    const char *event_id,
    focus_completion_receipt_status_t status,
    const char *message,
    uint8_t *slot)
{
    if (!core || !event_id || !receipt_message_valid(message) ||
        status < FOCUS_COMPLETION_RECEIPT_APPLIED ||
        status > FOCUS_COMPLETION_RECEIPT_DELETED) {
        return FOCUS_COMPLETION_ACK_INVALID;
    }
    const focus_completion_record_t *record = focus_completion_core_find_event(core,
                                                                                event_id);
    if (!record) return FOCUS_COMPLETION_ACK_NOT_SERVED;
    if (slot) *slot = record->slot;
    if (record->state == FOCUS_COMPLETION_RECORD_ACKED) {
        return record->receipt_status == status &&
                   strcmp(record->receipt_message, message) == 0
            ? FOCUS_COMPLETION_ACK_REPLAY : FOCUS_COMPLETION_ACK_CONFLICT;
    }
    return (core->served_slots & (UINT64_C(1) << record->slot)) != 0U
        ? FOCUS_COMPLETION_ACK_NEW : FOCUS_COMPLETION_ACK_NOT_SERVED;
}

bool focus_completion_core_apply_ack(focus_completion_core_t *core,
                                     uint8_t slot,
                                     focus_completion_receipt_status_t status,
                                     const char *message,
                                     uint32_t generation)
{
    if (!core || slot >= FOCUS_COMPLETION_MAX_RECORDS ||
        !receipt_message_valid(message) || generation == 0U ||
        status < FOCUS_COMPLETION_RECEIPT_APPLIED ||
        status > FOCUS_COMPLETION_RECEIPT_DELETED) return false;
    focus_completion_record_t *record = &core->records[slot];
    if (!record->occupied || record->state != FOCUS_COMPLETION_RECORD_PENDING) {
        return false;
    }
    record->state = FOCUS_COMPLETION_RECORD_ACKED;
    record->archive_acked = false;
    record->receipt_status = status;
    memcpy(record->receipt_message, message, strlen(message) + 1U);
    record->overlay_epoch = core->overlay_epoch;
    record->generation = generation;
    core->served_slots &= ~(UINT64_C(1) << slot);
    return true;
}

bool focus_completion_core_mark_archive_ack(focus_completion_core_t *core,
                                             const char *event_id,
                                             uint32_t generation)
{
    if (!core || !event_id || !generation) return false;
    focus_completion_record_t *record = focus_completion_core_find_event_mutable(
        core, event_id);
    if (!record || record->state != FOCUS_COMPLETION_RECORD_ACKED) return false;
    if (record->archive_acked) return true;
    record->archive_acked = true;
    record->generation = generation;
    return true;
}

uint32_t focus_completion_crc32(const void *data, size_t size)
{
    const uint8_t *bytes = data;
    uint32_t crc = UINT32_C(0xffffffff);
    for (size_t index = 0; index < size; ++index) {
        crc ^= bytes[index];
        for (unsigned bit = 0; bit < 8U; ++bit) {
            uint32_t mask = (uint32_t)-(int32_t)(crc & 1U);
            crc = (crc >> 1U) ^ (UINT32_C(0xedb88320) & mask);
        }
    }
    return ~crc;
}

size_t focus_completion_record_encoded_size(void)
{
    return sizeof(focus_completion_record_wire_t);
}

bool focus_completion_record_encode(const focus_completion_record_t *record,
                                    void *encoded,
                                    size_t capacity,
                                    size_t *used)
{
    if (!record_valid(record) || !encoded ||
        capacity < sizeof(focus_completion_record_wire_t)) return false;
    focus_completion_record_wire_t wire;
    memset(&wire, 0, sizeof(wire));
    wire.magic = FOCUS_COMPLETION_RECORD_MAGIC;
    wire.wire_version = FOCUS_COMPLETION_RECORD_WIRE_VERSION;
    wire.generation = record->generation;
    wire.slot = record->slot;
    wire.state = (uint8_t)record->state;
    wire.receipt_status = (uint8_t)record->receipt_status;
    wire.clock_synced = record->request.clock_synced ? 1U : 0U;
    wire.overlay_epoch = record->overlay_epoch;
    wire.order = record->order;
    wire.request_schema_version = record->request.schema_version;
    wire.world_epoch = record->request.world_epoch;
    wire.task_revision = record->request.task_revision;
    wire.completion_version = record->request.completion_version;
    wire.created_at_utc_millis = record->request.created_at_utc_millis;
    memcpy(wire.event_id, record->request.event_id, sizeof(wire.event_id));
    memcpy(wire.device_id, record->request.device_id, sizeof(wire.device_id));
    memcpy(wire.world_id, record->request.world_id, sizeof(wire.world_id));
    memcpy(wire.task_id, record->request.task_id, sizeof(wire.task_id));
    memcpy(wire.occurrence_id, record->request.occurrence_id,
           sizeof(wire.occurrence_id));
    memcpy(wire.boot_id, record->request.boot_id, sizeof(wire.boot_id));
    memcpy(wire.receipt_message, record->receipt_message,
           sizeof(wire.receipt_message));
    wire.archive_acked = record->archive_acked ? 1U : 0U;
    wire.crc32 = focus_completion_crc32(&wire,
                                         offsetof(focus_completion_record_wire_t,
                                                  crc32));
    memcpy(encoded, &wire, sizeof(wire));
    if (used) *used = sizeof(wire);
    return true;
}

bool focus_completion_record_decode(const void *encoded,
                                    size_t size,
                                    uint8_t expected_slot,
                                    focus_completion_record_t *record)
{
    if (!encoded || !record || expected_slot >= FOCUS_COMPLETION_MAX_RECORDS) {
        return false;
    }
    focus_completion_record_wire_t wire;
    memset(&wire, 0, sizeof(wire));
    if (size == sizeof(focus_completion_record_wire_v1_t)) {
        focus_completion_record_wire_v1_t legacy;
        memcpy(&legacy, encoded, sizeof(legacy));
        if (legacy.magic != FOCUS_COMPLETION_RECORD_MAGIC ||
            legacy.wire_version != FOCUS_COMPLETION_RECORD_WIRE_VERSION_V1 ||
            legacy.slot != expected_slot ||
            legacy.crc32 != focus_completion_crc32(
                &legacy, offsetof(focus_completion_record_wire_v1_t, crc32))) {
            return false;
        }
        /* v2 appended the archive bit immediately before CRC. */
        memcpy(&wire, &legacy,
               offsetof(focus_completion_record_wire_v1_t, crc32));
        wire.archive_acked = 0U;
        wire.crc32 = legacy.crc32;
    } else if (size == sizeof(focus_completion_record_wire_t)) {
        memcpy(&wire, encoded, sizeof(wire));
        if (wire.magic != FOCUS_COMPLETION_RECORD_MAGIC ||
            wire.wire_version != FOCUS_COMPLETION_RECORD_WIRE_VERSION ||
            wire.slot != expected_slot || wire.archive_acked > 1U ||
            wire.crc32 != focus_completion_crc32(
                &wire, offsetof(focus_completion_record_wire_t, crc32))) {
            return false;
        }
    } else {
        return false;
    }
    memset(record, 0, sizeof(*record));
    record->occupied = true;
    record->slot = wire.slot;
    record->generation = wire.generation;
    record->order = wire.order;
    record->overlay_epoch = wire.overlay_epoch;
    record->state = (focus_completion_record_state_t)wire.state;
    record->archive_acked = wire.archive_acked != 0U;
    record->receipt_status =
        (focus_completion_receipt_status_t)wire.receipt_status;
    record->request.schema_version = wire.request_schema_version;
    record->request.world_epoch = wire.world_epoch;
    record->request.task_revision = wire.task_revision;
    record->request.completion_version = wire.completion_version;
    record->request.created_at_utc_millis = wire.created_at_utc_millis;
    record->request.clock_synced = wire.clock_synced != 0U;
    memcpy(record->request.event_id, wire.event_id, sizeof(wire.event_id));
    memcpy(record->request.device_id, wire.device_id, sizeof(wire.device_id));
    memcpy(record->request.world_id, wire.world_id, sizeof(wire.world_id));
    memcpy(record->request.task_id, wire.task_id, sizeof(wire.task_id));
    memcpy(record->request.occurrence_id, wire.occurrence_id,
           sizeof(wire.occurrence_id));
    memcpy(record->request.boot_id, wire.boot_id, sizeof(wire.boot_id));
    memcpy(record->receipt_message, wire.receipt_message,
           sizeof(wire.receipt_message));
    return wire.clock_synced <= 1U && wire.archive_acked <= 1U &&
        record_valid(record);
}

size_t focus_completion_meta_encoded_size(void)
{
    return sizeof(focus_completion_meta_wire_t);
}

bool focus_completion_meta_encode(const focus_completion_core_t *core,
                                  uint32_t generation,
                                  void *encoded,
                                  size_t capacity,
                                  size_t *used)
{
    if (!core || !encoded || !generation || !core->overlay_epoch ||
        capacity < sizeof(focus_completion_meta_wire_t)) return false;
    focus_completion_meta_wire_t wire;
    memset(&wire, 0, sizeof(wire));
    wire.magic = FOCUS_COMPLETION_META_MAGIC;
    wire.wire_version = FOCUS_COMPLETION_META_WIRE_VERSION;
    wire.generation = generation;
    wire.overlay_epoch = core->overlay_epoch;
    wire.authoritative_revision_valid = core->authoritative_revision_valid ? 1U : 0U;
    wire.pending_revision_valid = core->pending_revision_valid ? 1U : 0U;
    wire.authoritative_revision = core->authoritative_revision;
    wire.pending_revision = core->pending_revision;
    wire.crc32 = focus_completion_crc32(
        &wire, offsetof(focus_completion_meta_wire_t, crc32));
    memcpy(encoded, &wire, sizeof(wire));
    if (used) *used = sizeof(wire);
    return true;
}

bool focus_completion_meta_decode(const void *encoded,
                                  size_t size,
                                  uint32_t *generation,
                                  uint32_t *overlay_epoch,
                                  bool *authoritative_revision_valid,
                                  int64_t *authoritative_revision,
                                  bool *pending_revision_valid,
                                  int64_t *pending_revision)
{
    if (!encoded || size != sizeof(focus_completion_meta_wire_t) || !generation ||
        !overlay_epoch || !authoritative_revision_valid ||
        !authoritative_revision || !pending_revision_valid || !pending_revision) {
        return false;
    }
    focus_completion_meta_wire_t wire;
    memcpy(&wire, encoded, sizeof(wire));
    if (wire.magic != FOCUS_COMPLETION_META_MAGIC ||
        wire.wire_version != FOCUS_COMPLETION_META_WIRE_VERSION ||
        wire.generation == 0U || wire.overlay_epoch == 0U ||
        wire.authoritative_revision_valid > 1U ||
        wire.pending_revision_valid > 1U ||
        wire.crc32 != focus_completion_crc32(
            &wire, offsetof(focus_completion_meta_wire_t, crc32))) return false;
    *generation = wire.generation;
    *overlay_epoch = wire.overlay_epoch;
    *authoritative_revision_valid = wire.authoritative_revision_valid != 0U;
    *authoritative_revision = wire.authoritative_revision;
    *pending_revision_valid = wire.pending_revision_valid != 0U;
    *pending_revision = wire.pending_revision;
    return true;
}
