#pragma once

#include <stdbool.h>
#include <string.h>

static inline bool focus_protocol_error_retryable(const char *error)
{
    return error &&
        (strcmp(error, "STORAGE_FULL") == 0 ||
         strcmp(error, "CLIENT_CAPABILITIES_REQUIRED") == 0 ||
         strcmp(error, "TASK_COMPLETION_NOT_SERVED") == 0);
}
