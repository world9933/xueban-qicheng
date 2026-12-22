#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef BOARD_SD_HOST_TEST
typedef int32_t esp_err_t;
typedef struct board_sd_host_card sdmmc_card_t;

#ifndef ESP_OK
#define ESP_OK 0
#endif
#ifndef ESP_FAIL
#define ESP_FAIL (-1)
#endif
#ifndef ESP_ERR_INVALID_ARG
#define ESP_ERR_INVALID_ARG 0x102
#endif
#ifndef ESP_ERR_INVALID_STATE
#define ESP_ERR_INVALID_STATE 0x103
#endif
#else
#include "esp_err.h"
#include "sdmmc_cmd.h"
#endif

#define BOARD_SD_MOUNT_POINT "/sdcard"
#define BOARD_SD_SPI_BUS_NUMBER 2
#define BOARD_SD_CS_GPIO 2
#define BOARD_SD_MOSI_GPIO 11
#define BOARD_SD_SCLK_GPIO 12
#define BOARD_SD_MISO_GPIO 13
#define BOARD_SD_MAX_FREQUENCY_KHZ 10000U
#define BOARD_SD_MAX_OPEN_FILES 8
#define BOARD_SD_ALLOCATION_UNIT_SIZE (16U * 1024U)
#define BOARD_SD_MAX_TRANSFER_SIZE (16U * 1024U)

/*
 * Synchronous, worker-owned API. Calls must be serialized by the archive
 * worker. The SPI2 bus is initialized at most once after the first successful
 * initialization and remains available for mount/unmount retries until reboot.
 */
esp_err_t board_sd_mount(void);
esp_err_t board_sd_unmount(void);
bool board_sd_is_mounted(void);
sdmmc_card_t *board_sd_card(void);

/* Reference-counted filesystem session. Every successful acquire must be
 * paired with release. Unmount is rejected while any session is active. */
esp_err_t board_sd_acquire(void);
void board_sd_release(void);

#ifdef BOARD_SD_HOST_TEST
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
} board_sd_test_config_t;

typedef struct {
    void *context;
    esp_err_t (*initialize_bus)(void *context, const board_sd_test_config_t *config);
    esp_err_t (*mount)(void *context, const board_sd_test_config_t *config,
                       sdmmc_card_t **out_card);
    esp_err_t (*card_status)(void *context, sdmmc_card_t *card);
    esp_err_t (*unmount)(void *context, const board_sd_test_config_t *config,
                         sdmmc_card_t *card);
} board_sd_test_port_t;

/* Host-only dependency injection; never present in firmware builds. */
void board_sd_test_install_port(const board_sd_test_port_t *port);
const board_sd_test_config_t *board_sd_test_config(void);
#endif
