#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define FOCUS_COMPLETION_SCHEMA_VERSION 1U
#define FOCUS_COMPLETION_MAX_PENDING 20U
#define FOCUS_COMPLETION_MAX_RECORDS 40U
#define FOCUS_COMPLETION_ID_BYTES 80U
#define FOCUS_COMPLETION_MESSAGE_BYTES 192U
#define FOCUS_COMPLETION_RECORD_ENCODED_MAX 1024U
#define FOCUS_COMPLETION_META_ENCODED_MAX 128U

typedef enum {
    FOCUS_COMPLETION_RECORD_EMPTY = 0,
    FOCUS_COMPLETION_RECORD_PENDING = 1,
    FOCUS_COMPLETION_RECORD_ACKED = 2,
} focus_completion_record_state_t;

typedef enum {
    FOCUS_COMPLETION_RECEIPT_NONE = 0,
    FOCUS_COMPLETION_RECEIPT_APPLIED = 1,
    FOCUS_COMPLETION_RECEIPT_ALREADY_COMPLETED = 2,
    FOCUS_COMPLETION_RECEIPT_CONFLICT = 3,
    FOCUS_COMPLETION_RECEIPT_DELETED = 4,
} focus_completion_receipt_status_t;

typedef enum {
    FOCUS_COMPLETION_OVERLAY_NONE = 0,
    FOCUS_COMPLETION_OVERLAY_PENDING = 1,
    FOCUS_COMPLETION_OVERLAY_SYNCED = 2,
    FOCUS_COMPLETION_OVERLAY_CONFLICT = 3,
    FOCUS_COMPLETION_OVERLAY_DELETED = 4,
} focus_completion_overlay_t;

typedef enum {
    FOCUS_COMPLETION_ACK_NEW = 0,
    FOCUS_COMPLETION_ACK_REPLAY = 1,
    FOCUS_COMPLETION_ACK_NOT_SERVED = 2,
    FOCUS_COMPLETION_ACK_CONFLICT = 3,
    FOCUS_COMPLETION_ACK_INVALID = 4,
} focus_completion_ack_check_t;

typedef struct {
    uint32_t schema_version;
    char event_id[FOCUS_COMPLETION_ID_BYTES];
    char device_id[FOCUS_COMPLETION_ID_BYTES];
    char world_id[FOCUS_COMPLETION_ID_BYTES];
    uint32_t world_epoch;
    char task_id[FOCUS_COMPLETION_ID_BYTES];
    char occurrence_id[FOCUS_COMPLETION_ID_BYTES];
    int64_t task_revision;
    int64_t completion_version;
    int64_t created_at_utc_millis;
    bool clock_synced;
    char boot_id[FOCUS_COMPLETION_ID_BYTES];
} focus_completion_request_t;

typedef struct {
    bool occupied;
    uint8_t slot;
    uint32_t generation;
    uint64_t order;
    uint32_t overlay_epoch;
    focus_completion_record_state_t state;
    /* Durable TF acknowledgement.  ACKED records are not reusable until this
     * is true and a newer authoritative queue epoch has been installed. */
    bool archive_acked;
    focus_completion_request_t request;
    focus_completion_receipt_status_t receipt_status;
    char receipt_message[FOCUS_COMPLETION_MESSAGE_BYTES];
} focus_completion_record_t;

typedef struct {
    focus_completion_record_t records[FOCUS_COMPLETION_MAX_RECORDS];
    uint64_t next_order;
    uint32_t overlay_epoch;
    bool authoritative_revision_valid;
    int64_t authoritative_revision;
    bool pending_revision_valid;
    int64_t pending_revision;
    bool client_capable;
    uint64_t served_slots;
} focus_completion_core_t;

typedef struct {
    uint32_t overlay_epoch;
    bool authoritative_revision_valid;
    int64_t authoritative_revision;
    bool pending_revision_valid;
    int64_t pending_revision;
} focus_completion_meta_state_t;

void focus_completion_core_init(focus_completion_core_t *core);
void focus_completion_core_set_meta(focus_completion_core_t *core,
                                    uint32_t overlay_epoch,
                                    bool authoritative_revision_valid,
                                    int64_t authoritative_revision,
                                    bool pending_revision_valid,
                                    int64_t pending_revision);
bool focus_completion_core_import(focus_completion_core_t *core,
                                  const focus_completion_record_t *record);
size_t focus_completion_core_pending_count(const focus_completion_core_t *core);
int focus_completion_core_find_reusable_slot(const focus_completion_core_t *core);
bool focus_completion_core_insert(focus_completion_core_t *core,
                                  const focus_completion_record_t *record);
size_t focus_completion_core_pending_slots(const focus_completion_core_t *core,
                                           uint8_t *slots,
                                           size_t capacity);
const focus_completion_record_t *focus_completion_core_find_event(
    const focus_completion_core_t *core, const char *event_id);
focus_completion_record_t *focus_completion_core_find_event_mutable(
    focus_completion_core_t *core, const char *event_id);
focus_completion_overlay_t focus_completion_core_overlay(
    const focus_completion_core_t *core, const char *occurrence_id);
bool focus_completion_core_occurrence_blocked(const focus_completion_core_t *core,
                                              const char *occurrence_id);

void focus_completion_core_connection_reset(focus_completion_core_t *core);
void focus_completion_core_set_client_capability(focus_completion_core_t *core,
                                                 bool enabled);
bool focus_completion_core_client_capable(const focus_completion_core_t *core);
bool focus_completion_core_mark_served(focus_completion_core_t *core,
                                       const char *event_id);
focus_completion_ack_check_t focus_completion_core_check_ack(
    const focus_completion_core_t *core,
    const char *event_id,
    focus_completion_receipt_status_t status,
    const char *message,
    uint8_t *slot);
bool focus_completion_core_apply_ack(focus_completion_core_t *core,
                                     uint8_t slot,
                                     focus_completion_receipt_status_t status,
                                     const char *message,
                                     uint32_t generation);
bool focus_completion_core_mark_archive_ack(focus_completion_core_t *core,
                                             const char *event_id,
                                             uint32_t generation);

bool focus_completion_valid_uuid(const char *value);
bool focus_completion_valid_identifier(const char *value);
bool focus_completion_request_valid(const focus_completion_request_t *request);
const char *focus_completion_receipt_status_name(
    focus_completion_receipt_status_t status);
focus_completion_receipt_status_t focus_completion_receipt_status_parse(
    const char *value);
bool focus_completion_response_within_limit(size_t actual_utf8_bytes,
                                            size_t max_bytes);
bool focus_completion_meta_prepare(focus_completion_meta_state_t *meta,
                                   int64_t task_revision);
bool focus_completion_meta_commit(focus_completion_meta_state_t *meta,
                                  int64_t task_revision);
bool focus_completion_meta_reconcile(focus_completion_meta_state_t *meta,
                                     bool has_queue,
                                     int64_t task_revision);

uint32_t focus_completion_crc32(const void *data, size_t size);
size_t focus_completion_record_encoded_size(void);
bool focus_completion_record_encode(const focus_completion_record_t *record,
                                    void *encoded,
                                    size_t capacity,
                                    size_t *used);
bool focus_completion_record_decode(const void *encoded,
                                    size_t size,
                                    uint8_t expected_slot,
                                    focus_completion_record_t *record);
size_t focus_completion_meta_encoded_size(void);
bool focus_completion_meta_encode(const focus_completion_core_t *core,
                                  uint32_t generation,
                                  void *encoded,
                                  size_t capacity,
                                  size_t *used);
bool focus_completion_meta_decode(const void *encoded,
                                  size_t size,
                                  uint32_t *generation,
                                  uint32_t *overlay_epoch,
                                  bool *authoritative_revision_valid,
                                  int64_t *authoritative_revision,
                                  bool *pending_revision_valid,
                                  int64_t *pending_revision);
