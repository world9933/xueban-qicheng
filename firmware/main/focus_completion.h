#pragma once

#include "esp_err.h"
#include "focus_completion_core.h"
#include "focus_model.h"
#include "focus_storage.h"

typedef struct {
    char event_id[FOCUS_COMPLETION_ID_BYTES];
    focus_completion_receipt_status_t status;
    char message[FOCUS_COMPLETION_MESSAGE_BYTES];
} focus_completion_receipt_t;

typedef enum {
    FOCUS_COMPLETION_ACK_ISSUE_NONE = 0,
    FOCUS_COMPLETION_ACK_ISSUE_INVALID,
    FOCUS_COMPLETION_ACK_ISSUE_NOT_SERVED,
    FOCUS_COMPLETION_ACK_ISSUE_CONFLICT,
    FOCUS_COMPLETION_ACK_ISSUE_STORAGE,
} focus_completion_ack_issue_t;

esp_err_t focus_completion_init(focus_storage_t *storage);

void focus_completion_connection_reset(void);
void focus_completion_set_client_capability(bool enabled);
bool focus_completion_client_capable(void);

size_t focus_completion_pending_count(void);
bool focus_completion_can_submit(const focus_task_t *task);
esp_err_t focus_completion_submit(const focus_task_t *task,
                                  char event_id[FOCUS_COMPLETION_ID_BYTES]);
focus_completion_overlay_t focus_completion_overlay(const char *occurrence_id);
bool focus_completion_display_completed(const focus_task_t *task);

size_t focus_completion_list_pending(const focus_completion_request_t **items,
                                     size_t capacity);
bool focus_completion_mark_served(const char *event_id);
esp_err_t focus_completion_ack(const focus_completion_receipt_t *receipts,
                               size_t count,
                               focus_completion_ack_issue_t *issue);

/* Main-task archive bridge.  The snapshot is an immutable copy of the oldest
 * phone-ACKED record that still lacks a durable TF acknowledgement. */
size_t focus_completion_unarchived_count(void);
esp_err_t focus_completion_load_unarchived(focus_completion_record_t *record);
esp_err_t focus_completion_mark_archive_ack(const char *event_id,
                                            uint32_t expected_generation);

/* Queue replacement is coordinated in three steps.  PREPARE is durable before
 * qbundle, COMMIT advances the overlay epoch after qbundle is durable, and
 * RECONCILE closes either crash window on startup. */
esp_err_t focus_completion_prepare_authoritative_queue(int64_t task_revision);
esp_err_t focus_completion_commit_authoritative_queue(int64_t task_revision);
esp_err_t focus_completion_reconcile_authoritative_queue(bool has_queue,
                                                         int64_t task_revision);
