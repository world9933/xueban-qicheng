#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "esp_err.h"
esp_err_t focus_protocol_handle_json(const uint8_t *request_utf8, size_t request_len,
                                     uint8_t **response_utf8, size_t *response_len,
                                     bool *ui_changed);
/* Main-task hook called whenever the BLE transport generation changes. */
void focus_protocol_connection_reset(void);
