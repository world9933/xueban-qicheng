#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define FOCUS_ARCHIVE_ID_BYTES 80U
#define FOCUS_ARCHIVE_DATE_BYTES 11U
#define FOCUS_ARCHIVE_PATH_BYTES 512U
#define FOCUS_ARCHIVE_SHA256_BYTES 32U

typedef enum {
    FOCUS_ARCHIVE_KIND_STUDY = 1,
    FOCUS_ARCHIVE_KIND_COMPLETION = 2,
    FOCUS_ARCHIVE_KIND_DAILY = 3,
} focus_archive_kind_t;

typedef enum {
    FOCUS_ARCHIVE_BOOT_ACTUAL = 1,
    FOCUS_ARCHIVE_BOOT_MIGRATED_EVENT_ID = 2,
} focus_archive_boot_source_t;

typedef enum {
    FOCUS_ARCHIVE_OK = 0,
    FOCUS_ARCHIVE_ALREADY_PRESENT,
    FOCUS_ARCHIVE_CONFLICT,
    FOCUS_ARCHIVE_NO_SPACE,
    FOCUS_ARCHIVE_IO_ERROR,
    FOCUS_ARCHIVE_INVALID,
    FOCUS_ARCHIVE_INJECTED_FAILURE,
} focus_archive_status_t;

typedef enum {
    FOCUS_ARCHIVE_FAIL_NONE = 0,
    FOCUS_ARCHIVE_FAIL_AFTER_OPEN,
    FOCUS_ARCHIVE_FAIL_AFTER_WRITE,
    FOCUS_ARCHIVE_FAIL_AFTER_FLUSH,
    FOCUS_ARCHIVE_FAIL_AFTER_SYNC,
    FOCUS_ARCHIVE_FAIL_AFTER_CLOSE,
    FOCUS_ARCHIVE_FAIL_AFTER_TEMP_VERIFY,
    FOCUS_ARCHIVE_FAIL_AFTER_RENAME,
} focus_archive_failpoint_t;

typedef struct {
    focus_archive_kind_t kind;
    char record_id[FOCUS_ARCHIVE_ID_BYTES];
    char local_date[FOCUS_ARCHIVE_DATE_BYTES];
    char boot_id[FOCUS_ARCHIVE_ID_BYTES];
    focus_archive_boot_source_t boot_id_source;
    const uint8_t *content;
    size_t content_bytes;
    uint8_t content_sha256[FOCUS_ARCHIVE_SHA256_BYTES];
} focus_archive_item_t;

typedef struct {
    focus_archive_status_t status;
    char final_path[FOCUS_ARCHIVE_PATH_BYTES];
    char temp_path[FOCUS_ARCHIVE_PATH_BYTES];
    uint8_t content_sha256[FOCUS_ARCHIVE_SHA256_BYTES];
} focus_archive_write_result_t;

typedef enum {
    FOCUS_ARCHIVE_COMPLETION_NONE = 0,
    FOCUS_ARCHIVE_COMPLETION_APPLIED = 1,
    FOCUS_ARCHIVE_COMPLETION_ALREADY_COMPLETED = 2,
    FOCUS_ARCHIVE_COMPLETION_CONFLICT = 3,
    FOCUS_ARCHIVE_COMPLETION_DELETED = 4,
} focus_archive_completion_status_t;

typedef struct {
    char local_date[FOCUS_ARCHIVE_DATE_BYTES];
    uint32_t effective_seconds;
} focus_archive_study_fact_t;

typedef struct {
    char local_date[FOCUS_ARCHIVE_DATE_BYTES];
    char occurrence_id[FOCUS_ARCHIVE_ID_BYTES];
    char event_id[FOCUS_ARCHIVE_ID_BYTES];
    int64_t created_at_utc_millis;
    bool clock_synced;
    focus_archive_completion_status_t status;
} focus_archive_completion_fact_t;

typedef struct {
    char local_date[FOCUS_ARCHIVE_DATE_BYTES];
    uint64_t effective_seconds;
    uint32_t completed_count;
} focus_archive_daily_row_t;

typedef bool (*focus_archive_study_fact_consumer_t)(
    void *context,
    const focus_archive_study_fact_t *fact);
typedef bool (*focus_archive_completion_fact_consumer_t)(
    void *context,
    const focus_archive_completion_fact_t *fact);

typedef struct {
    focus_archive_study_fact_consumer_t study;
    focus_archive_completion_fact_consumer_t completion;
} focus_archive_scan_consumer_t;

void focus_archive_sha256(const void *data, size_t size,
                          uint8_t digest[FOCUS_ARCHIVE_SHA256_BYTES]);
void focus_archive_sha256_hex(const uint8_t digest[FOCUS_ARCHIVE_SHA256_BYTES],
                              char hex[65]);
bool focus_archive_derive_migration_boot_id(
    const char *event_id,
    char boot_id[FOCUS_ARCHIVE_ID_BYTES]);
bool focus_archive_valid_date(const char *date);
bool focus_archive_daily_backup_name_valid(const char *name);
/* Scan only the two frozen record layouts, without recursion:
 *   records/YYYY-MM-DD/<safe-id>.json
 *   records/unknown/<safe-boot-id>/<safe-id>.json
 * Files are accepted only after path, manifest, record identity and the
 * canonical record SHA-256 agree. Unexpected levels and files are ignored;
 * a corrupt record in an otherwise valid leaf returns CONFLICT. */
focus_archive_status_t focus_archive_scan_records(
    const char *root,
    const focus_archive_scan_consumer_t *consumer,
    void *context);
bool focus_archive_make_paths(const char *root,
                              const focus_archive_item_t *item,
                              char final_path[FOCUS_ARCHIVE_PATH_BYTES],
                              char temp_path[FOCUS_ARCHIVE_PATH_BYTES]);
focus_archive_status_t focus_archive_write_verified(
    const char *root,
    const focus_archive_item_t *item,
    focus_archive_failpoint_t failpoint,
    focus_archive_write_result_t *result);

/* Pure rebuild logic shared by firmware and host tests. UNKNOWN facts use an
 * empty local_date and are deliberately excluded from dated rows. */
size_t focus_archive_rebuild_daily(
    const focus_archive_study_fact_t *study,
    size_t study_count,
    const focus_archive_completion_fact_t *completion,
    size_t completion_count,
    focus_archive_daily_row_t *rows,
    size_t capacity);

/* Remove only valid YYYY-MM-DD.json files in the derived daily directory
 * that are absent from the freshly rebuilt row set. Immutable records and
 * temp/conflict evidence are outside this operation. */
focus_archive_status_t focus_archive_prune_stale_daily(
    const char *root,
    const focus_archive_daily_row_t *rows,
    size_t row_count);

const char *focus_archive_status_name(focus_archive_status_t status);

/* Pure UI mapping kept in the host-tested core. NULL means that normal
 * runtime status text should remain visible. */
const char *focus_archive_user_hint(focus_archive_status_t status,
                                    bool start_blocked,
                                    bool retry_waiting,
                                    size_t unarchived_count);

/* Completion requests are an independent queue: reaching their protocol cap
 * disables new completion submissions, never a study-session start. */
bool focus_archive_study_start_blocked(size_t study_retained,
                                       size_t study_limit,
                                       size_t completion_pending);
