#include "board.h"
#include "acceptance_test.h"
#include "focus_runtime.h"
#include "relay_driver.h"
#include "ui.h"
#include "ui_home_animation.h"
#include "ble_transport.h"
#include "focus_sync.h"
#include "protocol_test_uart.h"

#include "driver/uart.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "sdkconfig.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include <stdio.h>
#include <string.h>
#include <assert.h>

static void *json_alloc(size_t bytes) { return heap_caps_malloc(bytes, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT); }

static const char *TAG = "studypal";
static void ui_stats(void) {
    ui_debug_stats_t stats;
    ui_debug_get_stats(&stats);
    printf("UI_STATS {\"objects\":%u,\"renders\":%lu,\"listReflows\":%lu,\"minuteCommits\":%lu}\n",
        (unsigned)stats.object_count, (unsigned long)stats.render_count,
        (unsigned long)stats.list_reflow_count, (unsigned long)stats.minutes_commit_count);
    fflush(stdout);
}
static void animation_status(void) {
    ui_home_animation_diagnostics_t diagnostics;
    ui_home_animation_get_diagnostics(&diagnostics);
    printf("ANIMATION_STATE {\"profile\":\"%s\",\"modalPaused\":%s,\"decorativeElapsedMs\":%llu,\"nextMeteorInMs\":%lu,\"schedulerTicks\":%lu,\"visualUpdates\":%lu,\"lateTicks\":%lu,\"maxTickDelayMs\":%lu}\n",
        ui_home_animation_profile_name(diagnostics.profile), diagnostics.modal_paused ? "true" : "false",
        (unsigned long long)diagnostics.decorative_elapsed_ms,
        (unsigned long)diagnostics.next_meteor_in_ms,
        (unsigned long)diagnostics.scheduler_ticks, (unsigned long)diagnostics.visual_updates,
        (unsigned long)diagnostics.late_tick_count, (unsigned long)diagnostics.max_tick_delay_ms);
    fflush(stdout);
}
static void status(void) {
    const focus_runtime_state_t *state = focus_runtime_state();
    printf("FOCUS_STATE {\"state\":\"%s\",\"phase\":\"%s\",\"mode\":\"%s\",\"tasks\":%u,\"selected\":%d,\"plannedSeconds\":%lu,\"effectiveSeconds\":%lu,\"remainingSeconds\":%lu,\"overtimeSeconds\":%lu,\"countdownRemainingMs\":%lu,\"pendingEvents\":%u,\"relayOn\":%s,\"lockAutoCloseActive\":%s,\"lockAutoCloseRemainingSeconds\":%lu,\"storageError\":%s,\"width\":%d,\"height\":%d}\n", focus_ui_state_name(state->ui_state), focus_phase_name(state->phase), focus_mode_name(state->mode), (unsigned)state->task_count, state->selected_task, (unsigned long)state->planned_seconds, (unsigned long)state->effective_seconds, (unsigned long)state->remaining_seconds, (unsigned long)state->overtime_seconds, (unsigned long)state->countdown_remaining_ms, (unsigned)state->pending_event_count, state->relay_on ? "true" : "false", state->lock_auto_close_active ? "true" : "false", (unsigned long)state->lock_auto_close_remaining_seconds, state->storage_error ? "true" : "false", board_width(), board_height()); fflush(stdout);
}
static void dump_row(int y) {
    if (y < 0 || y >= board_height()) { printf("ROW_ERROR\n"); return; }
    const uint16_t *pixels = board_framebuffer() + y * board_width();
    printf("ROW %d ", y);
    for (int x = 0; x < board_width();) {
        int count = 1;
        while (x + count < board_width() && pixels[x + count] == pixels[x]) count++;
        printf("%04x%04x", count, pixels[x]); x += count;
    }
    printf("\n"); fflush(stdout);
}
static void command(char *line) {
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    if (acceptance_test_command(line)) return;
#endif
    if (protocol_test_uart_command(line)) { ui_render(focus_runtime_state()); return; }
    int value = 0, x = 0, y = 0;
    if (sscanf(line, "row %d", &value) == 1) { dump_row(value); return; }
    if (!strcmp(line, "status")) status(); else if (!strcmp(line, "hits")) ui_dump_hitboxes(); else if (!strcmp(line, "back")) { focus_runtime_return_to_setup(); ui_render(focus_runtime_state()); } else if (!strcmp(line, "reboot")) { printf("REBOOTING\n"); fflush(stdout); esp_restart(); }
    else if (sscanf(line, "mode %d", &value) == 1) {
        if (value == 1) (void)focus_runtime_select_mode(FOCUS_MODE_TIMED);
        else { printf("MODE_ERROR TIMED_ONLY\n"); fflush(stdout); }
        ui_render(focus_runtime_state());
    }
    else if (sscanf(line, "minutes %d", &value) == 1) { focus_runtime_set_minutes((uint16_t)value); ui_render(focus_runtime_state()); }
    else if (sscanf(line, "task %d", &value) == 1) { focus_runtime_select_task((size_t)value); ui_render(focus_runtime_state()); }
    else if (!strcmp(line, "setup")) { focus_runtime_confirm_setup(); ui_render(focus_runtime_state()); } else if (!strcmp(line, "start")) { focus_runtime_prepare_start(); ui_render(focus_runtime_state()); } else if (!strcmp(line, "end")) { focus_runtime_request_end(); ui_render(focus_runtime_state()); } else if (!strcmp(line, "confirm")) { focus_runtime_confirm_end(true); ui_render(focus_runtime_state()); } else if (!strcmp(line, "cancel")) { if (focus_runtime_state()->phase == FOCUS_PHASE_COUNTDOWN) focus_runtime_cancel_countdown(); else focus_runtime_confirm_end(false); ui_render(focus_runtime_state()); } else if (!strcmp(line, "retry")) { focus_runtime_retry_save(); ui_render(focus_runtime_state()); } else if (sscanf(line, "relay %d", &value) == 1) { focus_runtime_set_relay(value != 0); ui_render(focus_runtime_state()); }
    else if (!strcmp(line, "ui_stats")) ui_stats();
    else if (!strcmp(line, "anim status")) animation_status();
    else if (!strcmp(line, "anim full")) { (void)ui_home_animation_set_profile(UI_HOME_ANIMATION_FULL); animation_status(); }
    else if (!strcmp(line, "anim light")) { (void)ui_home_animation_set_profile(UI_HOME_ANIMATION_LIGHT); animation_status(); }
    else if (!strcmp(line, "anim minimal")) { (void)ui_home_animation_set_profile(UI_HOME_ANIMATION_MINIMAL); animation_status(); }
    else if (sscanf(line, "ui_repeat %d", &value) == 1) {
        if (value < 1) value = 1;
        if (value > 1000) value = 1000;
        for (int i = 0; i < value; ++i) ui_render(focus_runtime_state());
        ui_stats();
    }
    else if (sscanf(line, "touch %d %d %d", &x, &y, &value) == 3) {
        if (x >= 0 && x < board_width() && y >= 0 && y < board_height()) {
            board_inject_touch(x, y, value != 0);
            printf("TOUCH_INJECTED %d %d %d\n", x, y, value != 0); fflush(stdout);
        } else { printf("TOUCH_ERROR\n"); fflush(stdout); }
    }
#if CONFIG_FOCUS_STAGE04_TEST_SEED
    else if (!strcmp(line, "testsetup")) { esp_err_t error = focus_runtime_test_return_to_setup(); printf("TEST_SETUP %s\n", esp_err_to_name(error)); fflush(stdout); ui_render(focus_runtime_state()); status(); }
#endif
    else printf("COMMANDS status hits mode 1 minutes 5..120(step 5) task index setup start end confirm cancel retry relay 0|1 ui_stats ui_repeat 1..1000 anim status|full|light|minimal touch x y 0|1 reboot"
#if CONFIG_FOCUS_STAGE04_TEST_SEED
                " testsetup"
#endif
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
                " accept info|begin|resources|end|stop"
#endif
                "\n");
}
void app_main(void) {
    cJSON_Hooks json_hooks = {.malloc_fn = json_alloc, .free_fn = heap_caps_free};
    cJSON_InitHooks(&json_hooks);
    ESP_LOGI(TAG,"INIT app_main_begin");
    esp_err_t error = relay_init_safe(); if (error != ESP_OK) { ESP_LOGE(TAG, "RELAY_SAFE_INIT_FAILED %s", esp_err_to_name(error)); return; }
    ESP_LOGI(TAG,"INIT relay_safe_ready");
    ESP_LOGI(TAG,"INIT board_begin"); board_init(); ESP_LOGI(TAG,"INIT board_return");
    ESP_LOGI(TAG,"INIT board_ready");
    ESP_LOGI(TAG,"INIT focus_begin"); error = focus_runtime_init(); ESP_LOGI(TAG,"INIT focus_return error=%s", esp_err_to_name(error));
    if (error != ESP_OK) { relay_force_off(); ESP_LOGE(TAG, "FOCUS_RUNTIME_INIT_FAILED %s", esp_err_to_name(error)); return; }
    assert(ui_debug_run_logic_selftest());
    ui_init(); ui_render(focus_runtime_state()); ESP_ERROR_CHECK(uart_driver_install(UART_NUM_0, 2048, 0, 0, NULL, 0)); ESP_LOGI(TAG, "UI_READY focus-v3 profile=%s panel=0x%04x size=%dx%d relay=XL9555_P0.4", ui_home_animation_profile_name(ui_home_animation_get_profile()), board_panel_id(), board_width(), board_height()); status(); ui_stats(); animation_status();
    ESP_ERROR_CHECK(focus_sync_init());
    ESP_ERROR_CHECK(focus_ble_init(focus_runtime_storage()->device_id));
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    const size_t line_capacity = 11000;
#else
    const size_t line_capacity = 160;
#endif
    char *line = heap_caps_malloc(line_capacity, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    assert(line);
    int used = 0; bool overflow = false; int64_t last_tick = esp_timer_get_time(); int64_t heartbeat = last_tick; focus_ui_state_t last_state = focus_runtime_state()->ui_state; focus_phase_t last_phase = focus_runtime_state()->phase;
    while (1) {
        char ch; while (uart_read_bytes(UART_NUM_0, &ch, 1, 0) > 0) { if (ch == '\r' || ch == '\n') { if (used && !overflow) { line[used] = 0; command(line); } used = 0; overflow = false; } else if (used < line_capacity - 1) line[used++] = ch; else overflow = true; }
        if (ble_transport_poll()) ui_render(focus_runtime_state());
        if (focus_sync_tick()) ui_render(focus_runtime_state());
        int64_t now = esp_timer_get_time(); if (now - last_tick >= 250000) { focus_runtime_tick(now); last_tick = now; ui_render(focus_runtime_state()); }
        const focus_runtime_state_t *state = focus_runtime_state(); if (state->ui_state != last_state || state->phase != last_phase) { status(); last_state = state->ui_state; last_phase = state->phase; }
        lv_timer_handler();
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
        acceptance_test_poll();
#endif
        if (now - heartbeat >= 10000000) { heartbeat = now; ESP_LOGI(TAG, "HEALTH frames=%lu touches=%lu heap=%u psram=%u", (unsigned long)board_frames(), (unsigned long)board_touch_count(), (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL), (unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM)); } vTaskDelay(pdMS_TO_TICKS(5));
    }
}
