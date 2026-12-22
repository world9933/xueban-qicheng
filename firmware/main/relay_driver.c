#include "relay_driver.h"

#include "board_expander.h"
#include "esp_log.h"

static bool initialized;
static bool state;
static const char *TAG = "relay";

esp_err_t relay_init_safe(void) {
    ESP_LOGI(TAG, "INIT xl9555_safe_begin pin=P0.4 active=1 inactive=0");
    esp_err_t error = board_expander_init_safe();
    if (error == ESP_OK) error = board_expander_set_relay(false);
    ESP_LOGI(TAG, "INIT xl9555_safe_done error=%s", esp_err_to_name(error));
    if (error == ESP_OK) { initialized = true; state = false; }
    return error;
}

esp_err_t relay_set(bool on) {
    if (!initialized) return ESP_ERR_INVALID_STATE;
    esp_err_t error = board_expander_set_relay(on);
    if (error == ESP_OK) state = on;
    return error;
}

bool relay_is_on(void) { return state; }
void relay_force_off(void) { if (initialized) { (void)board_expander_set_relay(false); state = false; } }
