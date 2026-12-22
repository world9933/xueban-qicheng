#include "board_sd.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define TEST_ERR_BUS 0x701
#define TEST_ERR_NO_CARD 0x702
#define TEST_ERR_REMOVED 0x703
#define TEST_ERR_UNMOUNT 0x704

typedef struct {
    unsigned bus_calls;
    unsigned mount_calls;
    unsigned status_calls;
    unsigned unmount_calls;
    esp_err_t bus_results[4];
    size_t bus_result_count;
    esp_err_t mount_results[8];
    size_t mount_result_count;
    esp_err_t status_result;
    esp_err_t unmount_result;
    bool return_null_card;
    int card_token;
    sdmmc_card_t *last_unmounted_card;
    board_sd_test_config_t observed_config;
} fake_port_t;

static int failures;

#define CHECK(condition)                                                               \
    do {                                                                               \
        if (!(condition)) {                                                            \
            fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #condition);   \
            failures++;                                                                \
        }                                                                              \
    } while (0)

static esp_err_t sequence_result(const esp_err_t *results, size_t count,
                                 unsigned call_number)
{
    size_t index = call_number == 0U ? 0U : (size_t)call_number - 1U;
    return index < count ? results[index] : ESP_OK;
}

static esp_err_t fake_initialize_bus(void *context,
                                     const board_sd_test_config_t *config)
{
    fake_port_t *fake = context;
    fake->bus_calls++;
    fake->observed_config = *config;
    return sequence_result(fake->bus_results, fake->bus_result_count,
                           fake->bus_calls);
}

static esp_err_t fake_mount(void *context, const board_sd_test_config_t *config,
                            sdmmc_card_t **out_card)
{
    fake_port_t *fake = context;
    fake->mount_calls++;
    fake->observed_config = *config;
    esp_err_t result = sequence_result(fake->mount_results,
                                       fake->mount_result_count,
                                       fake->mount_calls);
    *out_card = result == ESP_OK && !fake->return_null_card
                    ? (sdmmc_card_t *)&fake->card_token
                    : NULL;
    return result;
}

static esp_err_t fake_card_status(void *context, sdmmc_card_t *card)
{
    fake_port_t *fake = context;
    fake->status_calls++;
    CHECK(card == (sdmmc_card_t *)&fake->card_token);
    return fake->status_result;
}

static esp_err_t fake_unmount(void *context,
                              const board_sd_test_config_t *config,
                              sdmmc_card_t *card)
{
    fake_port_t *fake = context;
    fake->unmount_calls++;
    fake->observed_config = *config;
    fake->last_unmounted_card = card;
    return fake->unmount_result;
}

static board_sd_test_port_t make_port(fake_port_t *fake)
{
    const board_sd_test_port_t port = {
        .context = fake,
        .initialize_bus = fake_initialize_bus,
        .mount = fake_mount,
        .card_status = fake_card_status,
        .unmount = fake_unmount,
    };
    return port;
}

static void install_fake(fake_port_t *fake, board_sd_test_port_t *port)
{
    memset(fake, 0, sizeof(*fake));
    *port = make_port(fake);
    board_sd_test_install_port(port);
}

static void check_contract(const board_sd_test_config_t *config)
{
    CHECK(config != NULL);
    CHECK(config->spi_bus_number == 2);
    CHECK(config->cs_gpio == 2);
    CHECK(config->mosi_gpio == 11);
    CHECK(config->sclk_gpio == 12);
    CHECK(config->miso_gpio == 13);
    CHECK(config->max_frequency_khz == 10000U);
    CHECK(config->max_open_files == 8U);
    CHECK(config->allocation_unit_size == 16U * 1024U);
    CHECK(config->max_transfer_size == 16U * 1024U);
    CHECK(!config->format_if_mount_failed);
    CHECK(config->disk_status_check_enabled);
    CHECK(strcmp(config->mount_point, "/sdcard") == 0);
}

static void test_contract_idempotence_and_remount(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);
    check_contract(board_sd_test_config());

    CHECK(board_sd_mount() == ESP_OK);
    CHECK(board_sd_is_mounted());
    CHECK(board_sd_card() == (sdmmc_card_t *)&fake.card_token);
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 1U);
    check_contract(&fake.observed_config);

    CHECK(board_sd_mount() == ESP_OK);
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 1U);
    CHECK(fake.status_calls == 1U);

    CHECK(board_sd_unmount() == ESP_OK);
    CHECK(!board_sd_is_mounted() && board_sd_card() == NULL);
    CHECK(fake.unmount_calls == 1U);
    CHECK(fake.last_unmounted_card == (sdmmc_card_t *)&fake.card_token);
    CHECK(board_sd_unmount() == ESP_OK);
    CHECK(fake.unmount_calls == 1U);

    CHECK(board_sd_mount() == ESP_OK);
    CHECK(fake.bus_calls == 1U);
    CHECK(fake.mount_calls == 2U);
    CHECK(board_sd_unmount() == ESP_OK);
}

static void test_missing_card_retry_keeps_single_bus(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);
    fake.mount_results[0] = TEST_ERR_NO_CARD;
    fake.mount_results[1] = TEST_ERR_NO_CARD;
    fake.mount_results[2] = ESP_OK;
    fake.mount_result_count = 3U;

    CHECK(board_sd_mount() == TEST_ERR_NO_CARD);
    CHECK(!board_sd_is_mounted() && board_sd_card() == NULL);
    CHECK(board_sd_mount() == TEST_ERR_NO_CARD);
    CHECK(board_sd_mount() == ESP_OK);
    CHECK(board_sd_is_mounted());
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 3U);
    CHECK(board_sd_unmount() == ESP_OK);
}

static void test_bus_initialization_failure_is_retryable(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);
    fake.bus_results[0] = TEST_ERR_BUS;
    fake.bus_results[1] = ESP_OK;
    fake.bus_result_count = 2U;

    CHECK(board_sd_mount() == TEST_ERR_BUS);
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 0U);
    CHECK(board_sd_mount() == ESP_OK);
    CHECK(fake.bus_calls == 2U && fake.mount_calls == 1U);
    CHECK(board_sd_unmount() == ESP_OK);
}

static void test_removed_card_detaches_before_retry(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);
    CHECK(board_sd_mount() == ESP_OK);

    fake.status_result = TEST_ERR_REMOVED;
    CHECK(board_sd_mount() == TEST_ERR_REMOVED);
    CHECK(!board_sd_is_mounted() && board_sd_card() == NULL);
    CHECK(fake.status_calls == 1U && fake.unmount_calls == 1U);
    CHECK(fake.mount_calls == 1U && fake.bus_calls == 1U);

    fake.mount_results[1] = TEST_ERR_NO_CARD;
    fake.mount_results[2] = ESP_OK;
    fake.mount_result_count = 3U;
    CHECK(board_sd_mount() == TEST_ERR_NO_CARD);
    CHECK(!board_sd_is_mounted());
    CHECK(board_sd_mount() == ESP_OK);
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 3U);
    CHECK(board_sd_unmount() == ESP_OK);
}

static void test_unmount_error_fails_closed_without_duplicate_registration(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);
    CHECK(board_sd_mount() == ESP_OK);
    fake.unmount_result = TEST_ERR_UNMOUNT;
    CHECK(board_sd_unmount() == TEST_ERR_UNMOUNT);
    CHECK(!board_sd_is_mounted() && board_sd_card() == NULL);
    CHECK(fake.unmount_calls == 1U);

    fake.unmount_result = ESP_OK;
    CHECK(board_sd_mount() == TEST_ERR_UNMOUNT);
    CHECK(board_sd_unmount() == TEST_ERR_UNMOUNT);
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 1U);
    CHECK(fake.unmount_calls == 1U);
}

static void test_success_without_card_handle_fails_closed(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);
    fake.return_null_card = true;
    CHECK(board_sd_mount() == ESP_ERR_INVALID_STATE);
    CHECK(!board_sd_is_mounted() && board_sd_card() == NULL);
    CHECK(fake.bus_calls == 1U && fake.mount_calls == 1U);
    fake.return_null_card = false;
    CHECK(board_sd_mount() == ESP_ERR_INVALID_STATE);
    CHECK(board_sd_unmount() == ESP_ERR_INVALID_STATE);
    CHECK(fake.mount_calls == 1U && fake.unmount_calls == 0U);
}

static void test_invalid_host_port_fails_closed(void)
{
    board_sd_test_install_port(NULL);
    CHECK(board_sd_mount() == ESP_ERR_INVALID_STATE);
    CHECK(!board_sd_is_mounted() && board_sd_card() == NULL);
    CHECK(board_sd_unmount() == ESP_OK);
}

static void test_active_users_block_unmount(void)
{
    fake_port_t fake;
    board_sd_test_port_t port;
    install_fake(&fake, &port);

    CHECK(board_sd_acquire() == ESP_OK);
    CHECK(board_sd_acquire() == ESP_OK);
    CHECK(board_sd_is_mounted());
    CHECK(fake.mount_calls == 1U && fake.status_calls == 1U);
    CHECK(board_sd_unmount() == ESP_ERR_INVALID_STATE);
    CHECK(fake.unmount_calls == 0U);

    board_sd_release();
    CHECK(board_sd_unmount() == ESP_ERR_INVALID_STATE);
    CHECK(fake.unmount_calls == 0U);
    board_sd_release();
    CHECK(board_sd_unmount() == ESP_OK);
    CHECK(fake.unmount_calls == 1U);
}

int main(void)
{
    test_contract_idempotence_and_remount();
    test_missing_card_retry_keeps_single_bus();
    test_bus_initialization_failure_is_retryable();
    test_removed_card_detaches_before_retry();
    test_unmount_error_fails_closed_without_duplicate_registration();
    test_success_without_card_handle_fails_closed();
    test_invalid_host_port_fails_closed();
    test_active_users_block_unmount();
    if (failures != 0) {
        fprintf(stderr, "%d assertion(s) failed\n", failures);
        return EXIT_FAILURE;
    }
    puts("PASS board_sd SPI2/pin/10MHz/no-format contract");
    puts("PASS board_sd single-bus mount/unmount/removal/retry state machine");
    puts("PASS board_sd reference-counted filesystem unmount guard");
    puts("ALL BOARD SD HOST TESTS PASSED");
    return EXIT_SUCCESS;
}
