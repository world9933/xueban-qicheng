#include "focus_archive_core.h"
#include "focus_completion_core.h"
#include "focus_storage_codec.h"

#include <assert.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

#ifdef _WIN32
#include <direct.h>
#define test_mkdir(path_) _mkdir(path_)
#else
#define test_mkdir(path_) mkdir((path_), 0777)
#endif

static const char *root_path;

static bool path_exists(const char *path)
{
    FILE *file = fopen(path, "rb");
    if (!file) return false;
    fclose(file);
    return true;
}

static void init_item(focus_archive_item_t *item,
                      focus_archive_kind_t kind,
                      const char *id,
                      const char *date,
                      const char *boot,
                      const char *json)
{
    memset(item, 0, sizeof(*item));
    item->kind = kind;
    snprintf(item->record_id, sizeof(item->record_id), "%s", id);
    snprintf(item->local_date, sizeof(item->local_date), "%s", date ? date : "");
    snprintf(item->boot_id, sizeof(item->boot_id), "%s", boot ? boot : "");
    item->boot_id_source = FOCUS_ARCHIVE_BOOT_ACTUAL;
    item->content = (const uint8_t *)json;
    item->content_bytes = strlen(json);
    focus_archive_sha256(json, item->content_bytes, item->content_sha256);
}

static void test_sha_and_migration(void)
{
    uint8_t digest[32];
    char hex[65];
    focus_archive_sha256("abc", 3U, digest);
    focus_archive_sha256_hex(digest, hex);
    assert(strcmp(hex,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad") == 0);
    char first[FOCUS_ARCHIVE_ID_BYTES], second[FOCUS_ARCHIVE_ID_BYTES];
    assert(focus_archive_derive_migration_boot_id(
        "11111111-1111-4111-8111-111111111111", first));
    assert(focus_archive_derive_migration_boot_id(
        "11111111-1111-4111-8111-111111111111", second));
    assert(strcmp(first, second) == 0 && strlen(first) == 36U);
    assert(first[14] == '5');
    assert(first[19] == '8' || first[19] == '9' ||
           first[19] == 'a' || first[19] == 'b');
    assert(focus_archive_derive_migration_boot_id(
        "22222222-2222-4222-8222-222222222222", second));
    assert(strcmp(first, second) != 0);
}

static void test_paths_and_dates(void)
{
    focus_archive_item_t item;
    char final_path[FOCUS_ARCHIVE_PATH_BYTES], temp_path[FOCUS_ARCHIVE_PATH_BYTES];
    init_item(&item, FOCUS_ARCHIVE_KIND_STUDY,
              "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "2028-02-29",
              "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "{}");
    assert(focus_archive_make_paths(root_path, &item, final_path, temp_path));
    assert(strstr(final_path,
        "/StudyPal/records/2028-02-29/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa.json") != NULL);
    item.kind = FOCUS_ARCHIVE_KIND_COMPLETION;
    assert(focus_archive_make_paths(root_path, &item, final_path, temp_path));
    assert(strstr(final_path, "/StudyPal/records/2028-02-29/") != NULL);
    assert(strstr(final_path, "/completions/") == NULL);
    item.local_date[0] = '\0';
    assert(focus_archive_make_paths(root_path, &item, final_path, temp_path));
    assert(strstr(final_path,
        "/StudyPal/records/unknown/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/") != NULL);
    snprintf(item.local_date, sizeof(item.local_date), "%s", "2026-02-29");
    assert(!focus_archive_make_paths(root_path, &item, final_path, temp_path));
    snprintf(item.local_date, sizeof(item.local_date), "%s", "2026-02-31");
    assert(!focus_archive_make_paths(root_path, &item, final_path, temp_path));
    snprintf(item.local_date, sizeof(item.local_date), "%s", "2000-02-29");
    assert(focus_archive_make_paths(root_path, &item, final_path, temp_path));
    snprintf(item.local_date, sizeof(item.local_date), "%s", "1900-02-29");
    assert(!focus_archive_make_paths(root_path, &item, final_path, temp_path));
    snprintf(item.local_date, sizeof(item.local_date), "%s", "2026-09-24");
    snprintf(item.record_id, sizeof(item.record_id), "%s", "..");
    assert(!focus_archive_make_paths(root_path, &item, final_path, temp_path));
    snprintf(item.record_id, sizeof(item.record_id), "%s", "bad:name");
    assert(!focus_archive_make_paths(root_path, &item, final_path, temp_path));
    snprintf(item.record_id, sizeof(item.record_id), "%s", "safe-id");
    item.local_date[0] = '\0';
    snprintf(item.boot_id, sizeof(item.boot_id), "%s", "..");
    assert(!focus_archive_make_paths(root_path, &item, final_path, temp_path));
    assert(focus_archive_daily_backup_name_valid("2028-02-29.json.bak"));
    assert(!focus_archive_daily_backup_name_valid("2026-02-29.json.bak"));
    assert(!focus_archive_daily_backup_name_valid("event.json.bak"));
    assert(!focus_archive_daily_backup_name_valid("../2028-02-29.json.bak"));
}

typedef struct {
    size_t study_count;
    size_t completion_count;
    uint64_t effective_seconds;
} scan_counts_t;

static bool count_study(void *context,
                        const focus_archive_study_fact_t *fact)
{
    scan_counts_t *counts = context;
    ++counts->study_count;
    counts->effective_seconds += fact->effective_seconds;
    return true;
}

static bool count_completion(void *context,
                             const focus_archive_completion_fact_t *fact)
{
    scan_counts_t *counts = context;
    ++counts->completion_count;
    (void)fact;
    return true;
}

static void make_study_envelope(char *output,
                                size_t capacity,
                                const char *session_id,
                                const char *event_id,
                                const char *date,
                                const char *record_boot_id,
                                const char *manifest_boot_id,
                                unsigned seconds,
                                unsigned hashed_seconds)
{
    char canonical[1024];
    int bytes = snprintf(canonical, sizeof(canonical),
        "{\"eventId\":\"%s\",\"kind\":\"FOCUS_SESSION_COMMITTED\","
        "\"sessionId\":\"%s\",\"clockQuality\":\"SYNCED\","
        "\"bootId\":\"%s\",\"bootIdSource\":\"ACTUAL_BOOT\","
        "\"payload\":{\"session\":{\"sessionId\":\"%s\","
        "\"segments\":[{\"localDate\":\"%s\","
        "\"effectiveSeconds\":%u}]}}}",
        event_id, session_id, record_boot_id, session_id, date,
        hashed_seconds);
    assert(bytes > 0 && (size_t)bytes < sizeof(canonical));
    uint8_t digest[FOCUS_ARCHIVE_SHA256_BYTES];
    char digest_hex[65];
    focus_archive_sha256(canonical, (size_t)bytes, digest);
    focus_archive_sha256_hex(digest, digest_hex);
    bytes = snprintf(canonical, sizeof(canonical),
        "{\"eventId\":\"%s\",\"kind\":\"FOCUS_SESSION_COMMITTED\","
        "\"sessionId\":\"%s\",\"clockQuality\":\"SYNCED\","
        "\"bootId\":\"%s\",\"bootIdSource\":\"ACTUAL_BOOT\","
        "\"payload\":{\"session\":{\"sessionId\":\"%s\","
        "\"segments\":[{\"localDate\":\"%s\","
        "\"effectiveSeconds\":%u}]}}}",
        event_id, session_id, record_boot_id, session_id, date, seconds);
    assert(bytes > 0 && (size_t)bytes < sizeof(canonical));
    bytes = snprintf(output, capacity,
        "{\"archiveManifest\":{\"schemaVersion\":1,"
        "\"kind\":\"FOCUS_SESSION_COMMITTED\",\"recordId\":\"%s\","
        "\"sourceSha256\":\"%s\",\"bootId\":\"%s\","
        "\"bootIdSource\":\"ACTUAL_BOOT\",\"localDate\":\"%s\"},"
        "\"record\":%s}", session_id, digest_hex, manifest_boot_id, date,
        canonical);
    assert(bytes > 0 && (size_t)bytes < capacity);
}

static void write_scanner_fixture(const char *scan_root,
                                  const char *path_record_id,
                                  const char *path_date,
                                  const char *boot_id,
                                  const char *envelope)
{
    focus_archive_item_t item;
    init_item(&item, FOCUS_ARCHIVE_KIND_STUDY, path_record_id, path_date,
              boot_id, envelope);
    focus_archive_write_result_t result;
    assert(focus_archive_write_verified(scan_root, &item,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_OK);
}

static void make_completion_envelope(char *output,
                                     size_t capacity,
                                     const char *event_id,
                                     const char *occurrence_id,
                                     int64_t created_at_utc_millis,
                                     const char *request_boot,
                                     const char *manifest_date,
                                     const char *manifest_boot)
{
    char canonical[1024];
    int bytes = snprintf(canonical, sizeof(canonical),
        "{\"request\":{\"eventId\":\"%s\",\"occurrenceId\":\"%s\","
        "\"clockQuality\":\"SYNCED\",\"createdAtUtc\":%lld,"
        "\"bootId\":\"%s\"},\"receipt\":{\"status\":\"APPLIED\","
        "\"message\":\"ok\"}}",
        event_id, occurrence_id, (long long)created_at_utc_millis,
        request_boot);
    assert(bytes > 0 && (size_t)bytes < sizeof(canonical));
    uint8_t digest[FOCUS_ARCHIVE_SHA256_BYTES];
    char digest_hex[65];
    focus_archive_sha256(canonical, (size_t)bytes, digest);
    focus_archive_sha256_hex(digest, digest_hex);
    bytes = snprintf(output, capacity,
        "{\"archiveManifest\":{\"schemaVersion\":1,"
        "\"kind\":\"TASK_COMPLETION_RECEIPT\",\"recordId\":\"%s\","
        "\"sourceSha256\":\"%s\",\"bootId\":\"%s\","
        "\"bootIdSource\":\"ACTUAL_BOOT\",\"localDate\":\"%s\"},"
        "\"record\":%s}", event_id, digest_hex, manifest_boot,
        manifest_date, canonical);
    assert(bytes > 0 && (size_t)bytes < capacity);
}

static void make_legacy_unknown_study_envelope(
    char *output,
    size_t capacity,
    const char *session_id,
    const char *event_id,
    const char *manifest_migration_boot_id,
    const char *record_migration_boot_id)
{
    char canonical[1024];
    int bytes;
    if (record_migration_boot_id) {
        bytes = snprintf(canonical, sizeof(canonical),
            "{\"eventId\":\"%s\",\"kind\":\"FOCUS_SESSION_COMMITTED\","
            "\"sessionId\":\"%s\",\"clockQuality\":\"UNKNOWN\","
            "\"bootId\":\"%s\","
            "\"bootIdSource\":\"MIGRATED_EVENT_ID\","
            "\"payload\":{\"session\":{\"sessionId\":\"%s\","
            "\"segments\":[{\"localDate\":null,"
            "\"effectiveSeconds\":45}]}}}",
            event_id, session_id, record_migration_boot_id, session_id);
    } else {
        bytes = snprintf(canonical, sizeof(canonical),
            "{\"eventId\":\"%s\",\"kind\":\"FOCUS_SESSION_COMMITTED\","
            "\"sessionId\":\"%s\",\"clockQuality\":\"UNKNOWN\","
            "\"payload\":{\"session\":{\"sessionId\":\"%s\","
            "\"segments\":[{\"localDate\":null,"
            "\"effectiveSeconds\":45}]}}}",
            event_id, session_id, session_id);
    }
    assert(bytes > 0 && (size_t)bytes < sizeof(canonical));
    uint8_t digest[FOCUS_ARCHIVE_SHA256_BYTES];
    char digest_hex[65];
    focus_archive_sha256(canonical, (size_t)bytes, digest);
    focus_archive_sha256_hex(digest, digest_hex);
    bytes = snprintf(output, capacity,
        "{\"archiveManifest\":{\"schemaVersion\":1,"
        "\"kind\":\"FOCUS_SESSION_COMMITTED\",\"recordId\":\"%s\","
        "\"sourceSha256\":\"%s\",\"bootId\":\"%s\","
        "\"bootIdSource\":\"MIGRATED_EVENT_ID\",\"localDate\":null},"
        "\"record\":%s}", session_id, digest_hex,
        manifest_migration_boot_id,
        canonical);
    assert(bytes > 0 && (size_t)bytes < capacity);
}

static void make_directory(const char *path)
{
    int result = test_mkdir(path);
    assert(result == 0 || errno == EEXIST);
}

static void write_text(const char *path, const char *text)
{
    FILE *file = fopen(path, "wb");
    assert(file);
    size_t bytes = strlen(text);
    assert(fwrite(text, 1U, bytes, file) == bytes);
    assert(fclose(file) == 0);
}

static void test_bounded_identity_checked_scan(void)
{
    static const char session_id[] =
        "31000000-0000-4000-8000-000000000001";
    static const char renamed_id[] =
        "31000000-0000-4000-8000-000000000002";
    static const char event_id[] =
        "32000000-0000-4000-8000-000000000001";
    static const char boot_id[] =
        "33000000-0000-4000-8000-000000000001";
    static const char nested_id[] =
        "34000000-0000-4000-8000-000000000001";
    const focus_archive_scan_consumer_t consumer = {
        .study = count_study,
        .completion = count_completion,
    };
    char envelope[2048];
    make_study_envelope(envelope, sizeof(envelope), session_id, event_id,
                        "2026-09-24", boot_id, boot_id, 60U, 60U);

    char scan_root[FOCUS_ARCHIVE_PATH_BYTES];
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-bounded",
                    root_path) > 0);
    write_scanner_fixture(scan_root, session_id, "2026-09-24", boot_id,
                          envelope);

    /* A UUID-looking JSON at records root and a deep tree under a legitimate
     * date are both outside the frozen layout and must never be traversed. */
    char path[FOCUS_ARCHIVE_PATH_BYTES];
    assert(snprintf(path, sizeof(path), "%s/StudyPal/records/%s.json",
                    scan_root, renamed_id) > 0);
    write_text(path, "{not-json}");
    assert(snprintf(path, sizeof(path),
                    "%s/StudyPal/records/2026-09-24/%s.json",
                    scan_root, nested_id) > 0);
    make_directory(path);
    char nested[FOCUS_ARCHIVE_PATH_BYTES];
    assert(snprintf(nested, sizeof(nested), "%s/%s.json", path,
                    renamed_id) > 0);
    write_text(nested, "{not-json}");
    scan_counts_t counts = {0};
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_OK);
    assert(counts.study_count == 1U && counts.completion_count == 0U &&
           counts.effective_seconds == 60U);

    /* Copying a valid envelope to a different dated path cannot duplicate
     * its facts because manifest.localDate remains bound to the first path. */
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-copy",
                    root_path) > 0);
    write_scanner_fixture(scan_root, session_id, "2026-09-25", boot_id,
                          envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.study_count == 0U);

    /* Renaming the immutable detail file cannot change its record identity. */
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-rename",
                    root_path) > 0);
    write_scanner_fixture(scan_root, renamed_id, "2026-09-24", boot_id,
                          envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.study_count == 0U);

    /* A record body changed without updating sourceSha256 is diagnostic
     * corruption and cannot influence the derived daily cache. */
    char tampered[2048];
    make_study_envelope(tampered, sizeof(tampered), session_id, event_id,
                        "2026-09-24", boot_id, boot_id, 61U, 60U);
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-tamper",
                    root_path) > 0);
    write_scanner_fixture(scan_root, session_id, "2026-09-24", boot_id,
                          tampered);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.study_count == 0U);

    /* Study boot metadata is likewise bound to its hashed record fields. */
    static const char wrong_boot[] =
        "33000000-0000-4000-8000-000000000099";
    make_study_envelope(tampered, sizeof(tampered), session_id, event_id,
                        "2026-09-24", boot_id, wrong_boot, 60U, 60U);
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-study-boot",
                    root_path) > 0);
    write_scanner_fixture(scan_root, session_id, "2026-09-24", boot_id,
                          tampered);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.study_count == 0U);

    /* Legacy UNKNOWN records intentionally lack boot fields. Their manifest
     * must use the deterministic eventId-derived migration boot and remain
     * bound to that exact unknown directory across retries. */
    char migration_boot[FOCUS_ARCHIVE_ID_BYTES];
    assert(focus_archive_derive_migration_boot_id(event_id, migration_boot));
    char unknown_envelope[2048];
    make_legacy_unknown_study_envelope(unknown_envelope,
        sizeof(unknown_envelope), session_id, event_id, migration_boot, NULL);
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-unknown",
                    root_path) > 0);
    write_scanner_fixture(scan_root, session_id, NULL, migration_boot,
                          unknown_envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_OK);
    assert(counts.study_count == 0U);

    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-unknown-moved",
                    root_path) > 0);
    write_scanner_fixture(scan_root, session_id, NULL, wrong_boot,
                          unknown_envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.study_count == 0U);

    /* Even when record and manifest repeat the same MIGRATED value, it is
     * invalid unless that value is the versioned eventId derivation. */
    make_legacy_unknown_study_envelope(unknown_envelope,
        sizeof(unknown_envelope), session_id, event_id, wrong_boot,
        wrong_boot);
    assert(snprintf(scan_root, sizeof(scan_root),
                    "%s/scan-unknown-forged-migration", root_path) > 0);
    write_scanner_fixture(scan_root, session_id, NULL, wrong_boot,
                          unknown_envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.study_count == 0U);

    /* occurrenceId uses the protocol identifier domain, not path-component
     * rules: ':' and '.' remain legal and feed the daily completion row. */
    static const char completion_id[] =
        "35000000-0000-4000-8000-000000000001";
    char completion_envelope[2048];
    make_completion_envelope(completion_envelope,
        sizeof(completion_envelope), completion_id, "todo:abc.1",
        INT64_C(1790179200000), boot_id, "2026-09-24", boot_id);
    assert(snprintf(scan_root, sizeof(scan_root), "%s/scan-completion",
                    root_path) > 0);
    write_scanner_fixture(scan_root, completion_id, "2026-09-24", boot_id,
                          completion_envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_OK);
    assert(counts.study_count == 0U && counts.completion_count == 1U);

    /* Changing both path and manifest date still cannot move a completion:
     * the trusted date is derived from the hashed createdAtUtc in UTC+8. */
    make_completion_envelope(completion_envelope,
        sizeof(completion_envelope), completion_id, "todo:abc.1",
        INT64_C(1790179200000), boot_id, "2026-09-25", boot_id);
    assert(snprintf(scan_root, sizeof(scan_root),
                    "%s/scan-completion-date", root_path) > 0);
    write_scanner_fixture(scan_root, completion_id, "2026-09-25", boot_id,
                          completion_envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.completion_count == 0U);

    /* Manifest boot identity is also bound to the hashed request boot. */
    make_completion_envelope(completion_envelope,
        sizeof(completion_envelope), completion_id, "todo:abc.1",
        INT64_C(1790179200000), boot_id, "2026-09-24", wrong_boot);
    assert(snprintf(scan_root, sizeof(scan_root),
                    "%s/scan-completion-boot", root_path) > 0);
    write_scanner_fixture(scan_root, completion_id, "2026-09-24", boot_id,
                          completion_envelope);
    memset(&counts, 0, sizeof(counts));
    assert(focus_archive_scan_records(scan_root, &consumer, &counts) ==
           FOCUS_ARCHIVE_CONFLICT);
    assert(counts.completion_count == 0U);
}

static void test_atomic_failpoints_and_idempotence(void)
{
    const focus_archive_failpoint_t points[] = {
        FOCUS_ARCHIVE_FAIL_AFTER_OPEN,
        FOCUS_ARCHIVE_FAIL_AFTER_WRITE,
        FOCUS_ARCHIVE_FAIL_AFTER_FLUSH,
        FOCUS_ARCHIVE_FAIL_AFTER_SYNC,
        FOCUS_ARCHIVE_FAIL_AFTER_CLOSE,
        FOCUS_ARCHIVE_FAIL_AFTER_TEMP_VERIFY,
        FOCUS_ARCHIVE_FAIL_AFTER_RENAME,
    };
    for (size_t index = 0U; index < sizeof(points) / sizeof(points[0]); ++index) {
        char id[FOCUS_ARCHIVE_ID_BYTES];
        snprintf(id, sizeof(id), "00000000-0000-4000-8000-%012u",
                 (unsigned)(index + 1U));
        char json[96];
        snprintf(json, sizeof(json), "{\"kind\":\"FAILPOINT\",\"index\":%u}",
                 (unsigned)index);
        focus_archive_item_t item;
        init_item(&item, FOCUS_ARCHIVE_KIND_STUDY, id, "2026-09-24",
                  "cccccccc-cccc-4ccc-8ccc-cccccccccccc", json);
        focus_archive_write_result_t result;
        assert(focus_archive_write_verified(root_path, &item, points[index],
                                            &result) ==
               FOCUS_ARCHIVE_INJECTED_FAILURE);
        focus_archive_status_t retry = focus_archive_write_verified(
            root_path, &item, FOCUS_ARCHIVE_FAIL_NONE, &result);
        assert(retry == FOCUS_ARCHIVE_OK ||
               retry == FOCUS_ARCHIVE_ALREADY_PRESENT);
        assert(focus_archive_write_verified(root_path, &item,
                   FOCUS_ARCHIVE_FAIL_NONE, &result) ==
               FOCUS_ARCHIVE_ALREADY_PRESENT);
    }

    /* A power cut can leave a short temp even without an injectable stdio
     * short-write primitive. The next pass must discard and reconstruct it. */
    focus_archive_item_t partial;
    init_item(&partial, FOCUS_ARCHIVE_KIND_STUDY,
              "00000000-0000-4000-8000-000000000099", "2026-09-24",
              "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
              "{\"kind\":\"PARTIAL\",\"value\":99}");
    focus_archive_write_result_t result;
    assert(focus_archive_make_paths(root_path, &partial, result.final_path,
                                    result.temp_path));
    FILE *short_temp = fopen(result.temp_path, "wb");
    assert(short_temp);
    assert(fwrite("{\"kind\"", 1U, 7U, short_temp) == 7U);
    assert(fclose(short_temp) == 0);
    assert(focus_archive_write_verified(root_path, &partial,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_OK);
}

static void test_final_conflict_and_temp_quarantine(void)
{
    focus_archive_item_t original, different;
    const char *id = "10000000-0000-4000-8000-000000000001";
    init_item(&original, FOCUS_ARCHIVE_KIND_STUDY, id, "2026-09-25",
              "dddddddd-dddd-4ddd-8ddd-dddddddddddd", "{\"value\":1}");
    init_item(&different, FOCUS_ARCHIVE_KIND_STUDY, id, "2026-09-25",
              "dddddddd-dddd-4ddd-8ddd-dddddddddddd", "{\"value\":2}");
    focus_archive_write_result_t result;
    assert(focus_archive_write_verified(root_path, &original,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_OK);
    assert(focus_archive_write_verified(root_path, &different,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_CONFLICT);
    assert(focus_archive_write_verified(root_path, &original,
               FOCUS_ARCHIVE_FAIL_NONE, &result) ==
           FOCUS_ARCHIVE_ALREADY_PRESENT);

    const char *temp_id = "10000000-0000-4000-8000-000000000002";
    init_item(&original, FOCUS_ARCHIVE_KIND_STUDY, temp_id, "2026-09-25",
              "dddddddd-dddd-4ddd-8ddd-dddddddddddd", "{\"value\":3}");
    assert(focus_archive_make_paths(root_path, &original, result.final_path,
                                    result.temp_path));
    /* Parent exists from the previous record on the same day. */
    static const char wrong_temp[] = "xxxxxxxxxxx";
    assert(strlen(wrong_temp) == original.content_bytes);
    FILE *temp = fopen(result.temp_path, "wb");
    assert(temp);
    assert(fwrite(wrong_temp, 1U, sizeof(wrong_temp) - 1U, temp) ==
           sizeof(wrong_temp) - 1U);
    assert(fclose(temp) == 0);
    assert(focus_archive_write_verified(root_path, &original,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_OK);
    assert(!path_exists(result.temp_path));
    uint8_t evidence_digest[32];
    char evidence_hex[65], evidence_path[FOCUS_ARCHIVE_PATH_BYTES];
    focus_archive_sha256(wrong_temp, sizeof(wrong_temp) - 1U,
                         evidence_digest);
    focus_archive_sha256_hex(evidence_digest, evidence_hex);
    assert(snprintf(evidence_path, sizeof(evidence_path), "%s.conflict-%.16s",
                    result.final_path, evidence_hex) > 0);
    temp = fopen(evidence_path, "rb");
    assert(temp);
    char evidence[sizeof(wrong_temp)] = {0};
    assert(fread(evidence, 1U, sizeof(wrong_temp) - 1U, temp) ==
           sizeof(wrong_temp) - 1U);
    fclose(temp);
    assert(strcmp(evidence, wrong_temp) == 0);
    assert(focus_archive_write_verified(root_path, &original,
               FOCUS_ARCHIVE_FAIL_NONE, &result) ==
           FOCUS_ARCHIVE_ALREADY_PRESENT);
}

static void test_daily_replace_and_rebuild(void)
{
    focus_archive_item_t daily;
    focus_archive_write_result_t result;
    init_item(&daily, FOCUS_ARCHIVE_KIND_DAILY, "2026-09-24",
              "2026-09-24", NULL,
              "{\"schemaVersion\":1,\"effectiveSeconds\":10}");
    assert(focus_archive_write_verified(root_path, &daily,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_OK);
    init_item(&daily, FOCUS_ARCHIVE_KIND_DAILY, "2026-09-24",
              "2026-09-24", NULL,
              "{\"schemaVersion\":1,\"effectiveSeconds\":20}");
    /* A stale complete daily temp belongs to an older derived generation and
     * must never block replacement after a power cut. */
    assert(focus_archive_make_paths(root_path, &daily, result.final_path,
                                    result.temp_path));
    FILE *stale_daily = fopen(result.temp_path, "wb");
    assert(stale_daily);
    static const char stale_json[] =
        "{\"schemaVersion\":1,\"effectiveSeconds\":15}";
    assert(fwrite(stale_json, 1U, sizeof(stale_json) - 1U, stale_daily) ==
           sizeof(stale_json) - 1U);
    assert(fclose(stale_daily) == 0);
    assert(focus_archive_write_verified(root_path, &daily,
               FOCUS_ARCHIVE_FAIL_NONE, &result) == FOCUS_ARCHIVE_OK);
    assert(focus_archive_write_verified(root_path, &daily,
               FOCUS_ARCHIVE_FAIL_AFTER_RENAME, &result) ==
           FOCUS_ARCHIVE_ALREADY_PRESENT);

    enum { DAYS = 65, EXTRA = 4097 };
    focus_archive_study_fact_t *study = calloc(EXTRA, sizeof(*study));
    focus_archive_completion_fact_t completion[5];
    focus_archive_daily_row_t rows[DAYS];
    assert(study);
    for (size_t index = 0U; index < EXTRA; ++index) {
        unsigned day_index = (unsigned)(index % DAYS);
        unsigned year = 2020U + day_index / 28U;
        unsigned day = day_index % 28U + 1U;
        snprintf(study[index].local_date, sizeof(study[index].local_date),
                 "%04u-01-%02u", year, day);
        study[index].effective_seconds = 1U;
    }
    memset(completion, 0, sizeof(completion));
    snprintf(completion[0].local_date, sizeof(completion[0].local_date), "%s", "2020-01-01");
    snprintf(completion[0].occurrence_id, sizeof(completion[0].occurrence_id), "%s", "occurrence-a");
    completion[0].status = FOCUS_ARCHIVE_COMPLETION_APPLIED;
    completion[1] = completion[0];
    completion[1].status = FOCUS_ARCHIVE_COMPLETION_ALREADY_COMPLETED;
    completion[2] = completion[0];
    snprintf(completion[2].occurrence_id, sizeof(completion[2].occurrence_id), "%s", "occurrence-b");
    completion[2].status = FOCUS_ARCHIVE_COMPLETION_CONFLICT;
    completion[3] = completion[2];
    completion[3].status = FOCUS_ARCHIVE_COMPLETION_DELETED;
    completion[4] = completion[0];
    completion[4].local_date[0] = '\0';
    snprintf(completion[4].occurrence_id, sizeof(completion[4].occurrence_id), "%s", "occurrence-unknown");
    size_t count = focus_archive_rebuild_daily(study, EXTRA, completion, 5U,
                                                rows, DAYS);
    assert(count == DAYS);
    uint64_t total = 0U;
    uint32_t completed = 0U;
    for (size_t index = 0U; index < count; ++index) {
        total += rows[index].effective_seconds;
        completed += rows[index].completed_count;
    }
    assert(total == EXTRA);
    assert(completed == 1U);
    free(study);
}

static void set_completion_fact(focus_archive_completion_fact_t *fact,
                                const char *date,
                                const char *occurrence,
                                const char *event_id,
                                bool synced,
                                int64_t created_at)
{
    memset(fact, 0, sizeof(*fact));
    snprintf(fact->local_date, sizeof(fact->local_date), "%s", date);
    snprintf(fact->occurrence_id, sizeof(fact->occurrence_id), "%s",
             occurrence);
    snprintf(fact->event_id, sizeof(fact->event_id), "%s", event_id);
    fact->clock_synced = synced;
    fact->created_at_utc_millis = created_at;
    fact->status = FOCUS_ARCHIVE_COMPLETION_APPLIED;
}

static void test_daily_completion_order_independence(void)
{
    focus_archive_completion_fact_t facts[4], reversed[4];
    set_completion_fact(&facts[0], "2026-09-26", "occurrence-cross",
                        "event-z", true, 2000);
    set_completion_fact(&facts[1], "2026-09-25", "occurrence-cross",
                        "event-a", true, 1000);
    set_completion_fact(&facts[2], "2026-09-27", "occurrence-unknown",
                        "event-dated", true, 3000);
    set_completion_fact(&facts[3], "", "occurrence-unknown",
                        "event-unknown", false, 0);
    for (size_t index = 0U; index < 4U; ++index) {
        reversed[index] = facts[3U - index];
    }
    focus_archive_daily_row_t first[4], second[4];
    size_t first_count = focus_archive_rebuild_daily(
        NULL, 0U, facts, 4U, first, 4U);
    size_t second_count = focus_archive_rebuild_daily(
        NULL, 0U, reversed, 4U, second, 4U);
    assert(first_count == 1U && second_count == first_count);
    assert(memcmp(first, second, first_count * sizeof(first[0])) == 0);
    assert(strcmp(first[0].local_date, "2026-09-25") == 0);
    assert(first[0].completed_count == 1U);
}

static void write_daily_fixture(const char *date, uint32_t completed,
                                char final_path[FOCUS_ARCHIVE_PATH_BYTES])
{
    char json[128];
    int bytes = snprintf(json, sizeof(json),
        "{\"schemaVersion\":1,\"localDate\":\"%s\","
        "\"effectiveSeconds\":0,\"completedCount\":%u}",
        date, (unsigned)completed);
    assert(bytes > 0 && (size_t)bytes < sizeof(json));
    focus_archive_item_t item;
    focus_archive_write_result_t result;
    init_item(&item, FOCUS_ARCHIVE_KIND_DAILY, date, date, NULL, json);
    focus_archive_status_t status = focus_archive_write_verified(
        root_path, &item, FOCUS_ARCHIVE_FAIL_NONE, &result);
    assert(status == FOCUS_ARCHIVE_OK ||
           status == FOCUS_ARCHIVE_ALREADY_PRESENT);
    snprintf(final_path, FOCUS_ARCHIVE_PATH_BYTES, "%s", result.final_path);
}

static void test_daily_prunes_stale_dates(void)
{
    char stale_unknown[FOCUS_ARCHIVE_PATH_BYTES];
    write_daily_fixture("2026-10-01", 1U, stale_unknown);
    assert(path_exists(stale_unknown));

    focus_archive_completion_fact_t unknown_pair[2];
    set_completion_fact(&unknown_pair[0], "2026-10-01", "occ-stale",
                        "event-dated", true, 2000);
    set_completion_fact(&unknown_pair[1], "", "occ-stale",
                        "event-unknown", false, 0);
    focus_archive_daily_row_t rows[2];
    size_t count = focus_archive_rebuild_daily(
        NULL, 0U, unknown_pair, 2U, rows, 2U);
    assert(count == 0U);
    assert(focus_archive_prune_stale_daily(root_path, rows, count) ==
           FOCUS_ARCHIVE_OK);
    assert(!path_exists(stale_unknown));

    char stale_late[FOCUS_ARCHIVE_PATH_BYTES];
    char current_early[FOCUS_ARCHIVE_PATH_BYTES];
    write_daily_fixture("2026-10-03", 1U, stale_late);
    focus_archive_completion_fact_t cross_day[2];
    set_completion_fact(&cross_day[0], "2026-10-03", "occ-cross-prune",
                        "event-late", true, 3000);
    set_completion_fact(&cross_day[1], "2026-10-02", "occ-cross-prune",
                        "event-early", true, 1000);
    count = focus_archive_rebuild_daily(
        NULL, 0U, cross_day, 2U, rows, 2U);
    assert(count == 1U && strcmp(rows[0].local_date, "2026-10-02") == 0);
    write_daily_fixture(rows[0].local_date, rows[0].completed_count,
                        current_early);
    assert(focus_archive_prune_stale_daily(root_path, rows, count) ==
           FOCUS_ARCHIVE_OK);
    assert(!path_exists(stale_late));
    assert(path_exists(current_early));
}

static void test_archive_status_hints(void)
{
    assert(strstr(focus_archive_user_hint(FOCUS_ARCHIVE_OK, true, false, 20U),
                  "队列已满") != NULL);
    assert(strstr(focus_archive_user_hint(FOCUS_ARCHIVE_IO_ERROR, false, true,
                                         1U), "TF卡不可用") != NULL);
    assert(strstr(focus_archive_user_hint(FOCUS_ARCHIVE_NO_SPACE, false, true,
                                         1U), "空间不足") != NULL);
    assert(strstr(focus_archive_user_hint(FOCUS_ARCHIVE_CONFLICT, false, false,
                                         1U), "内容冲突") != NULL);
    assert(focus_archive_user_hint(FOCUS_ARCHIVE_OK, false, false, 0U) == NULL);
    assert(!focus_archive_study_start_blocked(0U, 20U, 20U));
    assert(!focus_archive_study_start_blocked(19U, 20U, 20U));
    assert(focus_archive_study_start_blocked(20U, 20U, 0U));
}

static focus_completion_record_t acked_record(uint8_t slot,
                                               uint64_t order,
                                               bool archive_acked)
{
    focus_completion_record_t record;
    memset(&record, 0, sizeof(record));
    record.occupied = true;
    record.slot = slot;
    record.generation = 2U;
    record.order = order;
    record.overlay_epoch = 1U;
    record.state = FOCUS_COMPLETION_RECORD_ACKED;
    record.archive_acked = archive_acked;
    record.receipt_status = FOCUS_COMPLETION_RECEIPT_APPLIED;
    snprintf(record.receipt_message, sizeof(record.receipt_message), "%s", "ok");
    record.request.schema_version = FOCUS_COMPLETION_SCHEMA_VERSION;
    snprintf(record.request.event_id, sizeof(record.request.event_id),
             "20000000-0000-4000-8000-%012u", (unsigned)slot);
    snprintf(record.request.device_id, sizeof(record.request.device_id), "%s",
             "11111111-1111-4111-8111-111111111111");
    snprintf(record.request.world_id, sizeof(record.request.world_id), "%s",
             "22222222-2222-4222-8222-222222222222");
    record.request.world_epoch = 1U;
    snprintf(record.request.task_id, sizeof(record.request.task_id), "task-%u",
             (unsigned)slot);
    snprintf(record.request.occurrence_id,
             sizeof(record.request.occurrence_id), "occurrence-%u",
             (unsigned)slot);
    record.request.task_revision = 1;
    record.request.completion_version = 1;
    record.request.clock_synced = false;
    snprintf(record.request.boot_id, sizeof(record.request.boot_id), "%s",
             "33333333-3333-4333-8333-333333333333");
    return record;
}

static void test_dual_ack_and_reclaim_headroom(void)
{
    uint8_t flags = focus_storage_codec_mark_phone_ack(0U);
    assert(!focus_storage_codec_recyclable(flags));
    flags = focus_storage_codec_mark_archive_ack(flags);
    assert(focus_storage_codec_recyclable(flags));
    flags = focus_storage_codec_mark_archive_ack(0U);
    assert(!focus_storage_codec_recyclable(flags));
    flags = focus_storage_codec_mark_phone_ack(flags);
    assert(focus_storage_codec_recyclable(flags));

    focus_completion_core_t core;
    focus_completion_core_init(&core);
    for (uint8_t slot = 0U; slot < FOCUS_COMPLETION_MAX_RECORDS; ++slot) {
        focus_completion_record_t record = acked_record(slot, slot + 1U, false);
        assert(focus_completion_core_import(&core, &record));
    }
    focus_completion_core_set_meta(&core, 2U, true, 2, false, 0);
    assert(focus_completion_core_find_reusable_slot(&core) < 0);
    assert(focus_completion_core_mark_archive_ack(
        &core, core.records[0].request.event_id, 3U));
    assert(focus_completion_core_find_reusable_slot(&core) == 0);

    size_t completion_entries = focus_storage_codec_blob_entries(1088U);
    size_t headroom19 = focus_storage_codec_reclaim_headroom_entries(
        19U, 80U, false, 1088U, 256U);
    size_t headroom20 = focus_storage_codec_reclaim_headroom_entries(
        20U, 80U, false, 1088U, 256U);
    assert(headroom20 > headroom19);
    size_t ordinary = completion_entries + headroom20;
    size_t receipt = focus_storage_codec_reclaim_write_required(
        ordinary, headroom20, completion_entries, 1U);
    size_t archive = focus_storage_codec_reclaim_write_required(
        ordinary, headroom20, completion_entries, 0U);
    assert(receipt == headroom20);
    assert(archive + completion_entries == headroom20);
    /* At exactly the reserved boundary an ordinary write is rejected, while
     * receipt/archive reclaim writes can consume it and make progress. */
    assert(headroom20 < ordinary);
    assert(receipt <= headroom20 && archive <= headroom20);
}

int main(int argc, char **argv)
{
    assert(argc == 2);
    root_path = argv[1];
    test_sha_and_migration();
    puts("PASS A05-01 SHA-256 and versioned migration boot UUID");
    test_paths_and_dates();
    puts("PASS A05-02 frozen records paths and strict Gregorian dates");
    test_bounded_identity_checked_scan();
    puts("PASS A05-02B bounded scanner and path/manifest/hash identity binding");
    test_atomic_failpoints_and_idempotence();
    puts("PASS A05-03 temp/flush/fsync/close/readback/rename recovery");
    test_final_conflict_and_temp_quarantine();
    puts("PASS A05-04 final conflict protection and temp evidence quarantine");
    test_daily_replace_and_rebuild();
    puts("PASS A05-05 daily replace, 65 dates, 4097 facts, dedup/status rules");
    test_daily_completion_order_independence();
    puts("PASS A05-05B shuffled completion order is deterministic");
    test_daily_prunes_stale_dates();
    puts("PASS A05-05C stale daily dates are removed after canonical moves");
    test_dual_ack_and_reclaim_headroom();
    puts("PASS A05-06 dual ACK lifecycle and 19-to-20 reclaim headroom");
    test_archive_status_hints();
    puts("PASS A05-07 independent start gate and non-modal status mapping");
    return 0;
}
