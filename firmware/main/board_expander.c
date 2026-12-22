#include "board_expander.h"

#include "driver/gpio.h"
#include "driver/i2c.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"

#define EXPANDER_I2C_PORT I2C_NUM_0
#define EXPANDER_I2C_ADDRESS 0x20
#define EXPANDER_SDA_GPIO GPIO_NUM_41
#define EXPANDER_SCL_GPIO GPIO_NUM_42
#define EXPANDER_OUTPUT_REGISTER 2
#define EXPANDER_CONFIG_REGISTER 6

static SemaphoreHandle_t s_mutex;
static bool s_initialized;
/* Backlight starts off, touch reset starts high, all other outputs low. */
static uint16_t s_outputs = BOARD_EXPANDER_TOUCH_RESET_MASK;
/* 1=input, 0=output. P0.4/P0.5 and P1.0/P1.1 are outputs initially. */
static const uint16_t s_directions = UINT16_C(0xFCCF);

static esp_err_t write_word(uint8_t reg, uint16_t value)
{
    uint8_t data[] = {reg, (uint8_t)value, (uint8_t)(value >> 8)};
    return i2c_master_write_to_device(EXPANDER_I2C_PORT, EXPANDER_I2C_ADDRESS,
                                      data, sizeof(data), pdMS_TO_TICKS(100));
}

esp_err_t board_expander_init_safe(void)
{
    if (s_initialized) return ESP_OK;
    if (!s_mutex) {
        s_mutex = xSemaphoreCreateMutex();
        if (!s_mutex) return ESP_ERR_NO_MEM;
    }
    xSemaphoreTake(s_mutex, portMAX_DELAY);
    if (s_initialized) {
        xSemaphoreGive(s_mutex);
        return ESP_OK;
    }

    const i2c_config_t config = {
        .mode = I2C_MODE_MASTER,
        .sda_io_num = EXPANDER_SDA_GPIO,
        .scl_io_num = EXPANDER_SCL_GPIO,
        .sda_pullup_en = GPIO_PULLUP_ENABLE,
        .scl_pullup_en = GPIO_PULLUP_ENABLE,
        .master.clk_speed = 400000,
        .clk_flags = 0,
    };
    esp_err_t error = i2c_param_config(EXPANDER_I2C_PORT, &config);
    if (error == ESP_OK) {
        error = i2c_driver_install(EXPANDER_I2C_PORT, config.mode, 0, 0, 0);
    }
    /* XL9555 reset output latches are high. Program low-safe latch values
     * first, then expose those latches by changing the pin directions. */
    if (error == ESP_OK) error = write_word(EXPANDER_OUTPUT_REGISTER, s_outputs);
    if (error == ESP_OK) error = write_word(EXPANDER_CONFIG_REGISTER, s_directions);
    if (error == ESP_OK) s_initialized = true;
    xSemaphoreGive(s_mutex);
    return error;
}

esp_err_t board_expander_set_output(uint16_t mask, bool high)
{
    if (!s_initialized || !s_mutex) return ESP_ERR_INVALID_STATE;
    xSemaphoreTake(s_mutex, portMAX_DELAY);
    uint16_t next = high ? (uint16_t)(s_outputs | mask) :
                           (uint16_t)(s_outputs & (uint16_t)~mask);
    esp_err_t error = next == s_outputs ? ESP_OK :
        write_word(EXPANDER_OUTPUT_REGISTER, next);
    if (error == ESP_OK) s_outputs = next;
    xSemaphoreGive(s_mutex);
    return error;
}

esp_err_t board_expander_set_relay(bool energized)
{
    return board_expander_set_output(BOARD_EXPANDER_RELAY_MASK, energized);
}
