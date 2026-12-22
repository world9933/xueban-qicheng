#pragma once

#include <stdbool.h>
#include <stdint.h>

#include "esp_err.h"

#define BOARD_EXPANDER_RELAY_MASK       UINT16_C(0x0010) /* XL9555 P0.4 */
#define BOARD_EXPANDER_LCD_BL_MASK      UINT16_C(0x0100) /* XL9555 P1.0 */
#define BOARD_EXPANDER_TOUCH_RESET_MASK UINT16_C(0x0200) /* XL9555 P1.1 */

/* Initializes I2C0 and programs safe output latches before changing
 * XL9555 pins from reset-state inputs to outputs. Safe and idempotent. */
esp_err_t board_expander_init_safe(void);

esp_err_t board_expander_set_output(uint16_t mask, bool high);
esp_err_t board_expander_set_relay(bool energized);

