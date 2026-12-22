#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <string.h>

#define FOCUS_PROTOCOL_CACHE_ENTRIES 16U

typedef enum {
    FOCUS_PROTOCOL_CACHE_MISS = 0,
    FOCUS_PROTOCOL_CACHE_HIT = 1,
    FOCUS_PROTOCOL_CACHE_CONFLICT = 2,
} focus_protocol_cache_result_t;

typedef struct {
    char message_id[81];
    char request_hash[65];
    char *response;
} focus_protocol_cache_entry_t;

typedef struct {
    focus_protocol_cache_entry_t entries[FOCUS_PROTOCOL_CACHE_ENTRIES];
    unsigned next;
} focus_protocol_cache_t;

static inline focus_protocol_cache_result_t focus_protocol_cache_lookup(
    const focus_protocol_cache_t *cache,
    const char *message_id,
    const char *request_hash,
    const char **response)
{
    if (response) *response = NULL;
    if (!cache || !message_id || !request_hash) return FOCUS_PROTOCOL_CACHE_MISS;
    for (size_t index = 0; index < FOCUS_PROTOCOL_CACHE_ENTRIES; ++index) {
        const focus_protocol_cache_entry_t *entry = &cache->entries[index];
        if (!entry->response || strcmp(entry->message_id, message_id) != 0) continue;
        if (strcmp(entry->request_hash, request_hash) != 0) {
            return FOCUS_PROTOCOL_CACHE_CONFLICT;
        }
        if (response) *response = entry->response;
        return FOCUS_PROTOCOL_CACHE_HIT;
    }
    return FOCUS_PROTOCOL_CACHE_MISS;
}

static inline bool focus_protocol_cache_store(focus_protocol_cache_t *cache,
                                              const char *message_id,
                                              const char *request_hash,
                                              char *owned_response,
                                              void (*release)(void *))
{
    if (!cache || !message_id || !request_hash || !owned_response ||
        strlen(message_id) > 80U || strlen(request_hash) != 64U) return false;
    focus_protocol_cache_entry_t *entry =
        &cache->entries[cache->next++ % FOCUS_PROTOCOL_CACHE_ENTRIES];
    if (entry->response && release) release(entry->response);
    memset(entry, 0, sizeof(*entry));
    memcpy(entry->message_id, message_id, strlen(message_id) + 1U);
    memcpy(entry->request_hash, request_hash, strlen(request_hash) + 1U);
    entry->response = owned_response;
    return true;
}

static inline void focus_protocol_cache_reset(focus_protocol_cache_t *cache,
                                              void (*release)(void *))
{
    if (!cache) return;
    for (size_t index = 0; index < FOCUS_PROTOCOL_CACHE_ENTRIES; ++index) {
        if (cache->entries[index].response && release) {
            release(cache->entries[index].response);
        }
    }
    memset(cache, 0, sizeof(*cache));
}
