#include "focus_completion_core.h"
#include "focus_protocol_cache.h"
#include "focus_protocol_rules.h"

#include <assert.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>

static focus_completion_request_t request_for(unsigned value,
                                              const char *occurrence_id)
{
    focus_completion_request_t request;
    memset(&request, 0, sizeof(request));
    request.schema_version = FOCUS_COMPLETION_SCHEMA_VERSION;
    snprintf(request.event_id, sizeof(request.event_id),
             "00000000-0000-4000-8000-%012u", value);
    snprintf(request.device_id, sizeof(request.device_id), "%s",
             "11111111-1111-4111-8111-111111111111");
    snprintf(request.world_id, sizeof(request.world_id), "%s",
             "22222222-2222-4222-8222-222222222222");
    request.world_epoch = 1U;
    snprintf(request.task_id, sizeof(request.task_id), "task-%u", value);
    snprintf(request.occurrence_id, sizeof(request.occurrence_id), "%s",
             occurrence_id);
    request.task_revision = 7;
    request.completion_version = 3;
    request.created_at_utc_millis = INT64_C(1790265600000) + value;
    request.clock_synced = true;
    snprintf(request.boot_id, sizeof(request.boot_id), "%s",
             "33333333-3333-4333-8333-333333333333");
    return request;
}

static focus_completion_record_t pending_record(unsigned value,
                                                uint8_t slot,
                                                uint64_t order,
                                                uint32_t overlay_epoch,
                                                const char *occurrence_id)
{
    focus_completion_record_t record;
    memset(&record, 0, sizeof(record));
    record.occupied = true;
    record.slot = slot;
    record.generation = 1U;
    record.order = order;
    record.overlay_epoch = overlay_epoch;
    record.state = FOCUS_COMPLETION_RECORD_PENDING;
    record.request = request_for(value, occurrence_id);
    return record;
}

static void test_codec_and_validation(void)
{
    assert(focus_completion_record_encoded_size() == 737U);
    assert(focus_completion_meta_encoded_size() == 44U);
    focus_completion_record_t record = pending_record(1U, 3U, 9U, 2U,
                                                       "occurrence-1");
    assert(focus_completion_request_valid(&record.request));
    uint8_t encoded[FOCUS_COMPLETION_RECORD_ENCODED_MAX];
    size_t used = 0U;
    assert(focus_completion_record_encode(&record, encoded, sizeof(encoded),
                                          &used));
    assert(used == focus_completion_record_encoded_size());
    focus_completion_record_t decoded;
    assert(focus_completion_record_decode(encoded, used, 3U, &decoded));
    assert(decoded.order == 9U);
    assert(strcmp(decoded.request.occurrence_id, "occurrence-1") == 0);
    assert(!decoded.archive_acked);

    /* Shipped 736-byte v1 records remain readable and migrate with a false
     * archive bit, so they cannot be recycled before TF verification. */
    uint8_t legacy[736];
    memcpy(legacy, encoded, 732U);
    uint32_t v1 = 1U;
    memcpy(legacy + 4U, &v1, sizeof(v1));
    uint32_t legacy_crc = focus_completion_crc32(legacy, 732U);
    memcpy(legacy + 732U, &legacy_crc, sizeof(legacy_crc));
    assert(focus_completion_record_decode(legacy, sizeof(legacy), 3U,
                                          &decoded));
    assert(!decoded.archive_acked);
    encoded[41] ^= 0x80U;
    assert(!focus_completion_record_decode(encoded, used, 3U, &decoded));

    record.request.world_epoch = 0U;
    assert(!focus_completion_request_valid(&record.request));
    record.request.world_epoch = 1U;
    record.request.created_at_utc_millis = INT64_C(9007199254740992);
    assert(!focus_completion_request_valid(&record.request));
    record.request.clock_synced = false;
    record.request.created_at_utc_millis = 1;
    assert(!focus_completion_request_valid(&record.request));
    record.request.created_at_utc_millis = 0;
    assert(focus_completion_request_valid(&record.request));
}

static void test_capacity_order_and_reboot(void)
{
    focus_completion_core_t core;
    focus_completion_core_init(&core);
    assert(focus_completion_core_pending_count(&core) == 0U);
    for (unsigned index = 0; index < FOCUS_COMPLETION_MAX_PENDING; ++index) {
        char occurrence[40];
        snprintf(occurrence, sizeof(occurrence), "occurrence-%u", index);
        focus_completion_record_t record = pending_record(
            index + 1U, (uint8_t)index,
            FOCUS_COMPLETION_MAX_PENDING - index, core.overlay_epoch,
            occurrence);
        assert(focus_completion_core_insert(&core, &record));
        if (index == 9U) {
            assert(focus_completion_core_pending_count(&core) == 10U);
        }
    }
    assert(focus_completion_core_pending_count(&core) == 20U);
    assert(focus_completion_core_find_reusable_slot(&core) < 0);
    focus_completion_record_t overflow = pending_record(99U, 20U, 99U,
                                                        core.overlay_epoch,
                                                        "occurrence-overflow");
    assert(!focus_completion_core_insert(&core, &overflow));

    uint8_t slots[FOCUS_COMPLETION_MAX_RECORDS];
    assert(focus_completion_core_pending_slots(&core, slots,
                                               sizeof(slots)) == 20U);
    assert(core.records[slots[0]].order == 1U);
    assert(core.records[slots[19]].order == 20U);

    focus_completion_core_t rebooted;
    focus_completion_core_init(&rebooted);
    uint8_t encoded[FOCUS_COMPLETION_RECORD_ENCODED_MAX];
    for (size_t index = 0; index < FOCUS_COMPLETION_MAX_PENDING; ++index) {
        const focus_completion_record_t *source = &core.records[index];
        size_t used = 0U;
        assert(focus_completion_record_encode(source, encoded, sizeof(encoded),
                                              &used));
        focus_completion_record_t restored;
        assert(focus_completion_record_decode(encoded, used, (uint8_t)index,
                                              &restored));
        assert(focus_completion_core_import(&rebooted, &restored));
    }
    assert(focus_completion_core_pending_count(&rebooted) == 20U);
    assert(rebooted.next_order == 21U);
}

static void test_connection_ack_replay_and_overlay(void)
{
    focus_completion_core_t core;
    focus_completion_core_init(&core);
    focus_completion_record_t first = pending_record(1U, 0U, 1U,
                                                      core.overlay_epoch,
                                                      "occurrence-a");
    focus_completion_record_t second = pending_record(2U, 1U, 2U,
                                                       core.overlay_epoch,
                                                       "occurrence-b");
    assert(focus_completion_core_insert(&core, &first));
    assert(focus_completion_core_insert(&core, &second));
    assert(focus_completion_core_overlay(&core, "occurrence-a") ==
           FOCUS_COMPLETION_OVERLAY_PENDING);
    assert(!focus_completion_core_mark_served(&core, first.request.event_id));

    focus_completion_core_set_client_capability(&core, true);
    assert(focus_completion_core_client_capable(&core));
    assert(focus_completion_core_mark_served(&core, first.request.event_id));
    uint8_t slot = UINT8_MAX;
    assert(focus_completion_core_check_ack(
               &core, second.request.event_id, FOCUS_COMPLETION_RECEIPT_APPLIED,
               "手机已完成", &slot) == FOCUS_COMPLETION_ACK_NOT_SERVED);
    assert(focus_completion_core_check_ack(
               &core, first.request.event_id, FOCUS_COMPLETION_RECEIPT_APPLIED,
               "手机已完成", &slot) == FOCUS_COMPLETION_ACK_NEW);
    assert(slot == 0U);
    assert(focus_completion_core_apply_ack(
        &core, slot, FOCUS_COMPLETION_RECEIPT_APPLIED, "手机已完成", 2U));
    assert(focus_completion_core_pending_count(&core) == 1U);
    assert(focus_completion_core_overlay(&core, "occurrence-a") ==
           FOCUS_COMPLETION_OVERLAY_SYNCED);
    assert(!core.records[slot].archive_acked);

    focus_completion_core_connection_reset(&core);
    assert(!focus_completion_core_client_capable(&core));
    assert(core.served_slots == 0U);
    assert(focus_completion_core_check_ack(
               &core, first.request.event_id, FOCUS_COMPLETION_RECEIPT_APPLIED,
               "手机已完成", &slot) == FOCUS_COMPLETION_ACK_REPLAY);
    assert(focus_completion_core_check_ack(
               &core, first.request.event_id, FOCUS_COMPLETION_RECEIPT_CONFLICT,
               "手机已完成", &slot) == FOCUS_COMPLETION_ACK_CONFLICT);
    assert(focus_completion_core_check_ack(
               &core, first.request.event_id, FOCUS_COMPLETION_RECEIPT_APPLIED,
               "不同回执", &slot) == FOCUS_COMPLETION_ACK_CONFLICT);

    focus_completion_core_set_meta(&core, core.overlay_epoch + 1U, true, 8,
                                   false, 0);
    assert(focus_completion_core_overlay(&core, "occurrence-a") ==
           FOCUS_COMPLETION_OVERLAY_NONE);
    assert(!focus_completion_core_mark_archive_ack(
        &core, "missing", 3U));
    assert(focus_completion_core_mark_archive_ack(
        &core, first.request.event_id, 3U));
    assert(core.records[0].archive_acked);
    assert(focus_completion_core_find_reusable_slot(&core) == 2);
}

static void test_conflict_deleted_and_message_boundary(void)
{
    focus_completion_core_t core;
    focus_completion_core_init(&core);
    focus_completion_record_t conflict = pending_record(1U, 0U, 1U,
                                                         core.overlay_epoch,
                                                         "occurrence-conflict");
    focus_completion_record_t deleted = pending_record(2U, 1U, 2U,
                                                        core.overlay_epoch,
                                                        "occurrence-deleted");
    assert(focus_completion_core_insert(&core, &conflict));
    assert(focus_completion_core_insert(&core, &deleted));
    focus_completion_core_set_client_capability(&core, true);
    assert(focus_completion_core_mark_served(&core, conflict.request.event_id));
    assert(focus_completion_core_mark_served(&core, deleted.request.event_id));
    assert(focus_completion_core_apply_ack(
        &core, 0U, FOCUS_COMPLETION_RECEIPT_CONFLICT, "版本已变化", 2U));
    assert(focus_completion_core_apply_ack(
        &core, 1U, FOCUS_COMPLETION_RECEIPT_DELETED, "任务已删除", 2U));
    assert(focus_completion_core_overlay(&core, "occurrence-conflict") ==
           FOCUS_COMPLETION_OVERLAY_CONFLICT);
    assert(focus_completion_core_overlay(&core, "occurrence-deleted") ==
           FOCUS_COMPLETION_OVERLAY_DELETED);

    char exact[FOCUS_COMPLETION_MESSAGE_BYTES];
    memset(exact, 'x', sizeof(exact) - 1U);
    exact[sizeof(exact) - 1U] = '\0';
    uint8_t slot = UINT8_MAX;
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, exact,
               &slot) == FOCUS_COMPLETION_ACK_CONFLICT);
    char too_long[FOCUS_COMPLETION_MESSAGE_BYTES + 1U];
    memset(too_long, 'x', sizeof(too_long) - 1U);
    too_long[sizeof(too_long) - 1U] = '\0';
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, too_long,
               &slot) == FOCUS_COMPLETION_ACK_INVALID);
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, " \t\r\n",
               &slot) == FOCUS_COMPLETION_ACK_INVALID);
    /* Match Kotlin String.isBlank/Python strip semantics for the frozen wire
     * contract. This covers the ASCII information separators plus the
     * complete Unicode White_Space table beyond ASCII:
     * NEL, NBSP, OGHAM SPACE, U+2000..U+200A, line/paragraph separators,
     * narrow/medium mathematical spaces and ideographic space. */
    const char unicode_blanks[] = {
        (char)0xc2, (char)0x85, (char)0xc2, (char)0xa0,
        (char)0xe1, (char)0x9a, (char)0x80,
        (char)0xe2, (char)0x80, (char)0x80,
        (char)0xe2, (char)0x80, (char)0x81,
        (char)0xe2, (char)0x80, (char)0x82,
        (char)0xe2, (char)0x80, (char)0x83,
        (char)0xe2, (char)0x80, (char)0x84,
        (char)0xe2, (char)0x80, (char)0x85,
        (char)0xe2, (char)0x80, (char)0x86,
        (char)0xe2, (char)0x80, (char)0x87,
        (char)0xe2, (char)0x80, (char)0x88,
        (char)0xe2, (char)0x80, (char)0x89,
        (char)0xe2, (char)0x80, (char)0x8a,
        (char)0xe2, (char)0x80, (char)0xa8,
        (char)0xe2, (char)0x80, (char)0xa9,
        (char)0xe2, (char)0x80, (char)0xaf,
        (char)0xe2, (char)0x81, (char)0x9f,
        (char)0xe3, (char)0x80, (char)0x80, '\0'
    };
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, unicode_blanks,
               &slot) == FOCUS_COMPLETION_ACK_INVALID);
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, "\x1c\x1d\x1e\x1f",
               &slot) == FOCUS_COMPLETION_ACK_INVALID);
    const char unicode_blank_with_text[] = {
        (char)0xe3, (char)0x80, (char)0x80, 'x', '\0'
    };
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, unicode_blank_with_text,
               &slot) == FOCUS_COMPLETION_ACK_CONFLICT);
    const char invalid_utf8[] = { (char)0xf0, (char)0x80, (char)0x80,
                                  (char)0x80, '\0' };
    assert(focus_completion_core_check_ack(
               &core, conflict.request.event_id,
               FOCUS_COMPLETION_RECEIPT_CONFLICT, invalid_utf8,
               &slot) == FOCUS_COMPLETION_ACK_INVALID);
}

static void test_meta_codec_and_crash_windows(void)
{
    focus_completion_core_t core;
    focus_completion_core_init(&core);
    focus_completion_core_set_meta(&core, 4U, true, 10, true, 11);
    uint8_t encoded[FOCUS_COMPLETION_META_ENCODED_MAX];
    size_t used = 0U;
    assert(focus_completion_meta_encode(&core, 7U, encoded, sizeof(encoded),
                                        &used));
    uint32_t generation = 0U;
    uint32_t epoch = 0U;
    bool authoritative_valid = false;
    bool pending_valid = false;
    int64_t authoritative = 0;
    int64_t pending = 0;
    assert(focus_completion_meta_decode(
        encoded, used, &generation, &epoch, &authoritative_valid,
        &authoritative, &pending_valid, &pending));
    assert(generation == 7U && epoch == 4U && authoritative_valid &&
           authoritative == 10 && pending_valid && pending == 11);
    encoded[9] ^= 1U;
    assert(!focus_completion_meta_decode(
        encoded, used, &generation, &epoch, &authoritative_valid,
        &authoritative, &pending_valid, &pending));

    focus_completion_meta_state_t meta = {
        .overlay_epoch = 4U,
        .authoritative_revision_valid = true,
        .authoritative_revision = 10,
    };
    assert(sizeof(meta) <= 48U);
    assert(focus_completion_meta_prepare(&meta, 11));
    assert(meta.pending_revision_valid && meta.pending_revision == 11 &&
           meta.overlay_epoch == 4U);
    focus_completion_meta_state_t failed_qbundle = meta;
    assert(focus_completion_meta_reconcile(&failed_qbundle, true, 10));
    assert(!failed_qbundle.pending_revision_valid &&
           failed_qbundle.authoritative_revision == 10 &&
           failed_qbundle.overlay_epoch == 4U);
    focus_completion_meta_state_t durable_qbundle = meta;
    assert(focus_completion_meta_reconcile(&durable_qbundle, true, 11));
    assert(!durable_qbundle.pending_revision_valid &&
           durable_qbundle.authoritative_revision == 11 &&
           durable_qbundle.overlay_epoch == 5U);
    assert(focus_completion_meta_commit(&meta, 11));
    assert(meta.authoritative_revision == 11 && meta.overlay_epoch == 5U);
    assert(!focus_completion_meta_prepare(&meta, 9));
}

static void test_full_envelope_byte_boundary(void)
{
    const size_t empty_page_envelope_bytes = 247U;
    assert(!focus_completion_response_within_limit(empty_page_envelope_bytes, 1U));
    assert(!focus_completion_response_within_limit(empty_page_envelope_bytes,
                                                   empty_page_envelope_bytes - 1U));
    assert(focus_completion_response_within_limit(empty_page_envelope_bytes,
                                                  empty_page_envelope_bytes));
    assert(focus_completion_response_within_limit(8192U, 8192U));
    assert(!focus_completion_response_within_limit(8193U, 8192U));
}

static void test_connection_scoped_protocol_cache(void)
{
    focus_protocol_cache_t cache;
    memset(&cache, 0, sizeof(cache));
    const char *hash_a =
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const char *hash_b =
        "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    char *response = malloc(16U);
    assert(response);
    memcpy(response, "capability=true", 16U);
    assert(focus_protocol_cache_store(&cache, "same-message", hash_a,
                                      response, free));
    const char *found = NULL;
    assert(focus_protocol_cache_lookup(&cache, "same-message", hash_a,
                                       &found) == FOCUS_PROTOCOL_CACHE_HIT);
    assert(strcmp(found, "capability=true") == 0);
    assert(focus_protocol_cache_lookup(&cache, "same-message", hash_b,
                                       &found) == FOCUS_PROTOCOL_CACHE_CONFLICT);
    focus_protocol_cache_reset(&cache, free);
    assert(focus_protocol_cache_lookup(&cache, "same-message", hash_a,
                                       &found) == FOCUS_PROTOCOL_CACHE_MISS);
}

static void test_retryable_error_contract(void)
{
    assert(focus_protocol_error_retryable("STORAGE_FULL"));
    assert(focus_protocol_error_retryable("CLIENT_CAPABILITIES_REQUIRED"));
    assert(focus_protocol_error_retryable("TASK_COMPLETION_NOT_SERVED"));
    assert(!focus_protocol_error_retryable("INVALID_CLIENT_CAPABILITIES"));
    assert(!focus_protocol_error_retryable("INVALID_TASK_COMPLETION_REQUEST"));
    assert(!focus_protocol_error_retryable("INVALID_TASK_COMPLETION_ACK"));
    assert(!focus_protocol_error_retryable("TASK_COMPLETION_ACK_CONFLICT"));
    assert(!focus_protocol_error_retryable("MESSAGE_TOO_LARGE"));
    assert(!focus_protocol_error_retryable("UNSUPPORTED_MESSAGE"));
}

int main(void)
{
    test_codec_and_validation();
    puts("PASS C04-01 record codec, CRC and fixed request validation");
    test_capacity_order_and_reboot();
    puts("PASS C04-02 0/10/20/full FIFO and reboot reconstruction");
    test_connection_ack_replay_and_overlay();
    puts("PASS C04-03 capability reset, served gate and idempotent ACK replay");
    test_conflict_deleted_and_message_boundary();
    puts("PASS C04-04 conflict/deleted overlays and 191-byte receipt boundary");
    test_meta_codec_and_crash_windows();
    puts("PASS C04-05 authoritative queue two-phase metadata codec");
    test_connection_scoped_protocol_cache();
    puts("PASS C04-06 disconnect clears same-message response cache");
    test_retryable_error_contract();
    puts("PASS C04-07 frozen retryable error mapping");
    test_full_envelope_byte_boundary();
    puts("PASS C04-08 full envelope exact maxBytes boundary, including empty page");
    return 0;
}
