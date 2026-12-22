#include "board_sd.h"

#ifndef BOARD_SD_HOST_TEST
#include "driver/sdspi_host.h"
#include "driver/spi_common.h"
#include "esp_log.h"
#include "esp_vfs_fat.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "sdkconfig.h"

#if !defined(CONFIG_FATFS_LFN_HEAP) || !CONFIG_FATFS_LFN_HEAP
#error "board_sd requires CONFIG_FATFS_LFN_HEAP"
#endif
#if !defined(CONFIG_FATFS_MAX_LFN) || CONFIG_FATFS_MAX_LFN < 64
#error "board_sd requires CONFIG_FATFS_MAX_LFN >= 64"
#endif
#endif

#ifndef BOARD_SD_HOST_TEST
typedef struct {
    int spi_bus_number;
    int cs_gpio;
    int mosi_gpio;
    int sclk_gpio;
    int miso_gpio;
    uint32_t max_frequency_khz;
    size_t max_open_files;
    size_t allocation_unit_size;
    size_t max_transfer_size;
    bool format_if_mount_failed;
    bool disk_status_check_enabled;
    const char *mount_point;
} board_sd_config_t;

typedef struct {
    void *context;
    esp_err_t (*initialize_bus)(void *context, const board_sd_config_t *config);
    esp_err_t (*mount)(void *context, const board_sd_config_t *config,
                       sdmmc_card_t **out_card);
    esp_err_t (*card_status)(void *context, sdmmc_card_t *card);
    esp_err_t (*unmount)(void *context, const board_sd_config_t *config,
                         sdmmc_card_t *card);
} board_sd_port_t;
#else
typedef board_sd_test_config_t board_sd_config_t;
typedef board_sd_test_port_t board_sd_port_t;
#endif

/* ATK_DNESP32S3 V1.2 J2: VCC3.3, TF_CS/IO2, CMD/IO11,
 * CLK/IO12 and DATA0/IO13. The slot has no routed card-detect or write-protect. */
static const board_sd_config_t s_config = {
    .spi_bus_number = BOARD_SD_SPI_BUS_NUMBER,
    .cs_gpio = BOARD_SD_CS_GPIO,
    .mosi_gpio = BOARD_SD_MOSI_GPIO,
    .sclk_gpio = BOARD_SD_SCLK_GPIO,
    .miso_gpio = BOARD_SD_MISO_GPIO,
    .max_frequency_khz = BOARD_SD_MAX_FREQUENCY_KHZ,
    .max_open_files = BOARD_SD_MAX_OPEN_FILES,
    .allocation_unit_size = BOARD_SD_ALLOCATION_UNIT_SIZE,
    .max_transfer_size = BOARD_SD_MAX_TRANSFER_SIZE,
    .format_if_mount_failed = false,
    .disk_status_check_enabled = true,
    .mount_point = BOARD_SD_MOUNT_POINT,
};

#ifndef BOARD_SD_HOST_TEST
static const char *TAG = "board_sd";

static esp_err_t idf_initialize_bus(void *context, const board_sd_config_t *config)
{
    (void)context;
    spi_bus_config_t bus_config = {
        .mosi_io_num = config->mosi_gpio,
        .miso_io_num = config->miso_gpio,
        .sclk_io_num = config->sclk_gpio,
        .quadwp_io_num = -1,
        .quadhd_io_num = -1,
        .max_transfer_sz = config->max_transfer_size,
    };
    return spi_bus_initialize(SPI2_HOST, &bus_config, SPI_DMA_CH_AUTO);
}

static esp_err_t idf_mount(void *context, const board_sd_config_t *config,
                           sdmmc_card_t **out_card)
{
    (void)context;
    sdmmc_host_t host = SDSPI_HOST_DEFAULT();
    host.slot = SPI2_HOST;
    host.max_freq_khz = config->max_frequency_khz;

    sdspi_device_config_t slot_config = SDSPI_DEVICE_CONFIG_DEFAULT();
    slot_config.host_id = SPI2_HOST;
    slot_config.gpio_cs = config->cs_gpio;
    slot_config.gpio_cd = SDSPI_SLOT_NO_CD;
    slot_config.gpio_wp = SDSPI_SLOT_NO_WP;
    slot_config.gpio_int = SDSPI_SLOT_NO_INT;

    const esp_vfs_fat_mount_config_t mount_config = {
        .format_if_mount_failed = config->format_if_mount_failed,
        .max_files = (int)config->max_open_files,
        .allocation_unit_size = config->allocation_unit_size,
        .disk_status_check_enable = config->disk_status_check_enabled,
        .use_one_fat = false,
    };
    return esp_vfs_fat_sdspi_mount(config->mount_point, &host, &slot_config,
                                   &mount_config, out_card);
}

static esp_err_t idf_card_status(void *context, sdmmc_card_t *card)
{
    (void)context;
    return sdmmc_get_status(card);
}

static esp_err_t idf_unmount(void *context, const board_sd_config_t *config,
                             sdmmc_card_t *card)
{
    (void)context;
    return esp_vfs_fat_sdcard_unmount(config->mount_point, card);
}

static const board_sd_port_t s_default_port = {
    .context = NULL,
    .initialize_bus = idf_initialize_bus,
    .mount = idf_mount,
    .card_status = idf_card_status,
    .unmount = idf_unmount,
};

#define BOARD_SD_LOG_INFO(...) ESP_LOGI(TAG, __VA_ARGS__)
#define BOARD_SD_LOG_WARN(...) ESP_LOGW(TAG, __VA_ARGS__)
#define BOARD_SD_LOG_ERROR(...) ESP_LOGE(TAG, __VA_ARGS__)
#else
#define BOARD_SD_LOG_INFO(...) ((void)0)
#define BOARD_SD_LOG_WARN(...) ((void)0)
#define BOARD_SD_LOG_ERROR(...) ((void)0)
#endif

static bool s_bus_initialized;
static bool s_mounted;
static sdmmc_card_t *s_card;
static esp_err_t s_cleanup_error;
#ifndef BOARD_SD_HOST_TEST
static SemaphoreHandle_t s_state_mutex;
#endif
static size_t s_active_users;
#ifndef BOARD_SD_HOST_TEST
static const board_sd_port_t *s_port = &s_default_port;
#else
static const board_sd_port_t *s_port;
#endif

static bool port_is_valid(const board_sd_port_t *port)
{
    return port != NULL && port->initialize_bus != NULL && port->mount != NULL &&
           port->card_status != NULL && port->unmount != NULL;
}

static void state_lock(void)
{
#ifndef BOARD_SD_HOST_TEST
    if (!s_state_mutex) s_state_mutex = xSemaphoreCreateMutex();
    if (s_state_mutex) xSemaphoreTake(s_state_mutex, portMAX_DELAY);
#endif
}

static void state_unlock(void)
{
#ifndef BOARD_SD_HOST_TEST
    if (s_state_mutex) xSemaphoreGive(s_state_mutex);
#endif
}

static esp_err_t unmount_locked(void)
{
    if (s_active_users != 0U) return ESP_ERR_INVALID_STATE;
    if (s_cleanup_error != ESP_OK) return s_cleanup_error;
    if (!s_mounted) {
        s_card = NULL;
        return ESP_OK;
    }

    sdmmc_card_t *card = s_card;
    if (!port_is_valid(s_port)) {
        s_card = NULL;
        s_mounted = false;
        s_cleanup_error = ESP_ERR_INVALID_STATE;
        return s_cleanup_error;
    }

    esp_err_t err = s_port->unmount(s_port->context, &s_config, card);
    s_card = NULL;
    s_mounted = false;
    if (err != ESP_OK) {
        BOARD_SD_LOG_WARN("SD unmount completed with error: %s", esp_err_to_name(err));
        s_cleanup_error = err;
        return err;
    }
    BOARD_SD_LOG_INFO("unmounted %s; SPI2 remains initialized for retry",
                      s_config.mount_point);
    return ESP_OK;
}

static esp_err_t mount_locked(void)
{
    if (!port_is_valid(s_port)) return ESP_ERR_INVALID_STATE;
    if (s_cleanup_error != ESP_OK) return s_cleanup_error;

    if (s_mounted) {
        esp_err_t status = s_port->card_status(s_port->context, s_card);
        if (status == ESP_OK) return ESP_OK;

        BOARD_SD_LOG_WARN("card status failed (%s); detaching before retry",
                          esp_err_to_name(status));
        esp_err_t unmount_error = unmount_locked();
        return unmount_error == ESP_OK ? status : unmount_error;
    }

    if (!s_bus_initialized) {
        esp_err_t err = s_port->initialize_bus(s_port->context, &s_config);
        if (err != ESP_OK) {
            BOARD_SD_LOG_ERROR("SPI2 bus initialization failed: %s", esp_err_to_name(err));
            return err;
        }
        s_bus_initialized = true;
        BOARD_SD_LOG_INFO("SPI2 ready MOSI=%d SCLK=%d MISO=%d CS=%d",
                          s_config.mosi_gpio, s_config.sclk_gpio,
                          s_config.miso_gpio, s_config.cs_gpio);
    }

    sdmmc_card_t *card = NULL;
    esp_err_t err = s_port->mount(s_port->context, &s_config, &card);
    if (err != ESP_OK) {
        BOARD_SD_LOG_WARN("SD mount failed without formatting: %s", esp_err_to_name(err));
        return err;
    }
    if (card == NULL) {
        BOARD_SD_LOG_ERROR("SD mount succeeded without a card handle");
        s_cleanup_error = ESP_ERR_INVALID_STATE;
        return s_cleanup_error;
    }

    s_card = card;
    s_mounted = true;
    BOARD_SD_LOG_INFO("mounted at %s (SPI2, %lu kHz)", s_config.mount_point,
                      (unsigned long)s_config.max_frequency_khz);
    return ESP_OK;
}

esp_err_t board_sd_mount(void)
{
    state_lock();
    esp_err_t error = mount_locked();
    state_unlock();
    return error;
}

esp_err_t board_sd_unmount(void)
{
    state_lock();
    esp_err_t error = unmount_locked();
    state_unlock();
    return error;
}

esp_err_t board_sd_acquire(void)
{
    state_lock();
    esp_err_t error = mount_locked();
    if (error == ESP_OK) ++s_active_users;
    state_unlock();
    return error;
}

void board_sd_release(void)
{
    state_lock();
    if (s_active_users != 0U) --s_active_users;
    else {
        BOARD_SD_LOG_WARN("release ignored with no active filesystem user");
    }
    state_unlock();
}

bool board_sd_is_mounted(void)
{
    return s_mounted;
}

sdmmc_card_t *board_sd_card(void)
{
    return s_mounted ? s_card : NULL;
}

#ifdef BOARD_SD_HOST_TEST
void board_sd_test_install_port(const board_sd_test_port_t *port)
{
    s_bus_initialized = false;
    s_mounted = false;
    s_card = NULL;
    s_cleanup_error = ESP_OK;
    s_active_users = 0U;
    s_port = port;
}

const board_sd_test_config_t *board_sd_test_config(void)
{
    return &s_config;
}
#endif
