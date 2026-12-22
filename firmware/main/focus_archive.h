#pragma once

#include "sdkconfig.h"

#include "esp_err.h"
#include "focus_archive_core.h"
#include "focus_storage.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct {
    bool ready;
    bool worker_busy;
    bool retry_waiting;
    bool start_blocked;
    size_t study_unarchived;
    size_t completion_unarchived;
    focus_archive_status_t last_status;
    char last_record_id[FOCUS_ARCHIVE_ID_BYTES];
    char last_path[FOCUS_ARCHIVE_PATH_BYTES];
} focus_archive_state_t;

/* NVS and completion access is main-task only. The internal worker receives
 * immutable PSRAM jobs and only touches board_sd plus the mounted filesystem. */
esp_err_t focus_archive_init(focus_storage_t *storage);
bool focus_archive_poll(bool ready_phase);
void focus_archive_get_state(focus_archive_state_t *state);
bool focus_archive_can_start(void);

#if CONFIG_FOCUS_PROTOCOL_TEST_UART

/* Test-firmware-only monotonic counters. They are updated by the main task
 * when it consumes an actual archive-worker result, so resource sampling
 * cannot miss intervening writes or transient TF failures. Daily rebuilds are
 * deliberately separate from durable study/completion record writes. */
typedef struct {
    uint32_t record_write_successes;
    uint32_t record_already_present;
    uint32_t record_write_failures;
    uint32_t daily_rebuild_successes;
    uint32_t daily_rebuild_failures;
    uint32_t tf_errors;
} focus_archive_test_counters_t;

void focus_archive_test_get_counters(focus_archive_test_counters_t *counters);

#endif
