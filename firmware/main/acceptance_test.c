#include "sdkconfig.h"

#if CONFIG_FOCUS_PROTOCOL_TEST_UART

#include "acceptance_test.h"

#include "ble_transport.h"
#include "board.h"
#include "esp_flash.h"
#include "esp_flash_partitions.h"
#include "esp_heap_caps.h"
#include "esp_partition.h"
#include "esp_timer.h"
#include "focus_archive.h"
#include "focus_runtime.h"
#include "focus_sync.h"
#include "ui.h"
#include "ui_home_animation.h"

#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum {
    ACCEPT_ANIMATION_PERIOD_US = 30000,
    ACCEPT_ANIMATION_QUEUE_CAPACITY = 256,
    ACCEPT_TOUCH_QUEUE_CAPACITY = 16,
    ACCEPT_RUN_ID_BYTES = 65,
    ACCEPT_GESTURE_BYTES = 16,
};

typedef enum {
    ACCEPT_PROFILE_STATIC = 0,
    ACCEPT_PROFILE_LIGHT,
    ACCEPT_PROFILE_FULL,
} accept_profile_t;

typedef enum {
    ACCEPT_SOURCE_UART_INJECTED = 0,
    ACCEPT_SOURCE_PHYSICAL,
} accept_source_t;

typedef struct {
    uint32_t seq;
    int64_t expected_us;
    int64_t actual_us;
    accept_profile_t profile;
} animation_sample_t;

typedef struct {
    uint32_t seq;
    int64_t event_us;
    int64_t ui_commit_us;
    int64_t flush_done_us;
    accept_profile_t profile;
    accept_source_t source;
    char gesture[ACCEPT_GESTURE_BYTES];
} touch_sample_t;

typedef struct {
    bool active;
    accept_profile_t profile;
    accept_source_t source;
    char run_id[ACCEPT_RUN_ID_BYTES];
    uint32_t animation_seq;
    uint32_t touch_seq;
    uint32_t resource_sample;
    int64_t next_animation_deadline_us;

    animation_sample_t *animation_queue;
    size_t animation_head;
    size_t animation_count;
    uint32_t animation_dropped;

    touch_sample_t touch_queue[ACCEPT_TOUCH_QUEUE_CAPACITY];
    size_t touch_head;
    size_t touch_count;
    uint32_t touch_dropped;

    bool touch_pending;
    bool touch_committed;
    int64_t touch_event_us;
    int64_t touch_commit_us;
    char touch_gesture[ACCEPT_GESTURE_BYTES];

    bool storage_error_observed;
    bool previous_storage_error;
    uint32_t storage_errors;
} acceptance_context_t;

static acceptance_context_t context;

static const char *profile_name(accept_profile_t profile)
{
    switch (profile) {
    case ACCEPT_PROFILE_STATIC: return "STATIC";
    case ACCEPT_PROFILE_LIGHT: return "LIGHT";
    case ACCEPT_PROFILE_FULL: return "FULL";
    default: return "UNKNOWN";
    }
}

static const char *source_name(accept_source_t source)
{
    return source == ACCEPT_SOURCE_PHYSICAL ? "PHYSICAL" : "UART_INJECTED";
}

static bool parse_profile(const char *text, accept_profile_t *profile)
{
    if (!strcmp(text, "STATIC")) *profile = ACCEPT_PROFILE_STATIC;
    else if (!strcmp(text, "LIGHT")) *profile = ACCEPT_PROFILE_LIGHT;
    else if (!strcmp(text, "FULL")) *profile = ACCEPT_PROFILE_FULL;
    else return false;
    return true;
}

static bool parse_source(const char *text, accept_source_t *source)
{
    if (!strcmp(text, "UART_INJECTED")) *source = ACCEPT_SOURCE_UART_INJECTED;
    else if (!strcmp(text, "PHYSICAL")) *source = ACCEPT_SOURCE_PHYSICAL;
    else return false;
    return true;
}

static void emit_error(const char *code, const char *message)
{
    printf("ACCEPT_ERROR {\"code\":\"%s\",\"message\":\"%s\"}\n",
           code, message);
    fflush(stdout);
}

static bool ensure_animation_queue(void)
{
    if (context.animation_queue) return true;
    context.animation_queue = heap_caps_calloc(
        ACCEPT_ANIMATION_QUEUE_CAPACITY, sizeof(*context.animation_queue),
        MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    return context.animation_queue != NULL;
}

static void reset_profile_diagnostics(void)
{
    context.animation_seq = 0;
    context.touch_seq = 0;
    context.resource_sample = 0;
    context.animation_head = 0;
    context.animation_count = 0;
    context.animation_dropped = 0;
    context.touch_head = 0;
    context.touch_count = 0;
    context.touch_dropped = 0;
    context.touch_pending = false;
    context.touch_committed = false;
    context.next_animation_deadline_us =
        esp_timer_get_time() + ACCEPT_ANIMATION_PERIOD_US;
}

static bool configure_profile(accept_profile_t profile)
{
    if (profile == ACCEPT_PROFILE_STATIC) {
        if (!ui_home_animation_set_profile(UI_HOME_ANIMATION_MINIMAL)) return false;
        ui_home_animation_set_diagnostic_static(true);
        return true;
    }
    ui_home_animation_set_diagnostic_static(false);
    return ui_home_animation_set_profile(profile == ACCEPT_PROFILE_LIGHT ?
                                         UI_HOME_ANIMATION_LIGHT :
                                         UI_HOME_ANIMATION_FULL);
}

static void queue_animation(animation_sample_t sample)
{
    if (context.animation_count == ACCEPT_ANIMATION_QUEUE_CAPACITY) {
        ++context.animation_dropped;
        return;
    }
    size_t tail = (context.animation_head + context.animation_count) %
                  ACCEPT_ANIMATION_QUEUE_CAPACITY;
    context.animation_queue[tail] = sample;
    ++context.animation_count;
}

static bool emit_one_animation(void)
{
    if (!context.animation_count) return false;
    const animation_sample_t sample = context.animation_queue[context.animation_head];
    context.animation_head = (context.animation_head + 1) %
                             ACCEPT_ANIMATION_QUEUE_CAPACITY;
    --context.animation_count;
    printf("ACCEPT_ANIMATION {\"profile\":\"%s\",\"seq\":%" PRIu32
           ",\"expectedUs\":%" PRId64 ",\"actualUs\":%" PRId64 "}\n",
           profile_name(sample.profile), sample.seq, sample.expected_us,
           sample.actual_us);
    return true;
}

static void queue_touch(const touch_sample_t *sample)
{
    if (context.touch_count == ACCEPT_TOUCH_QUEUE_CAPACITY) {
        ++context.touch_dropped;
        return;
    }
    size_t tail = (context.touch_head + context.touch_count) %
                  ACCEPT_TOUCH_QUEUE_CAPACITY;
    context.touch_queue[tail] = *sample;
    ++context.touch_count;
}

static bool emit_one_touch(void)
{
    if (!context.touch_count) return false;
    const touch_sample_t sample = context.touch_queue[context.touch_head];
    context.touch_head = (context.touch_head + 1) % ACCEPT_TOUCH_QUEUE_CAPACITY;
    --context.touch_count;
    printf("ACCEPT_TOUCH {\"profile\":\"%s\",\"seq\":%" PRIu32
           ",\"source\":\"%s\",\"gesture\":\"%s\",\"eventUs\":%" PRId64
           ",\"uiCommitUs\":%" PRId64 ",\"flushDoneUs\":%" PRId64
           ",\"visibleChanged\":true}\n",
           profile_name(sample.profile), sample.seq, source_name(sample.source),
           sample.gesture, sample.event_us, sample.ui_commit_us,
           sample.flush_done_us);
    return true;
}

static void flush_queued_samples(void)
{
    while (context.touch_count || context.animation_count) {
        bool emitted = emit_one_touch();
        emitted |= emit_one_animation();
        if (emitted) fflush(stdout);
    }
}

static bool partition_table_sha256(char out[65])
{
    uint8_t *table = heap_caps_malloc(ESP_PARTITION_TABLE_MAX_LEN,
                                      MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!table || esp_flash_read(NULL, table, ESP_PARTITION_TABLE_OFFSET,
                                 ESP_PARTITION_TABLE_MAX_LEN) != ESP_OK) {
        if (table) heap_caps_free(table);
        out[0] = '\0';
        return false;
    }
    focus_sync_hash(table, ESP_PARTITION_TABLE_MAX_LEN, out);
    heap_caps_free(table);
    return true;
}

static void emit_info(void)
{
    const esp_partition_t *save = esp_partition_find_first(
        ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "save");
    char digest[65];
    if (!partition_table_sha256(digest)) {
        emit_error("PARTITION_READ_FAILED", "partition table hash is unavailable");
        return;
    }
    const focus_storage_t *storage = focus_runtime_storage();
    printf("ACCEPT_INFO {\"schemaVersion\":1,\"protocol\":\"STAR_ACCEPTANCE_V1\","
           "\"testMode\":true,\"savePartition\":\"%s\",\"saveOffset\":\"0x%lx\","
           "\"saveSize\":\"0x%lx\",\"partitionTableSha256\":\"%s\","
           "\"bootId\":\"%s\"}\n",
           save ? save->label : "", (unsigned long)(save ? save->address : 0),
           (unsigned long)(save ? save->size : 0), digest,
           storage ? storage->boot_id : "");
    fflush(stdout);
}

static void observe_runtime_counters(void)
{
    bool storage_error = focus_runtime_state()->storage_error;
    if (!context.storage_error_observed) {
        context.storage_error_observed = true;
        context.previous_storage_error = storage_error;
    } else {
        if (storage_error && !context.previous_storage_error) {
            ++context.storage_errors;
        }
        context.previous_storage_error = storage_error;
    }
}

static void emit_resources(void)
{
    observe_runtime_counters();
    focus_archive_test_counters_t archive_counters = {0};
    focus_archive_test_get_counters(&archive_counters);
    ui_debug_stats_t ui_stats;
    ui_debug_get_stats(&ui_stats);
    uint32_t ble_pages = 0;
    uint32_t ble_errors = 0;
    ble_transport_test_get_counters(&ble_pages, &ble_errors);
    const focus_storage_t *storage = focus_runtime_storage();
    printf("ACCEPT_RESOURCE {\"profile\":\"%s\",\"scope\":\"profile\","
           "\"sample\":%" PRIu32 ",\"objects\":%u,\"internalFree\":%u,"
           "\"internalLargest\":%u,\"psramFree\":%u,\"psramLargest\":%u,"
           "\"frames\":%" PRIu32 ",\"resetCount\":0,\"blePages\":%" PRIu32
           ",\"bleErrors\":%" PRIu32 ",\"tfWrites\":%" PRIu32
           ",\"tfAlreadyPresent\":%" PRIu32 ",\"tfErrors\":%" PRIu32
           ",\"tfRecordErrors\":%" PRIu32
           ",\"tfDailyRebuilds\":%" PRIu32 ",\"tfDailyErrors\":%" PRIu32
           ",\"storageErrors\":%" PRIu32 ",\"bootId\":\"%s\"}\n",
           profile_name(context.profile), context.resource_sample++,
           (unsigned)ui_stats.object_count,
           (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
           (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
           (unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT),
           (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT),
           board_frames(), ble_pages, ble_errors,
           archive_counters.record_write_successes,
           archive_counters.record_already_present,
           archive_counters.tf_errors,
           archive_counters.record_write_failures,
           archive_counters.daily_rebuild_successes,
           archive_counters.daily_rebuild_failures,
           context.storage_errors, storage ? storage->boot_id : "");
    fflush(stdout);
}

static void begin_profile(const char *run_id, accept_profile_t profile,
                          accept_source_t source)
{
    context.active = false;
    if (!ensure_animation_queue()) {
        emit_error("NO_MEMORY", "animation sample queue allocation failed");
        printf("ACCEPT_ACK {\"operation\":\"begin\",\"profile\":\"%s\",\"ok\":false}\n",
               profile_name(profile));
        fflush(stdout);
        return;
    }
    if (!configure_profile(profile)) {
        emit_error("PROFILE_ERROR", "animation profile could not be selected");
        printf("ACCEPT_ACK {\"operation\":\"begin\",\"profile\":\"%s\",\"ok\":false}\n",
               profile_name(profile));
        fflush(stdout);
        return;
    }
    context.profile = profile;
    context.source = source;
    snprintf(context.run_id, sizeof(context.run_id), "%s", run_id);
    reset_profile_diagnostics();
    context.active = true;
    printf("ACCEPT_ACK {\"operation\":\"begin\",\"profile\":\"%s\","
           "\"source\":\"%s\",\"ok\":true}\n",
           profile_name(profile), source_name(source));
    fflush(stdout);
}

bool acceptance_test_command(const char *line)
{
    if (!line || strncmp(line, "accept", 6)) return false;
    if (!strcmp(line, "accept info")) {
        emit_info();
        return true;
    }

    char run_id[ACCEPT_RUN_ID_BYTES];
    char profile_text[16];
    char source_text[20];
    char extra;
    if (sscanf(line, "accept begin %64s %15s %19s %c", run_id, profile_text,
               source_text, &extra) == 3) {
        accept_profile_t profile;
        accept_source_t source;
        if (!parse_profile(profile_text, &profile) ||
            !parse_source(source_text, &source)) {
            emit_error("INVALID_BEGIN", "profile or source is invalid");
            return true;
        }
        begin_profile(run_id, profile, source);
        return true;
    }
    if (!strcmp(line, "accept resources")) {
        if (!context.active) emit_error("NOT_ACTIVE", "accept begin is required");
        else emit_resources();
        return true;
    }
    if (sscanf(line, "accept end %15s %c", profile_text, &extra) == 1) {
        accept_profile_t profile;
        bool matches = parse_profile(profile_text, &profile) && context.active &&
                       profile == context.profile;
        context.active = false;
        flush_queued_samples();
        bool clean = matches && !context.animation_dropped && !context.touch_dropped;
        if (context.animation_dropped || context.touch_dropped) {
            emit_error("SAMPLE_QUEUE_OVERFLOW", "one or more raw samples were dropped");
        }
        printf("ACCEPT_DONE {\"scope\":\"profile\",\"profile\":\"%s\",\"ok\":%s}\n",
               parse_profile(profile_text, &profile) ? profile_text : "UNKNOWN",
               clean ? "true" : "false");
        fflush(stdout);
        return true;
    }
    if (!strcmp(line, "accept stop")) {
        context.active = false;
        context.touch_pending = false;
        flush_queued_samples();
        ui_home_animation_set_diagnostic_static(false);
        printf("ACCEPT_ACK {\"operation\":\"stop\",\"ok\":true}\n");
        fflush(stdout);
        return true;
    }
    emit_error("INVALID_COMMAND", "unsupported accept command");
    return true;
}

void acceptance_test_poll(void)
{
    bool emitted = emit_one_touch();
    emitted |= emit_one_animation();
    if (emitted) fflush(stdout);
}

void acceptance_test_note_animation_tick(int64_t actual_us)
{
    if (!context.active || !context.animation_queue ||
        actual_us < context.next_animation_deadline_us) return;
    animation_sample_t sample = {
        .seq = context.animation_seq++,
        .expected_us = context.next_animation_deadline_us,
        .actual_us = actual_us,
        .profile = context.profile,
    };
    queue_animation(sample);
    do {
        context.next_animation_deadline_us += ACCEPT_ANIMATION_PERIOD_US;
    } while (context.next_animation_deadline_us <= actual_us);
}

static const char *infer_gesture(int x, int y)
{
    int width = board_width();
    int height = board_height();
    if (width <= 0 || height <= 0) return "unknown";
    int design_x = x * 800 / width;
    int design_y = y * 480 / height;
    int dx = design_x - 400;
    int dy = design_y - 240;
    int radius_squared = dx * dx + dy * dy;
    if (radius_squared >= 90 * 90 && radius_squared <= 140 * 140) return "ring";
    if (design_x >= 552 && design_x <= 784 && design_y >= 80 && design_y <= 384) {
        return "scroll";
    }
    if (design_x >= 328 && design_x <= 472 && design_y >= 168 && design_y <= 312) {
        return "center";
    }
    return "tap";
}

void acceptance_test_note_touch_event(int x, int y, bool injected)
{
    if (!context.active) return;
    if ((context.source == ACCEPT_SOURCE_UART_INJECTED) != injected) return;
    context.touch_pending = true;
    context.touch_committed = false;
    context.touch_event_us = esp_timer_get_time();
    snprintf(context.touch_gesture, sizeof(context.touch_gesture), "%s",
             infer_gesture(x, y));
}

void acceptance_test_note_ui_commit(const char *gesture, bool visible_changed)
{
    if (!context.active || !context.touch_pending) return;
    if (!visible_changed) {
        context.touch_pending = false;
        context.touch_committed = false;
        return;
    }
    context.touch_commit_us = esp_timer_get_time();
    context.touch_committed = true;
    if (gesture && gesture[0]) {
        snprintf(context.touch_gesture, sizeof(context.touch_gesture), "%s", gesture);
    }
}

void acceptance_test_note_flush_done(int64_t flush_done_us, bool last_flush)
{
    if (!context.active || !last_flush || !context.touch_pending ||
        !context.touch_committed || flush_done_us < context.touch_commit_us ||
        context.touch_commit_us < context.touch_event_us) return;
    touch_sample_t sample = {
        .seq = context.touch_seq++,
        .event_us = context.touch_event_us,
        .ui_commit_us = context.touch_commit_us,
        .flush_done_us = flush_done_us,
        .profile = context.profile,
        .source = context.source,
    };
    snprintf(sample.gesture, sizeof(sample.gesture), "%s", context.touch_gesture);
    queue_touch(&sample);
    context.touch_pending = false;
    context.touch_committed = false;
}

#endif
