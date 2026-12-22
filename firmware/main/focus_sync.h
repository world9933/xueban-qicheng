#pragma once
#include <stdbool.h>
#include "cJSON.h"
#include "esp_err.h"
esp_err_t focus_sync_init(void);
/* Returns true when polling changed state that can affect the rendered UI. */
bool focus_sync_tick(void);
void focus_sync_connection_reset(void);
void focus_sync_set_request_context(const char *message_id);
/* Main-task only. Payload ownership is transferred to the caller. */
cJSON *focus_sync_dispatch(const char *type, const cJSON *payload, const char **response_type, const char **error);
void focus_sync_hash(const void *data, size_t length, char out[65]);
