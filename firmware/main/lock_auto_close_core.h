#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LOCK_AUTO_CLOSE_DELAY_US INT64_C(15000000)

typedef struct {
    bool active;
    int64_t deadline_us;
} lock_auto_close_core_t;

void lock_auto_close_init(lock_auto_close_core_t *timer);
void lock_auto_close_arm(lock_auto_close_core_t *timer, int64_t now_us);
void lock_auto_close_cancel(lock_auto_close_core_t *timer);
bool lock_auto_close_tick(lock_auto_close_core_t *timer, int64_t now_us);
uint32_t lock_auto_close_remaining_seconds(const lock_auto_close_core_t *timer,
                                           int64_t now_us);

#ifdef __cplusplus
}
#endif
