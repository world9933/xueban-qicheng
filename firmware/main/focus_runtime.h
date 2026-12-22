#pragma once

#include "focus_model.h"
#include "esp_err.h"
#include "focus_storage.h"
#include "focus_completion_core.h"

esp_err_t focus_runtime_init(void);
const focus_runtime_state_t *focus_runtime_state(void);
esp_err_t focus_runtime_select_mode(focus_mode_t mode);
esp_err_t focus_runtime_set_minutes(uint16_t minutes);
esp_err_t focus_runtime_confirm_setup(void);
esp_err_t focus_runtime_select_task(size_t index);
esp_err_t focus_runtime_prepare_start(void);
esp_err_t focus_runtime_cancel_countdown(void);
esp_err_t focus_runtime_start(void);
esp_err_t focus_runtime_request_end(void);
esp_err_t focus_runtime_confirm_end(bool confirmed);
esp_err_t focus_runtime_retry_save(void);
bool focus_runtime_can_control_relay(bool on);
bool focus_runtime_can_apply_queue(void);
esp_err_t focus_runtime_set_relay(bool on);
esp_err_t focus_runtime_test_return_to_setup(void);
void focus_runtime_tick(int64_t monotonic_us);
/* Called only by the main task, like UI callbacks and protocol dispatch. */
focus_storage_t *focus_runtime_storage(void);
esp_err_t focus_runtime_reload_queue(void);
esp_err_t focus_runtime_return_to_setup(void);
void focus_runtime_refresh_events(void);
bool focus_runtime_task_display_completed(size_t index);
focus_completion_overlay_t focus_runtime_task_completion_overlay(size_t index);
bool focus_runtime_can_complete_task(size_t index);
esp_err_t focus_runtime_complete_task(size_t index);
bool focus_runtime_completion_client_capable(void);
size_t focus_runtime_pending_completion_count(void);
