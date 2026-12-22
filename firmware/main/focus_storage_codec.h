#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define FOCUS_STORAGE_EVENT_PHONE_ACK 0x01U
#define FOCUS_STORAGE_EVENT_ARCHIVE_ACK 0x02U
#define FOCUS_STORAGE_EVENT_RETIRING 0x04U
#define FOCUS_STORAGE_EVENT_ALL_FLAGS \
    (FOCUS_STORAGE_EVENT_PHONE_ACK | FOCUS_STORAGE_EVENT_ARCHIVE_ACK | \
     FOCUS_STORAGE_EVENT_RETIRING)
#define FOCUS_STORAGE_LEGACY_SLOT_FLAG 0x80U
#define FOCUS_STORAGE_V3_SESSION_WIRE_V1_BYTES 212U
#define FOCUS_STORAGE_V3_SESSION_WIRE_V2_BYTES 296U

typedef enum {
    FOCUS_STORAGE_MIGRATION_BLOCKED = 0,
    FOCUS_STORAGE_MIGRATION_PERSISTED = 1,
    FOCUS_STORAGE_MIGRATION_VOLATILE = 2,
} focus_storage_migration_outcome_t;

static inline focus_storage_migration_outcome_t
focus_storage_codec_migration_outcome(bool derived, bool persisted)
{
    if (!derived) return FOCUS_STORAGE_MIGRATION_BLOCKED;
    return persisted ? FOCUS_STORAGE_MIGRATION_PERSISTED :
        FOCUS_STORAGE_MIGRATION_VOLATILE;
}

static inline bool focus_storage_codec_needs_migrated_boot(
    bool frozen,
    bool clock_unknown,
    uint32_t boot_source,
    const char *event_id)
{
    return frozen && clock_unknown && boot_source == 0U && event_id &&
        event_id[0] != '\0';
}

static inline bool focus_storage_codec_legacy_slot(uint8_t slot)
{
    return (slot & FOCUS_STORAGE_LEGACY_SLOT_FLAG) != 0;
}

static inline uint8_t focus_storage_codec_legacy_ordinal(uint8_t slot)
{
    return slot & (uint8_t)~FOCUS_STORAGE_LEGACY_SLOT_FLAG;
}

static inline bool focus_storage_codec_slot_valid(uint8_t slot, uint8_t slot_count)
{
    return focus_storage_codec_legacy_slot(slot) ?
        focus_storage_codec_legacy_ordinal(slot) < slot_count : slot < slot_count;
}

static inline size_t focus_storage_codec_blob_entries(size_t bytes)
{
    return 1U + (bytes + 3999U) / 4000U + (bytes + 31U) / 32U;
}

static inline size_t focus_storage_codec_event_index_blob_bytes(
    uint32_t descriptor_count,
    size_t id_bytes)
{
    return 20U + sizeof(uint32_t) +
        (size_t)descriptor_count * (40U + 2U * id_bytes);
}

static inline size_t focus_storage_codec_reclaim_headroom_entries(
    uint32_t descriptor_count,
    size_t id_bytes,
    bool has_legacy_blob,
    size_t completion_rewrite_bytes,
    size_t ack_history_bytes)
{
    size_t entries = 2U * focus_storage_codec_blob_entries(
        completion_rewrite_bytes);
    if (!descriptor_count) return entries;
    entries += focus_storage_codec_blob_entries(
        focus_storage_codec_event_index_blob_bytes(descriptor_count,
                                                   id_bytes));
    entries += focus_storage_codec_blob_entries(
        focus_storage_codec_event_index_blob_bytes(descriptor_count - 1U,
                                                   id_bytes));
    entries += focus_storage_codec_blob_entries(ack_history_bytes);
    return entries + (has_legacy_blob ? 1U : 0U);
}

static inline size_t focus_storage_codec_reclaim_write_required(
    size_t ordinary_required_entries,
    size_t full_reclaim_headroom_entries,
    size_t completion_rewrite_entries,
    size_t completion_followup_writes)
{
    size_t completion_reserve = 2U * completion_rewrite_entries;
    if (full_reclaim_headroom_entries < completion_reserve ||
        ordinary_required_entries < completion_reserve) return SIZE_MAX;
    return ordinary_required_entries - completion_reserve +
        completion_followup_writes * completion_rewrite_entries;
}

static inline size_t focus_storage_codec_metadata_entries(size_t blob_bytes,
                                                          size_t index_writes,
                                                          size_t scalar_erases)
{
    return index_writes * focus_storage_codec_blob_entries(blob_bytes) +
        scalar_erases;
}

static inline size_t focus_storage_codec_metadata_plan_entries(
    size_t flags_index_blob_bytes,
    bool flags_index_write,
    size_t cleanup_index_blob_bytes,
    bool cleanup_index_write,
    size_t scalar_erases)
{
    return (flags_index_write ?
            focus_storage_codec_blob_entries(flags_index_blob_bytes) : 0U) +
        (cleanup_index_write ?
            focus_storage_codec_blob_entries(cleanup_index_blob_bytes) : 0U) +
        scalar_erases;
}

static inline size_t focus_storage_codec_ack_plan_entries(
    size_t ack_history_blob_bytes,
    size_t flags_index_blob_bytes,
    bool flags_index_write,
    size_t cleanup_index_blob_bytes,
    bool cleanup_index_write,
    size_t scalar_erases)
{
    return focus_storage_codec_blob_entries(ack_history_blob_bytes) +
        focus_storage_codec_metadata_plan_entries(
            flags_index_blob_bytes, flags_index_write,
            cleanup_index_blob_bytes, cleanup_index_write, scalar_erases);
}

static inline size_t focus_storage_codec_metadata_staged_entries(
    size_t flags_index_blob_bytes,
    bool flags_index_write,
    size_t immediate_index_blob_bytes,
    bool immediate_index_write,
    size_t deferred_index_blob_bytes,
    bool deferred_index_write,
    size_t scalar_erases)
{
    return (flags_index_write ?
            focus_storage_codec_blob_entries(flags_index_blob_bytes) : 0U) +
        (immediate_index_write ?
            focus_storage_codec_blob_entries(immediate_index_blob_bytes) : 0U) +
        (deferred_index_write ?
            focus_storage_codec_blob_entries(deferred_index_blob_bytes) : 0U) +
        scalar_erases;
}

static inline size_t focus_storage_codec_ack_staged_entries(
    size_t ack_history_blob_bytes,
    size_t flags_index_blob_bytes,
    bool flags_index_write,
    size_t immediate_index_blob_bytes,
    bool immediate_index_write,
    size_t deferred_index_blob_bytes,
    bool deferred_index_write,
    size_t scalar_erases)
{
    return focus_storage_codec_blob_entries(ack_history_blob_bytes) +
        focus_storage_codec_metadata_staged_entries(
            flags_index_blob_bytes, flags_index_write,
            immediate_index_blob_bytes, immediate_index_write,
            deferred_index_blob_bytes, deferred_index_write, scalar_erases);
}

static inline bool focus_storage_codec_event_size_valid(size_t bytes,
                                                         size_t capacity)
{
    return bytes < capacity;
}

static inline bool focus_storage_codec_flags_valid(uint8_t flags)
{
    if (flags & ~FOCUS_STORAGE_EVENT_ALL_FLAGS) return false;
    return !(flags & FOCUS_STORAGE_EVENT_RETIRING) ||
        (flags & (FOCUS_STORAGE_EVENT_PHONE_ACK |
                  FOCUS_STORAGE_EVENT_ARCHIVE_ACK)) ==
            (FOCUS_STORAGE_EVENT_PHONE_ACK | FOCUS_STORAGE_EVENT_ARCHIVE_ACK);
}

static inline uint8_t focus_storage_codec_mark_phone_ack(uint8_t flags)
{
    flags |= FOCUS_STORAGE_EVENT_PHONE_ACK;
    if (flags & FOCUS_STORAGE_EVENT_ARCHIVE_ACK) {
        flags |= FOCUS_STORAGE_EVENT_RETIRING;
    }
    return flags;
}

static inline uint8_t focus_storage_codec_mark_archive_ack(uint8_t flags)
{
    flags |= FOCUS_STORAGE_EVENT_ARCHIVE_ACK;
    if (flags & FOCUS_STORAGE_EVENT_PHONE_ACK) {
        flags |= FOCUS_STORAGE_EVENT_RETIRING;
    }
    return flags;
}

static inline bool focus_storage_codec_protocol_visible(uint8_t flags)
{
    return !(flags & FOCUS_STORAGE_EVENT_PHONE_ACK);
}

static inline bool focus_storage_codec_recyclable(uint8_t flags)
{
    return (flags & (FOCUS_STORAGE_EVENT_PHONE_ACK |
                     FOCUS_STORAGE_EVENT_ARCHIVE_ACK |
                     FOCUS_STORAGE_EVENT_RETIRING)) ==
        (FOCUS_STORAGE_EVENT_PHONE_ACK |
         FOCUS_STORAGE_EVENT_ARCHIVE_ACK |
         FOCUS_STORAGE_EVENT_RETIRING);
}

static inline bool focus_storage_codec_can_recycle(uint8_t flags,
                                                    bool frozen_pin)
{
    return focus_storage_codec_recyclable(flags) && !frozen_pin;
}

static inline uint8_t focus_storage_codec_first_free_slot(uint32_t used_mask,
                                                           uint8_t slot_count)
{
    for (uint8_t slot = 0; slot < slot_count; ++slot) {
        if (!(used_mask & (UINT32_C(1) << slot))) return slot;
    }
    return slot_count;
}
