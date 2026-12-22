#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "sdkconfig.h"
esp_err_t focus_ble_init(const char *device_id);
/* Process complete messages on the UI/main task, outside NimBLE callbacks. */
bool ble_transport_poll(void);

#if CONFIG_FOCUS_PROTOCOL_TEST_UART
/* Test-only cumulative transport evidence. A page is one fully transmitted
 * protocol response; errors count observable queue/protocol/notify failures. */
void ble_transport_test_get_counters(uint32_t *pages, uint32_t *errors);
#endif
