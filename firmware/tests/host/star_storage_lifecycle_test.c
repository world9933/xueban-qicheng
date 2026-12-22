#include "focus_storage_codec.h"

#include <stdio.h>
#include <stdlib.h>

#define CHECK(condition) do { \
    if (!(condition)) { \
        fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #condition); \
        exit(1); \
    } \
} while (0)

static void test_multi_page_blob_budget(void)
{
    CHECK(focus_storage_codec_blob_entries(8192U) == 260U);
    CHECK(focus_storage_codec_blob_entries(4000U) == 127U);
    size_t index_entries = focus_storage_codec_blob_entries(8024U);
    CHECK(index_entries == 255U);
    CHECK(focus_storage_codec_metadata_entries(8024U, 2U, 1U) ==
          2U * index_entries + 1U);
    CHECK(focus_storage_codec_metadata_entries(8024U, 2U, 1U) == 511U);
    /* Twenty legacy descriptors all become recyclable: first commit the full
     * flags index, then commit an empty cleanup index and erase the monolith.
     * The old full+full estimate was 126 entries too conservative. */
    CHECK(focus_storage_codec_blob_entries(4024U) == 129U);
    CHECK(focus_storage_codec_blob_entries(24U) == 3U);
    CHECK(focus_storage_codec_metadata_staged_entries(
              4024U, true, 24U, true, 24U, false, 1U) == 133U);
    CHECK(focus_storage_codec_ack_staged_entries(
              196U, 4024U, true, 24U, true, 24U, false, 1U) == 142U);

    /* A partially ACKed legacy monolith cannot drop individual descriptors. */
    CHECK(focus_storage_codec_ack_staged_entries(
              196U, 4024U, true, 4024U, false,
              4024U, false, 0U) == 138U);

    /* With one pin, unpinned entries are removed immediately and the pinned
     * entry is removed only after RESULT/CLEAR releases it: both cleanup
     * indices must be reserved. */
    CHECK(focus_storage_codec_blob_entries(224U) == 9U);
    CHECK(focus_storage_codec_ack_staged_entries(
              196U, 4024U, true, 224U, true, 24U, true, 0U) == 150U);
    CHECK(focus_storage_codec_blob_entries(108U) == 6U);
    CHECK(focus_storage_codec_ack_staged_entries(
              196U, 4024U, true, 24U, true, 24U, false, 1U) +
              focus_storage_codec_blob_entries(108U) + 126U == 274U);
}

static void test_phone_ack_filters_but_does_not_recycle(void)
{
    uint8_t flags = focus_storage_codec_mark_phone_ack(0);
    CHECK(focus_storage_codec_flags_valid(flags));
    CHECK(!focus_storage_codec_protocol_visible(flags));
    CHECK(!focus_storage_codec_recyclable(flags));
}

static void test_double_ack_two_phase_recycle(void)
{
    uint8_t archive_only = focus_storage_codec_mark_archive_ack(0);
    CHECK(focus_storage_codec_protocol_visible(archive_only));
    CHECK(!focus_storage_codec_recyclable(archive_only));

    uint8_t retiring = focus_storage_codec_mark_phone_ack(archive_only);
    CHECK(focus_storage_codec_flags_valid(retiring));
    CHECK(!focus_storage_codec_protocol_visible(retiring));
    CHECK(focus_storage_codec_recyclable(retiring));

    /* Simulated power loss after the RETIRING index commit: persisted flags
     * remain valid and are safe for the next boot to finish excluding. */
    uint8_t after_reboot = retiring;
    CHECK(focus_storage_codec_recyclable(after_reboot));
}

static void test_frozen_result_pins_double_acked_event_until_clear(void)
{
    uint8_t retiring = focus_storage_codec_mark_archive_ack(
        focus_storage_codec_mark_phone_ack(0));
    CHECK(focus_storage_codec_recyclable(retiring));
    /* append -> RESULT persist fails -> both ACKs may arrive while FROZEN. */
    CHECK(!focus_storage_codec_can_recycle(retiring, true));
    /* A durable CLEARED session removes the frozen pin. */
    CHECK(focus_storage_codec_can_recycle(retiring, false));
}

static void test_orphan_retry_uses_same_unindexed_slot(void)
{
    uint32_t committed_slots = (UINT32_C(1) << 0) | (UINT32_C(1) << 1);
    uint8_t first = focus_storage_codec_first_free_slot(committed_slots, 20);
    CHECK(first == 2U);
    /* Event blob write succeeds but index commit fails: the durable index mask
     * is unchanged, so retry deterministically overwrites the same orphan. */
    uint8_t retry = focus_storage_codec_first_free_slot(committed_slots, 20);
    CHECK(retry == first);
}

static void test_event_json_limit_is_not_truncated(void)
{
    CHECK(focus_storage_codec_event_size_valid(8191U, 8192U));
    CHECK(!focus_storage_codec_event_size_valid(8192U, 8192U));
    CHECK(!focus_storage_codec_event_size_valid(9000U, 8192U));
}

static void test_old_frozen_unknown_requires_stable_migration_boot(void)
{
    const char *event_id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    CHECK(focus_storage_codec_needs_migrated_boot(
        true, true, 0U, event_id));
    CHECK(!focus_storage_codec_needs_migrated_boot(
        false, true, 0U, event_id));
    CHECK(!focus_storage_codec_needs_migrated_boot(
        true, false, 0U, event_id));
    CHECK(!focus_storage_codec_needs_migrated_boot(
        true, true, 1U, event_id));
    CHECK(!focus_storage_codec_needs_migrated_boot(true, true, 0U, ""));
    CHECK(focus_storage_codec_migration_outcome(true, false) ==
          FOCUS_STORAGE_MIGRATION_VOLATILE);
    CHECK(focus_storage_codec_migration_outcome(true, true) ==
          FOCUS_STORAGE_MIGRATION_PERSISTED);
    CHECK(focus_storage_codec_migration_outcome(false, false) ==
          FOCUS_STORAGE_MIGRATION_BLOCKED);
    CHECK(FOCUS_STORAGE_V3_SESSION_WIRE_V1_BYTES == 212U);
    CHECK(FOCUS_STORAGE_V3_SESSION_WIRE_V2_BYTES == 296U);
}

int main(void)
{
    test_multi_page_blob_budget();
    test_phone_ack_filters_but_does_not_recycle();
    test_double_ack_two_phase_recycle();
    test_frozen_result_pins_double_acked_event_until_clear();
    test_orphan_retry_uses_same_unindexed_slot();
    test_event_json_limit_is_not_truncated();
    test_old_frozen_unknown_requires_stable_migration_boot();
    puts("star storage lifecycle host tests: PASS");
    return 0;
}
