#pragma once

#include <stdbool.h>
#include "esp_err.h"

esp_err_t relay_init_safe(void);
esp_err_t relay_set(bool on);
bool relay_is_on(void);
void relay_force_off(void);
