#ifndef _WIN32
#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif
#endif

#include "focus_archive_core.h"

#include "cJSON.h"
#include "focus_completion_core.h"

#include <errno.h>
#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

#ifdef _WIN32
#include <direct.h>
#include <io.h>
#define archive_mkdir(path_) _mkdir(path_)
#define archive_sync(file_) _commit(_fileno(file_))
#else
#include <unistd.h>
#define archive_mkdir(path_) mkdir((path_), 0777)
#define archive_sync(file_) fsync(fileno(file_))
#endif

typedef struct {
    uint32_t state[8];
    uint64_t bits;
    uint8_t block[64];
    size_t used;
} archive_sha256_t;

static uint32_t rotate_right(uint32_t value, unsigned bits)
{
    return (value >> bits) | (value << (32U - bits));
}

static void sha256_transform(archive_sha256_t *ctx, const uint8_t block[64])
{
    static const uint32_t constants[64] = {
        UINT32_C(0x428a2f98), UINT32_C(0x71374491), UINT32_C(0xb5c0fbcf), UINT32_C(0xe9b5dba5),
        UINT32_C(0x3956c25b), UINT32_C(0x59f111f1), UINT32_C(0x923f82a4), UINT32_C(0xab1c5ed5),
        UINT32_C(0xd807aa98), UINT32_C(0x12835b01), UINT32_C(0x243185be), UINT32_C(0x550c7dc3),
        UINT32_C(0x72be5d74), UINT32_C(0x80deb1fe), UINT32_C(0x9bdc06a7), UINT32_C(0xc19bf174),
        UINT32_C(0xe49b69c1), UINT32_C(0xefbe4786), UINT32_C(0x0fc19dc6), UINT32_C(0x240ca1cc),
        UINT32_C(0x2de92c6f), UINT32_C(0x4a7484aa), UINT32_C(0x5cb0a9dc), UINT32_C(0x76f988da),
        UINT32_C(0x983e5152), UINT32_C(0xa831c66d), UINT32_C(0xb00327c8), UINT32_C(0xbf597fc7),
        UINT32_C(0xc6e00bf3), UINT32_C(0xd5a79147), UINT32_C(0x06ca6351), UINT32_C(0x14292967),
        UINT32_C(0x27b70a85), UINT32_C(0x2e1b2138), UINT32_C(0x4d2c6dfc), UINT32_C(0x53380d13),
        UINT32_C(0x650a7354), UINT32_C(0x766a0abb), UINT32_C(0x81c2c92e), UINT32_C(0x92722c85),
        UINT32_C(0xa2bfe8a1), UINT32_C(0xa81a664b), UINT32_C(0xc24b8b70), UINT32_C(0xc76c51a3),
        UINT32_C(0xd192e819), UINT32_C(0xd6990624), UINT32_C(0xf40e3585), UINT32_C(0x106aa070),
        UINT32_C(0x19a4c116), UINT32_C(0x1e376c08), UINT32_C(0x2748774c), UINT32_C(0x34b0bcb5),
        UINT32_C(0x391c0cb3), UINT32_C(0x4ed8aa4a), UINT32_C(0x5b9cca4f), UINT32_C(0x682e6ff3),
        UINT32_C(0x748f82ee), UINT32_C(0x78a5636f), UINT32_C(0x84c87814), UINT32_C(0x8cc70208),
        UINT32_C(0x90befffa), UINT32_C(0xa4506ceb), UINT32_C(0xbef9a3f7), UINT32_C(0xc67178f2),
    };
    uint32_t words[64];
    for (size_t index = 0U; index < 16U; ++index) {
        words[index] = (uint32_t)block[index * 4U] << 24U |
            (uint32_t)block[index * 4U + 1U] << 16U |
            (uint32_t)block[index * 4U + 2U] << 8U |
            (uint32_t)block[index * 4U + 3U];
    }
    for (size_t index = 16U; index < 64U; ++index) {
        uint32_t s0 = rotate_right(words[index - 15U], 7U) ^
            rotate_right(words[index - 15U], 18U) ^
            (words[index - 15U] >> 3U);
        uint32_t s1 = rotate_right(words[index - 2U], 17U) ^
            rotate_right(words[index - 2U], 19U) ^
            (words[index - 2U] >> 10U);
        words[index] = words[index - 16U] + s0 + words[index - 7U] + s1;
    }
    uint32_t a = ctx->state[0], b = ctx->state[1], c = ctx->state[2],
             d = ctx->state[3], e = ctx->state[4], f = ctx->state[5],
             g = ctx->state[6], h = ctx->state[7];
    for (size_t index = 0U; index < 64U; ++index) {
        uint32_t sum1 = rotate_right(e, 6U) ^ rotate_right(e, 11U) ^
            rotate_right(e, 25U);
        uint32_t choose = (e & f) ^ (~e & g);
        uint32_t t1 = h + sum1 + choose + constants[index] + words[index];
        uint32_t sum0 = rotate_right(a, 2U) ^ rotate_right(a, 13U) ^
            rotate_right(a, 22U);
        uint32_t majority = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = sum0 + majority;
        h = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    ctx->state[0] += a; ctx->state[1] += b; ctx->state[2] += c;
    ctx->state[3] += d; ctx->state[4] += e; ctx->state[5] += f;
    ctx->state[6] += g; ctx->state[7] += h;
}

static void sha256_init(archive_sha256_t *ctx)
{
    static const uint32_t initial[8] = {
        UINT32_C(0x6a09e667), UINT32_C(0xbb67ae85), UINT32_C(0x3c6ef372), UINT32_C(0xa54ff53a),
        UINT32_C(0x510e527f), UINT32_C(0x9b05688c), UINT32_C(0x1f83d9ab), UINT32_C(0x5be0cd19),
    };
    memset(ctx, 0, sizeof(*ctx));
    memcpy(ctx->state, initial, sizeof(initial));
}

static void sha256_update(archive_sha256_t *ctx, const void *data, size_t size)
{
    const uint8_t *bytes = data;
    ctx->bits += (uint64_t)size * 8U;
    while (size) {
        size_t amount = sizeof(ctx->block) - ctx->used;
        if (amount > size) amount = size;
        memcpy(ctx->block + ctx->used, bytes, amount);
        ctx->used += amount;
        bytes += amount;
        size -= amount;
        if (ctx->used == sizeof(ctx->block)) {
            sha256_transform(ctx, ctx->block);
            ctx->used = 0U;
        }
    }
}

static void sha256_finish(archive_sha256_t *ctx, uint8_t digest[32])
{
    ctx->block[ctx->used++] = 0x80U;
    if (ctx->used > 56U) {
        memset(ctx->block + ctx->used, 0, 64U - ctx->used);
        sha256_transform(ctx, ctx->block);
        ctx->used = 0U;
    }
    memset(ctx->block + ctx->used, 0, 56U - ctx->used);
    for (unsigned index = 0U; index < 8U; ++index) {
        ctx->block[63U - index] = (uint8_t)(ctx->bits >> (index * 8U));
    }
    sha256_transform(ctx, ctx->block);
    for (size_t index = 0U; index < 8U; ++index) {
        digest[index * 4U] = (uint8_t)(ctx->state[index] >> 24U);
        digest[index * 4U + 1U] = (uint8_t)(ctx->state[index] >> 16U);
        digest[index * 4U + 2U] = (uint8_t)(ctx->state[index] >> 8U);
        digest[index * 4U + 3U] = (uint8_t)ctx->state[index];
    }
}

void focus_archive_sha256(const void *data, size_t size, uint8_t digest[32])
{
    archive_sha256_t ctx;
    sha256_init(&ctx);
    if (size) sha256_update(&ctx, data, size);
    sha256_finish(&ctx, digest);
}

void focus_archive_sha256_hex(const uint8_t digest[32], char hex[65])
{
    static const char digits[] = "0123456789abcdef";
    for (size_t index = 0U; index < 32U; ++index) {
        hex[index * 2U] = digits[digest[index] >> 4U];
        hex[index * 2U + 1U] = digits[digest[index] & 15U];
    }
    hex[64] = '\0';
}

static bool safe_component(const char *value)
{
    if (!value || !value[0] || strlen(value) >= FOCUS_ARCHIVE_ID_BYTES) {
        return false;
    }
    for (const unsigned char *cursor = (const unsigned char *)value;
         *cursor; ++cursor) {
        bool alpha = (*cursor >= 'a' && *cursor <= 'z') ||
            (*cursor >= 'A' && *cursor <= 'Z');
        bool digit = *cursor >= '0' && *cursor <= '9';
        if (!alpha && !digit && *cursor != '-' && *cursor != '_') return false;
    }
    return true;
}

bool focus_archive_valid_date(const char *date)
{
    if (!date || strlen(date) != 10U || date[4] != '-' || date[7] != '-') {
        return false;
    }
    for (size_t index = 0U; index < 10U; ++index) {
        if (index == 4U || index == 7U) continue;
        if (date[index] < '0' || date[index] > '9') return false;
    }
    int year = (date[0] - '0') * 1000 + (date[1] - '0') * 100 +
        (date[2] - '0') * 10 + date[3] - '0';
    int month = (date[5] - '0') * 10 + date[6] - '0';
    int day = (date[8] - '0') * 10 + date[9] - '0';
    static const uint8_t month_days[12] = {
        31U, 28U, 31U, 30U, 31U, 30U,
        31U, 31U, 30U, 31U, 30U, 31U,
    };
    if (year < 1 || month < 1 || month > 12) return false;
    int maximum = month_days[month - 1];
    bool leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
    if (month == 2 && leap) maximum = 29;
    return day >= 1 && day <= maximum;
}

bool focus_archive_daily_backup_name_valid(const char *name)
{
    if (!name || strlen(name) != 19U || strcmp(name + 10U, ".json.bak")) {
        return false;
    }
    char date[FOCUS_ARCHIVE_DATE_BYTES];
    memcpy(date, name, 10U);
    date[10] = '\0';
    return focus_archive_valid_date(date);
}

#define FOCUS_ARCHIVE_SCAN_MAX_BYTES (12U * 1024U)

static bool uuid_component(const char *value)
{
    if (!value || strlen(value) != 36U) return false;
    for (size_t index = 0U; index < 36U; ++index) {
        if (index == 8U || index == 13U || index == 18U || index == 23U) {
            if (value[index] != '-') return false;
            continue;
        }
        bool digit = value[index] >= '0' && value[index] <= '9';
        bool lower = value[index] >= 'a' && value[index] <= 'f';
        bool upper = value[index] >= 'A' && value[index] <= 'F';
        if (!digit && !lower && !upper) return false;
    }
    return true;
}

static bool record_file_id(const char *name,
                           char record_id[FOCUS_ARCHIVE_ID_BYTES])
{
    if (!name || !record_id) return false;
    size_t bytes = strlen(name);
    if (bytes != 41U || strcmp(name + 36U, ".json") != 0) return false;
    memcpy(record_id, name, 36U);
    record_id[36] = '\0';
    return uuid_component(record_id);
}

static bool path_join(char output[FOCUS_ARCHIVE_PATH_BYTES],
                      const char *left,
                      const char *right)
{
    int written = snprintf(output, FOCUS_ARCHIVE_PATH_BYTES, "%s/%s", left,
                           right);
    return written >= 0 && (size_t)written < FOCUS_ARCHIVE_PATH_BYTES;
}

static bool path_kind(const char *path, bool directory, bool *matches)
{
    if (!path || !matches) return false;
    struct stat info;
#if defined(_WIN32) || defined(ESP_PLATFORM)
    /* ESP's FAT VFS cannot create symbolic links. Windows host fixtures do
     * not create reparse points; POSIX builds use lstat below. */
    if (stat(path, &info) != 0) return false;
#else
    if (lstat(path, &info) != 0) return false;
    if (S_ISLNK(info.st_mode)) {
        *matches = false;
        return true;
    }
#endif
    *matches = directory ? S_ISDIR(info.st_mode) : S_ISREG(info.st_mode);
    return true;
}

static const cJSON *object_item(const cJSON *object, const char *key)
{
    return cJSON_IsObject(object) ?
        cJSON_GetObjectItemCaseSensitive(object, key) : NULL;
}

static const char *string_item(const cJSON *object, const char *key)
{
    const cJSON *value = object_item(object, key);
    return cJSON_IsString(value) ? value->valuestring : NULL;
}

static bool number_u32(const cJSON *value, uint32_t *number)
{
    if (!cJSON_IsNumber(value) || value->valuedouble < 0.0 ||
        value->valuedouble > (double)UINT32_MAX) return false;
    uint32_t converted = (uint32_t)value->valuedouble;
    if ((double)converted != value->valuedouble) return false;
    if (number) *number = converted;
    return true;
}

static bool canonical_record_hash_matches(const cJSON *record,
                                          const char *claimed_hex)
{
    if (!cJSON_IsObject(record) || !claimed_hex ||
        strlen(claimed_hex) != 64U) return false;
    for (size_t index = 0U; index < 64U; ++index) {
        bool digit = claimed_hex[index] >= '0' && claimed_hex[index] <= '9';
        bool lower = claimed_hex[index] >= 'a' && claimed_hex[index] <= 'f';
        if (!digit && !lower) return false;
    }
    char *canonical = cJSON_PrintUnformatted(record);
    if (!canonical) return false;
    uint8_t digest[FOCUS_ARCHIVE_SHA256_BYTES];
    char actual_hex[65];
    focus_archive_sha256(canonical, strlen(canonical), digest);
    cJSON_free(canonical);
    focus_archive_sha256_hex(digest, actual_hex);
    return strcmp(actual_hex, claimed_hex) == 0;
}

static bool manifest_matches_path(const cJSON *manifest,
                                  const char *kind,
                                  const char *record_id,
                                  const char *expected_date,
                                  const char *expected_boot)
{
    const cJSON *schema = object_item(manifest, "schemaVersion");
    const cJSON *local_date = object_item(manifest, "localDate");
    const char *actual_kind = string_item(manifest, "kind");
    const char *actual_record = string_item(manifest, "recordId");
    const char *boot_id = string_item(manifest, "bootId");
    const char *boot_source = string_item(manifest, "bootIdSource");
    if (!cJSON_IsNumber(schema) || schema->valuedouble != 1.0 ||
        !actual_kind || strcmp(actual_kind, kind) != 0 || !actual_record ||
        strcmp(actual_record, record_id) != 0 || !uuid_component(boot_id) ||
        (!boot_source || (strcmp(boot_source, "ACTUAL_BOOT") != 0 &&
                          strcmp(boot_source, "MIGRATED_EVENT_ID") != 0))) {
        return false;
    }
    if (expected_date) {
        return cJSON_IsString(local_date) &&
            strcmp(local_date->valuestring, expected_date) == 0;
    }
    return expected_boot && cJSON_IsNull(local_date) &&
        strcmp(boot_id, expected_boot) == 0;
}

static focus_archive_status_t consume_study_record(
    const cJSON *record,
    const char *record_id,
    const char *expected_date,
    const char *manifest_boot,
    const char *manifest_boot_source,
    const focus_archive_scan_consumer_t *consumer,
    void *context)
{
    const char *kind = string_item(record, "kind");
    const char *top_session = string_item(record, "sessionId");
    const char *event_id = string_item(record, "eventId");
    const char *clock = string_item(record, "clockQuality");
    const char *record_boot = string_item(record, "bootId");
    const char *record_boot_source = string_item(record, "bootIdSource");
    const cJSON *payload = object_item(record, "payload");
    const cJSON *session = object_item(payload, "session");
    const char *nested_session = string_item(session, "sessionId");
    const cJSON *segments = object_item(session, "segments");
    if (!kind || strcmp(kind, "FOCUS_SESSION_COMMITTED") != 0 ||
        !top_session || strcmp(top_session, record_id) != 0 ||
        !nested_session || strcmp(nested_session, record_id) != 0 ||
        !uuid_component(event_id) || !clock || !cJSON_IsArray(segments) ||
        cJSON_GetArraySize(segments) == 0 ||
        (expected_date && strcmp(clock, "SYNCED") != 0) ||
        (!expected_date && strcmp(clock, "UNKNOWN") != 0)) {
        return FOCUS_ARCHIVE_CONFLICT;
    }
    if (record_boot || record_boot_source) {
        if (!record_boot || !record_boot_source ||
            strcmp(record_boot, manifest_boot) != 0 ||
            strcmp(record_boot_source, manifest_boot_source) != 0) {
            return FOCUS_ARCHIVE_CONFLICT;
        }
        if (strcmp(record_boot_source, "MIGRATED_EVENT_ID") == 0) {
            char migrated_boot[FOCUS_ARCHIVE_ID_BYTES];
            if (!focus_archive_derive_migration_boot_id(
                    event_id, migrated_boot) ||
                strcmp(record_boot, migrated_boot) != 0) {
                return FOCUS_ARCHIVE_CONFLICT;
            }
        } else if (strcmp(record_boot_source, "ACTUAL_BOOT") != 0) {
            return FOCUS_ARCHIVE_CONFLICT;
        }
    } else {
        char migrated_boot[FOCUS_ARCHIVE_ID_BYTES];
        if (strcmp(manifest_boot_source, "MIGRATED_EVENT_ID") != 0 ||
            !focus_archive_derive_migration_boot_id(event_id, migrated_boot) ||
            strcmp(migrated_boot, manifest_boot) != 0) {
            return FOCUS_ARCHIVE_CONFLICT;
        }
    }
    size_t index = 0U;
    const cJSON *segment;
    cJSON_ArrayForEach(segment, segments) {
        const cJSON *date = object_item(segment, "localDate");
        uint32_t seconds;
        if (!number_u32(object_item(segment, "effectiveSeconds"), &seconds)) {
            return FOCUS_ARCHIVE_CONFLICT;
        }
        if (!expected_date) {
            if (!cJSON_IsNull(date)) return FOCUS_ARCHIVE_CONFLICT;
        } else {
            if (!cJSON_IsString(date) ||
                !focus_archive_valid_date(date->valuestring) ||
                (index == 0U && strcmp(date->valuestring, expected_date) != 0)) {
                return FOCUS_ARCHIVE_CONFLICT;
            }
        }
        ++index;
    }
    if (!expected_date || !consumer->study) return FOCUS_ARCHIVE_OK;
    cJSON_ArrayForEach(segment, segments) {
        focus_archive_study_fact_t fact = {0};
        const cJSON *date = object_item(segment, "localDate");
        (void)number_u32(object_item(segment, "effectiveSeconds"),
                         &fact.effective_seconds);
        memcpy(fact.local_date, date->valuestring, FOCUS_ARCHIVE_DATE_BYTES);
        if (!consumer->study(context, &fact)) return FOCUS_ARCHIVE_IO_ERROR;
    }
    return FOCUS_ARCHIVE_OK;
}

static focus_archive_completion_status_t completion_status(
    const char *status)
{
    if (!status) return FOCUS_ARCHIVE_COMPLETION_NONE;
    if (strcmp(status, "APPLIED") == 0) {
        return FOCUS_ARCHIVE_COMPLETION_APPLIED;
    }
    if (strcmp(status, "ALREADY_COMPLETED") == 0) {
        return FOCUS_ARCHIVE_COMPLETION_ALREADY_COMPLETED;
    }
    if (strcmp(status, "CONFLICT") == 0) {
        return FOCUS_ARCHIVE_COMPLETION_CONFLICT;
    }
    if (strcmp(status, "DELETED") == 0) {
        return FOCUS_ARCHIVE_COMPLETION_DELETED;
    }
    return FOCUS_ARCHIVE_COMPLETION_NONE;
}

static bool local_date_from_utc_millis(int64_t utc_millis,
                                       char date[FOCUS_ARCHIVE_DATE_BYTES])
{
    if (utc_millis < 1) return false;
    int64_t local_seconds = utc_millis / 1000 + INT64_C(28800);
    int64_t days = local_seconds / INT64_C(86400);
    if (local_seconds < 0 && local_seconds % INT64_C(86400)) --days;
    /* Civil date from days since 1970-01-01. This integer form avoids host
     * timezone APIs and is deterministic on ESP and the Windows harness. */
    int64_t z = days + INT64_C(719468);
    int64_t era = (z >= 0 ? z : z - 146096) / 146097;
    unsigned day_of_era = (unsigned)(z - era * 146097);
    unsigned year_of_era = (day_of_era - day_of_era / 1460 +
        day_of_era / 36524 - day_of_era / 146096) / 365;
    int64_t year = (int64_t)year_of_era + era * 400;
    unsigned day_of_year = day_of_era -
        (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    unsigned month_prime = (5 * day_of_year + 2) / 153;
    unsigned day = day_of_year - (153 * month_prime + 2) / 5 + 1;
    int month = (int)month_prime + (month_prime < 10 ? 3 : -9);
    year += month <= 2;
    if (year < 1 || year > 9999) return false;
    int written = snprintf(date, FOCUS_ARCHIVE_DATE_BYTES, "%04lld-%02u-%02u",
                           (long long)year, (unsigned)month, day);
    return written == 10;
}

static focus_archive_status_t consume_completion_record(
    const cJSON *record,
    const char *record_id,
    const char *expected_date,
    const char *expected_boot,
    const char *manifest_boot,
    const char *manifest_boot_source,
    const focus_archive_scan_consumer_t *consumer,
    void *context)
{
    const cJSON *request = object_item(record, "request");
    const cJSON *receipt = object_item(record, "receipt");
    const char *event_id = string_item(request, "eventId");
    const char *occurrence_id = string_item(request, "occurrenceId");
    const char *clock = string_item(request, "clockQuality");
    const char *request_boot = string_item(request, "bootId");
    focus_archive_completion_status_t status = completion_status(
        string_item(receipt, "status"));
    if (!event_id || strcmp(event_id, record_id) != 0 ||
        !focus_completion_valid_identifier(occurrence_id) ||
        !uuid_component(request_boot) ||
        strcmp(request_boot, manifest_boot) != 0 || !clock ||
        !manifest_boot_source ||
        strcmp(manifest_boot_source, "ACTUAL_BOOT") != 0 ||
        status == FOCUS_ARCHIVE_COMPLETION_NONE ||
        (expected_date && strcmp(clock, "SYNCED") != 0) ||
        (!expected_date && (strcmp(clock, "UNKNOWN") != 0 ||
                            strcmp(request_boot, expected_boot) != 0))) {
        return FOCUS_ARCHIVE_CONFLICT;
    }
    focus_archive_completion_fact_t fact = {0};
    snprintf(fact.occurrence_id, sizeof(fact.occurrence_id), "%s",
             occurrence_id);
    snprintf(fact.event_id, sizeof(fact.event_id), "%s", event_id);
    fact.status = status;
    fact.clock_synced = expected_date != NULL;
    if (expected_date) {
        const cJSON *created = object_item(request, "createdAtUtc");
        if (!cJSON_IsNumber(created) || created->valuedouble < 1.0 ||
            created->valuedouble > 9007199254740991.0 ||
            (double)(int64_t)created->valuedouble != created->valuedouble) {
            return FOCUS_ARCHIVE_CONFLICT;
        }
        fact.created_at_utc_millis = (int64_t)created->valuedouble;
        char derived_date[FOCUS_ARCHIVE_DATE_BYTES];
        if (!local_date_from_utc_millis(fact.created_at_utc_millis,
                                        derived_date) ||
            strcmp(derived_date, expected_date) != 0) {
            return FOCUS_ARCHIVE_CONFLICT;
        }
        memcpy(fact.local_date, expected_date, FOCUS_ARCHIVE_DATE_BYTES);
    } else if (!cJSON_IsNull(object_item(request, "createdAtUtc"))) {
        return FOCUS_ARCHIVE_CONFLICT;
    }
    if (consumer->completion && !consumer->completion(context, &fact)) {
        return FOCUS_ARCHIVE_IO_ERROR;
    }
    return FOCUS_ARCHIVE_OK;
}

static focus_archive_status_t scan_record_file(
    const char *path,
    const char *record_id,
    const char *expected_date,
    const char *expected_boot,
    const focus_archive_scan_consumer_t *consumer,
    void *context)
{
    FILE *file = fopen(path, "rb");
    if (!file) return FOCUS_ARCHIVE_IO_ERROR;
    bool io_ok = fseek(file, 0, SEEK_END) == 0;
    long length = io_ok ? ftell(file) : -1L;
    if (length <= 0L || length > (long)FOCUS_ARCHIVE_SCAN_MAX_BYTES ||
        fseek(file, 0, SEEK_SET) != 0) io_ok = false;
    char *bytes = io_ok ? malloc((size_t)length + 1U) : NULL;
    if (io_ok && !bytes) io_ok = false;
    if (io_ok && fread(bytes, 1U, (size_t)length, file) != (size_t)length) {
        io_ok = false;
    }
    if (fclose(file) != 0) io_ok = false;
    if (!io_ok) {
        free(bytes);
        return FOCUS_ARCHIVE_IO_ERROR;
    }
    bytes[length] = '\0';
    const char *parse_end = NULL;
    cJSON *root = cJSON_ParseWithLengthOpts(
        bytes, (size_t)length + 1U, &parse_end, true);
    free(bytes);
    if (!cJSON_IsObject(root)) {
        cJSON_Delete(root);
        return FOCUS_ARCHIVE_CONFLICT;
    }
    const cJSON *manifest = object_item(root, "archiveManifest");
    const cJSON *record = object_item(root, "record");
    const char *kind = string_item(manifest, "kind");
    const char *source_sha = string_item(manifest, "sourceSha256");
    const char *manifest_boot = string_item(manifest, "bootId");
    const char *manifest_boot_source = string_item(manifest, "bootIdSource");
    focus_archive_status_t status = FOCUS_ARCHIVE_CONFLICT;
    if (kind && canonical_record_hash_matches(record, source_sha) &&
        manifest_matches_path(manifest, kind, record_id, expected_date,
                              expected_boot)) {
        if (strcmp(kind, "FOCUS_SESSION_COMMITTED") == 0) {
            status = consume_study_record(record, record_id, expected_date,
                                          manifest_boot,
                                          manifest_boot_source, consumer,
                                          context);
        } else if (strcmp(kind, "TASK_COMPLETION_RECEIPT") == 0) {
            status = consume_completion_record(
                record, record_id, expected_date, expected_boot,
                manifest_boot, manifest_boot_source, consumer, context);
        }
    }
    cJSON_Delete(root);
    return status;
}

static focus_archive_status_t scan_leaf_directory(
    const char *directory,
    const char *expected_date,
    const char *expected_boot,
    const focus_archive_scan_consumer_t *consumer,
    void *context)
{
    DIR *dir = opendir(directory);
    if (!dir) return errno == ENOENT ? FOCUS_ARCHIVE_OK : FOCUS_ARCHIVE_IO_ERROR;
    focus_archive_status_t status = FOCUS_ARCHIVE_OK;
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        char record_id[FOCUS_ARCHIVE_ID_BYTES];
        if (!record_file_id(entry->d_name, record_id)) continue;
        char path[FOCUS_ARCHIVE_PATH_BYTES];
        bool regular = false;
        if (!path_join(path, directory, entry->d_name) ||
            !path_kind(path, false, &regular)) {
            status = FOCUS_ARCHIVE_IO_ERROR;
            break;
        }
        if (!regular) continue;
        status = scan_record_file(path, record_id, expected_date,
                                  expected_boot, consumer, context);
        if (status != FOCUS_ARCHIVE_OK) break;
    }
    if (closedir(dir) != 0 && status == FOCUS_ARCHIVE_OK) {
        status = FOCUS_ARCHIVE_IO_ERROR;
    }
    return status;
}

static focus_archive_status_t scan_unknown_directory(
    const char *directory,
    const focus_archive_scan_consumer_t *consumer,
    void *context)
{
    DIR *dir = opendir(directory);
    if (!dir) return errno == ENOENT ? FOCUS_ARCHIVE_OK : FOCUS_ARCHIVE_IO_ERROR;
    focus_archive_status_t status = FOCUS_ARCHIVE_OK;
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        if (!uuid_component(entry->d_name)) continue;
        char path[FOCUS_ARCHIVE_PATH_BYTES];
        bool directory_entry = false;
        if (!path_join(path, directory, entry->d_name) ||
            !path_kind(path, true, &directory_entry)) {
            status = FOCUS_ARCHIVE_IO_ERROR;
            break;
        }
        if (!directory_entry) continue;
        status = scan_leaf_directory(path, NULL, entry->d_name, consumer,
                                     context);
        if (status != FOCUS_ARCHIVE_OK) break;
    }
    if (closedir(dir) != 0 && status == FOCUS_ARCHIVE_OK) {
        status = FOCUS_ARCHIVE_IO_ERROR;
    }
    return status;
}

focus_archive_status_t focus_archive_scan_records(
    const char *root,
    const focus_archive_scan_consumer_t *consumer,
    void *context)
{
    if (!root || !root[0] || !consumer) return FOCUS_ARCHIVE_INVALID;
    char records[FOCUS_ARCHIVE_PATH_BYTES];
    int written = snprintf(records, sizeof(records), "%s/StudyPal/records",
                           root);
    if (written < 0 || (size_t)written >= sizeof(records)) {
        return FOCUS_ARCHIVE_INVALID;
    }
    DIR *dir = opendir(records);
    if (!dir) return errno == ENOENT ? FOCUS_ARCHIVE_OK : FOCUS_ARCHIVE_IO_ERROR;
    focus_archive_status_t status = FOCUS_ARCHIVE_OK;
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        bool unknown = strcmp(entry->d_name, "unknown") == 0;
        bool dated = focus_archive_valid_date(entry->d_name);
        if (!unknown && !dated) continue;
        char path[FOCUS_ARCHIVE_PATH_BYTES];
        bool directory_entry = false;
        if (!path_join(path, records, entry->d_name) ||
            !path_kind(path, true, &directory_entry)) {
            status = FOCUS_ARCHIVE_IO_ERROR;
            break;
        }
        if (!directory_entry) continue;
        status = unknown ? scan_unknown_directory(path, consumer, context) :
            scan_leaf_directory(path, entry->d_name, NULL, consumer, context);
        if (status != FOCUS_ARCHIVE_OK) break;
    }
    if (closedir(dir) != 0 && status == FOCUS_ARCHIVE_OK) {
        status = FOCUS_ARCHIVE_IO_ERROR;
    }
    return status;
}

bool focus_archive_derive_migration_boot_id(const char *event_id,
                                             char boot_id[FOCUS_ARCHIVE_ID_BYTES])
{
    static const char prefix[] = "StudyPal/archive-migration-boot/v1:";
    if (!safe_component(event_id) || !boot_id) return false;
    archive_sha256_t ctx;
    uint8_t digest[32];
    sha256_init(&ctx);
    sha256_update(&ctx, prefix, sizeof(prefix) - 1U);
    sha256_update(&ctx, event_id, strlen(event_id));
    sha256_finish(&ctx, digest);
    digest[6] = (uint8_t)((digest[6] & 0x0fU) | 0x50U);
    digest[8] = (uint8_t)((digest[8] & 0x3fU) | 0x80U);
    int written = snprintf(boot_id, FOCUS_ARCHIVE_ID_BYTES,
        "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-"
        "%02x%02x%02x%02x%02x%02x",
        digest[0], digest[1], digest[2], digest[3], digest[4], digest[5],
        digest[6], digest[7], digest[8], digest[9], digest[10], digest[11],
        digest[12], digest[13], digest[14], digest[15]);
    return written == 36;
}

bool focus_archive_make_paths(const char *root,
                              const focus_archive_item_t *item,
                              char final_path[FOCUS_ARCHIVE_PATH_BYTES],
                              char temp_path[FOCUS_ARCHIVE_PATH_BYTES])
{
    if (!root || !root[0] || !item || !final_path || !temp_path ||
        !safe_component(item->record_id) || !item->content ||
        item->content_bytes == 0U ||
        (item->kind != FOCUS_ARCHIVE_KIND_STUDY &&
         item->kind != FOCUS_ARCHIVE_KIND_COMPLETION &&
         item->kind != FOCUS_ARCHIVE_KIND_DAILY)) return false;
    /* Study sessions and completion receipts share the frozen records tree;
     * their immutable UUID filename and manifest kind disambiguate them. */
    const char *kind = item->kind == FOCUS_ARCHIVE_KIND_DAILY ? "daily" :
        "records";
    int written;
    if (item->kind == FOCUS_ARCHIVE_KIND_DAILY) {
        if (!focus_archive_valid_date(item->local_date)) return false;
        written = snprintf(final_path, FOCUS_ARCHIVE_PATH_BYTES,
                           "%s/StudyPal/daily/%s.json", root,
                           item->local_date);
    } else if (item->local_date[0]) {
        if (!focus_archive_valid_date(item->local_date)) return false;
        written = snprintf(final_path, FOCUS_ARCHIVE_PATH_BYTES,
                           "%s/StudyPal/%s/%s/%s.json", root, kind,
                           item->local_date, item->record_id);
    } else {
        if (!safe_component(item->boot_id)) return false;
        written = snprintf(final_path, FOCUS_ARCHIVE_PATH_BYTES,
                           "%s/StudyPal/%s/unknown/%s/%s.json", root, kind,
                           item->boot_id, item->record_id);
    }
    if (written < 0 || (size_t)written >= FOCUS_ARCHIVE_PATH_BYTES) return false;
    written = snprintf(temp_path, FOCUS_ARCHIVE_PATH_BYTES, "%s.tmp",
                       final_path);
    return written >= 0 && (size_t)written < FOCUS_ARCHIVE_PATH_BYTES;
}

static focus_archive_status_t io_status(void)
{
    return errno == ENOSPC ? FOCUS_ARCHIVE_NO_SPACE : FOCUS_ARCHIVE_IO_ERROR;
}

static bool make_parent_directories(const char *path)
{
    char copy[FOCUS_ARCHIVE_PATH_BYTES];
    size_t size = strlen(path);
    if (!size || size >= sizeof(copy)) return false;
    memcpy(copy, path, size + 1U);
    for (size_t index = 1U; index < size; ++index) {
        if (copy[index] != '/' && copy[index] != '\\') continue;
#ifdef _WIN32
        if (index == 2U && copy[1] == ':') continue;
#endif
        char saved = copy[index];
        copy[index] = '\0';
        if (archive_mkdir(copy) != 0 && errno != EEXIST) return false;
        copy[index] = saved;
    }
    return true;
}

static bool file_digest(const char *path, uint8_t digest[32], size_t *bytes)
{
    FILE *file = fopen(path, "rb");
    if (!file) return false;
    archive_sha256_t ctx;
    sha256_init(&ctx);
    uint8_t buffer[1024];
    size_t total = 0U;
    bool ok = true;
    while (!feof(file)) {
        size_t got = fread(buffer, 1U, sizeof(buffer), file);
        if (got) {
            sha256_update(&ctx, buffer, got);
            total += got;
        }
        if (ferror(file)) { ok = false; break; }
    }
    if (fclose(file) != 0) ok = false;
    if (!ok) return false;
    sha256_finish(&ctx, digest);
    if (bytes) *bytes = total;
    return true;
}

static bool file_matches(const char *path, const focus_archive_item_t *item)
{
    uint8_t digest[32];
    size_t bytes = 0U;
    return file_digest(path, digest, &bytes) && bytes == item->content_bytes &&
        memcmp(digest, item->content_sha256, sizeof(digest)) == 0;
}

static bool file_exists(const char *path)
{
    struct stat info;
    return stat(path, &info) == 0;
}

static focus_archive_status_t discard_or_quarantine_temp(
    const focus_archive_item_t *item,
    const char *final_path,
    const char *temp_path)
{
    uint8_t digest[32];
    size_t bytes = 0U;
    bool readable = file_digest(temp_path, digest, &bytes);
    if (item->kind == FOCUS_ARCHIVE_KIND_DAILY || !readable ||
        bytes != item->content_bytes) {
        return remove(temp_path) == 0 ? FOCUS_ARCHIVE_OK : io_status();
    }

    /* A complete, wrong immutable temp is not authoritative (NVS is), but is
     * useful forensic evidence. Isolate it under a digest-derived bounded
     * name, then reconstruct the requested bytes from NVS. */
    char hex[65];
    char conflict_path[FOCUS_ARCHIVE_PATH_BYTES];
    focus_archive_sha256_hex(digest, hex);
    int written = snprintf(conflict_path, sizeof(conflict_path),
                           "%s.conflict-%.16s", final_path, hex);
    if (written < 0 || (size_t)written >= sizeof(conflict_path)) {
        return FOCUS_ARCHIVE_INVALID;
    }
    if (file_exists(conflict_path)) {
        uint8_t existing_digest[32];
        size_t existing_bytes = 0U;
        if (!file_digest(conflict_path, existing_digest, &existing_bytes) ||
            existing_bytes != bytes ||
            memcmp(existing_digest, digest, sizeof(digest)) != 0) {
            return FOCUS_ARCHIVE_IO_ERROR;
        }
        return remove(temp_path) == 0 ? FOCUS_ARCHIVE_OK : io_status();
    }
    return rename(temp_path, conflict_path) == 0 ? FOCUS_ARCHIVE_OK :
        io_status();
}

static focus_archive_status_t injected(focus_archive_failpoint_t configured,
                                       focus_archive_failpoint_t reached)
{
    return configured == reached ? FOCUS_ARCHIVE_INJECTED_FAILURE :
        FOCUS_ARCHIVE_OK;
}

focus_archive_status_t focus_archive_write_verified(
    const char *root,
    const focus_archive_item_t *item,
    focus_archive_failpoint_t failpoint,
    focus_archive_write_result_t *result)
{
    focus_archive_write_result_t local;
    if (!result) result = &local;
    memset(result, 0, sizeof(*result));
    result->status = FOCUS_ARCHIVE_INVALID;
    uint8_t actual[32];
    if (!root || !item || !item->content || !item->content_bytes) {
        return result->status;
    }
    focus_archive_sha256(item->content, item->content_bytes, actual);
    if (memcmp(actual, item->content_sha256, sizeof(actual)) != 0 ||
        !focus_archive_make_paths(root, item, result->final_path,
                                  result->temp_path)) {
        return result->status;
    }
    memcpy(result->content_sha256, actual, sizeof(actual));

    char backup_path[FOCUS_ARCHIVE_PATH_BYTES];
    int backup_written = snprintf(backup_path, sizeof(backup_path), "%s.bak",
                                  result->final_path);
    if (backup_written < 0 || (size_t)backup_written >= sizeof(backup_path)) {
        return result->status;
    }

    if (file_exists(result->final_path)) {
        if (file_matches(result->final_path, item)) {
            remove(result->temp_path);
            if (item->kind == FOCUS_ARCHIVE_KIND_DAILY) remove(backup_path);
            result->status = FOCUS_ARCHIVE_ALREADY_PRESENT;
            return result->status;
        }
        if (item->kind != FOCUS_ARCHIVE_KIND_DAILY) {
            remove(result->temp_path);
            result->status = FOCUS_ARCHIVE_CONFLICT;
            return result->status;
        }
    }
    if (!make_parent_directories(result->final_path)) {
        result->status = io_status();
        return result->status;
    }

    /* A verified temp from a prior power cut can advance directly to rename.
     * Empty/partial temps are discarded; a complete wrong immutable temp is
     * quarantined as evidence. Neither can override the NVS authority. */
    bool temp_exists = file_exists(result->temp_path);
    bool temp_ready = temp_exists && file_matches(result->temp_path, item);
    if (temp_exists && !temp_ready) {
        result->status = discard_or_quarantine_temp(
            item, result->final_path, result->temp_path);
        if (result->status != FOCUS_ARCHIVE_OK) {
            return result->status;
        }
    }
    if (!temp_ready) {
        FILE *file = fopen(result->temp_path, "wb");
        if (!file) { result->status = io_status(); return result->status; }
        if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_OPEN) !=
                FOCUS_ARCHIVE_OK) {
            fclose(file);
            result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
            return result->status;
        }
        if (fwrite(item->content, 1U, item->content_bytes, file) !=
            item->content_bytes) {
            fclose(file);
            result->status = io_status();
            return result->status;
        }
        if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_WRITE) !=
                FOCUS_ARCHIVE_OK) {
            fclose(file);
            result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
            return result->status;
        }
        if (fflush(file) != 0) {
            fclose(file);
            result->status = io_status();
            return result->status;
        }
        if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_FLUSH) !=
                FOCUS_ARCHIVE_OK) {
            fclose(file);
            result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
            return result->status;
        }
        if (archive_sync(file) != 0) {
            fclose(file);
            result->status = io_status();
            return result->status;
        }
        if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_SYNC) !=
                FOCUS_ARCHIVE_OK) {
            fclose(file);
            result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
            return result->status;
        }
        if (fclose(file) != 0) {
            result->status = io_status();
            return result->status;
        }
        if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_CLOSE) !=
                FOCUS_ARCHIVE_OK) {
            result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
            return result->status;
        }
        if (!file_matches(result->temp_path, item)) {
            result->status = FOCUS_ARCHIVE_IO_ERROR;
            return result->status;
        }
    }
    if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_TEMP_VERIFY) !=
            FOCUS_ARCHIVE_OK) {
        result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
        return result->status;
    }
    if (file_exists(result->final_path)) {
        bool same = file_matches(result->final_path, item);
        if (same) {
            remove(result->temp_path);
            if (item->kind == FOCUS_ARCHIVE_KIND_DAILY) remove(backup_path);
            result->status = FOCUS_ARCHIVE_ALREADY_PRESENT;
            return result->status;
        }
        if (item->kind != FOCUS_ARCHIVE_KIND_DAILY) {
            remove(result->temp_path);
            result->status = FOCUS_ARCHIVE_CONFLICT;
            return result->status;
        }
    }
    bool daily_backup = false;
    if (item->kind == FOCUS_ARCHIVE_KIND_DAILY &&
        file_exists(result->final_path)) {
        remove(backup_path);
        if (rename(result->final_path, backup_path) != 0) {
            result->status = io_status();
            return result->status;
        }
        daily_backup = true;
    }
    if (rename(result->temp_path, result->final_path) != 0) {
        if (daily_backup && !file_exists(result->final_path)) {
            (void)rename(backup_path, result->final_path);
        }
        if (file_exists(result->final_path)) {
            bool same = file_matches(result->final_path, item);
            remove(result->temp_path);
            result->status = same ? FOCUS_ARCHIVE_ALREADY_PRESENT :
                FOCUS_ARCHIVE_CONFLICT;
        } else {
            result->status = io_status();
        }
        return result->status;
    }
    if (injected(failpoint, FOCUS_ARCHIVE_FAIL_AFTER_RENAME) !=
            FOCUS_ARCHIVE_OK) {
        result->status = FOCUS_ARCHIVE_INJECTED_FAILURE;
        return result->status;
    }
    result->status = file_matches(result->final_path, item) ?
        FOCUS_ARCHIVE_OK : FOCUS_ARCHIVE_IO_ERROR;
    if ((result->status == FOCUS_ARCHIVE_OK ||
         result->status == FOCUS_ARCHIVE_ALREADY_PRESENT) && daily_backup) {
        remove(backup_path);
    }
    return result->status;
}

static int row_compare(const void *left, const void *right)
{
    const focus_archive_daily_row_t *a = left;
    const focus_archive_daily_row_t *b = right;
    return strcmp(a->local_date, b->local_date);
}

static focus_archive_daily_row_t *daily_row(focus_archive_daily_row_t *rows,
                                             size_t *count,
                                             size_t capacity,
                                             const char *date)
{
    if (!focus_archive_valid_date(date)) return NULL;
    for (size_t index = 0U; index < *count; ++index) {
        if (strcmp(rows[index].local_date, date) == 0) return &rows[index];
    }
    if (*count >= capacity) return NULL;
    focus_archive_daily_row_t *row = &rows[(*count)++];
    memset(row, 0, sizeof(*row));
    memcpy(row->local_date, date, FOCUS_ARCHIVE_DATE_BYTES);
    return row;
}

static bool completion_success(const focus_archive_completion_fact_t *fact)
{
    return fact->status == FOCUS_ARCHIVE_COMPLETION_APPLIED ||
        fact->status == FOCUS_ARCHIVE_COMPLETION_ALREADY_COMPLETED;
}

static int completion_canonical_compare(
    const focus_archive_completion_fact_t *left,
    const focus_archive_completion_fact_t *right)
{
    /* UNKNOWN sorts first so an occurrence born without trusted time is never
     * reassigned to a later dated duplicate. Synced facts then use earliest
     * immutable createdAtUtc and eventId as a stable final tie-break. */
    if (left->clock_synced != right->clock_synced) {
        return left->clock_synced ? 1 : -1;
    }
    if (left->clock_synced &&
        left->created_at_utc_millis != right->created_at_utc_millis) {
        return left->created_at_utc_millis < right->created_at_utc_millis ?
            -1 : 1;
    }
    return strcmp(left->event_id, right->event_id);
}

size_t focus_archive_rebuild_daily(
    const focus_archive_study_fact_t *study,
    size_t study_count,
    const focus_archive_completion_fact_t *completion,
    size_t completion_count,
    focus_archive_daily_row_t *rows,
    size_t capacity)
{
    if ((!study && study_count) || (!completion && completion_count) ||
        (!rows && capacity)) return SIZE_MAX;
    if (rows && capacity) memset(rows, 0, capacity * sizeof(*rows));
    size_t count = 0U;
    for (size_t index = 0U; index < study_count; ++index) {
        if (!study[index].local_date[0]) continue;
        focus_archive_daily_row_t *row = daily_row(rows, &count, capacity,
                                                   study[index].local_date);
        if (!row || UINT64_MAX - row->effective_seconds <
                        study[index].effective_seconds) return SIZE_MAX;
        row->effective_seconds += study[index].effective_seconds;
    }
    for (size_t index = 0U; index < completion_count; ++index) {
        const focus_archive_completion_fact_t *fact = &completion[index];
        if (!completion_success(fact)) continue;
        bool canonical = true;
        for (size_t other = 0U; other < completion_count; ++other) {
            if (other == index || !completion_success(&completion[other]) ||
                strcmp(completion[other].occurrence_id,
                       fact->occurrence_id) != 0) continue;
            int order = completion_canonical_compare(&completion[other], fact);
            if (order < 0 || (order == 0 && other < index)) {
                canonical = false;
                break;
            }
        }
        if (!canonical || !fact->local_date[0]) continue;
        focus_archive_daily_row_t *row = daily_row(rows, &count, capacity,
                                                   fact->local_date);
        if (!row) return SIZE_MAX;
        ++row->completed_count;
    }
    qsort(rows, count, sizeof(*rows), row_compare);
    return count;
}

focus_archive_status_t focus_archive_prune_stale_daily(
    const char *root,
    const focus_archive_daily_row_t *rows,
    size_t row_count)
{
    if (!root || !root[0] || (!rows && row_count)) {
        return FOCUS_ARCHIVE_INVALID;
    }
    char directory[FOCUS_ARCHIVE_PATH_BYTES];
    int written = snprintf(directory, sizeof(directory), "%s/StudyPal/daily",
                           root);
    if (written < 0 || (size_t)written >= sizeof(directory)) {
        return FOCUS_ARCHIVE_INVALID;
    }
    DIR *dir = opendir(directory);
    if (!dir) return errno == ENOENT ? FOCUS_ARCHIVE_OK : io_status();
    focus_archive_status_t status = FOCUS_ARCHIVE_OK;
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        size_t name_bytes = strlen(entry->d_name);
        if (name_bytes != 15U || strcmp(entry->d_name + 10U, ".json") != 0) {
            continue;
        }
        char date[FOCUS_ARCHIVE_DATE_BYTES];
        memcpy(date, entry->d_name, 10U);
        date[10] = '\0';
        if (!focus_archive_valid_date(date)) continue;
        bool current = false;
        for (size_t index = 0U; index < row_count; ++index) {
            if (strcmp(rows[index].local_date, date) == 0) {
                current = true;
                break;
            }
        }
        if (current) continue;
        char path[FOCUS_ARCHIVE_PATH_BYTES];
        written = snprintf(path, sizeof(path), "%s/%s", directory,
                           entry->d_name);
        if (written < 0 || (size_t)written >= sizeof(path) ||
            remove(path) != 0) {
            status = io_status();
            break;
        }
    }
    if (closedir(dir) != 0 && status == FOCUS_ARCHIVE_OK) {
        status = io_status();
    }
    return status;
}

const char *focus_archive_status_name(focus_archive_status_t status)
{
    switch (status) {
        case FOCUS_ARCHIVE_OK: return "OK";
        case FOCUS_ARCHIVE_ALREADY_PRESENT: return "ALREADY_PRESENT";
        case FOCUS_ARCHIVE_CONFLICT: return "CONFLICT";
        case FOCUS_ARCHIVE_NO_SPACE: return "NO_SPACE";
        case FOCUS_ARCHIVE_IO_ERROR: return "IO_ERROR";
        case FOCUS_ARCHIVE_INVALID: return "INVALID";
        case FOCUS_ARCHIVE_INJECTED_FAILURE: return "INJECTED_FAILURE";
        default: return "UNKNOWN";
    }
}

const char *focus_archive_user_hint(focus_archive_status_t status,
                                    bool start_blocked,
                                    bool retry_waiting,
                                    size_t unarchived_count)
{
    if (start_blocked) return "待处理队列已满，请连接手机并插入TF卡";
    if (status == FOCUS_ARCHIVE_CONFLICT) {
        return "TF归档内容冲突，请保留卡并核对";
    }
    if (status == FOCUS_ARCHIVE_NO_SPACE) {
        return "TF卡空间不足，归档等待重试";
    }
    if (status == FOCUS_ARCHIVE_IO_ERROR) {
        return "TF卡不可用，归档等待重试";
    }
    if (retry_waiting && unarchived_count) return "TF归档等待重试";
    return NULL;
}

bool focus_archive_study_start_blocked(size_t study_retained,
                                       size_t study_limit,
                                       size_t completion_pending)
{
    (void)completion_pending;
    return study_limit == 0U || study_retained >= study_limit;
}
