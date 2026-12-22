#include "lock_auto_close_core.h"

#include <limits.h>
#include <stddef.h>

void lock_auto_close_init(lock_auto_close_core_t *timer)
{
    if (timer == NULL) return;
    timer->active = false;
    timer->deadline_us = 0;
}

void lock_auto_close_arm(lock_auto_close_core_t *timer, int64_t now_us)
{
    if (timer == NULL) return;
    timer->active = true;
    timer->deadline_us = now_us > INT64_MAX - LOCK_AUTO_CLOSE_DELAY_US
        ? INT64_MAX : now_us + LOCK_AUTO_CLOSE_DELAY_US;
}

void lock_auto_close_cancel(lock_auto_close_core_t *timer)
{
    lock_auto_close_init(timer);
}

bool lock_auto_close_tick(lock_auto_close_core_t *timer, int64_t now_us)
{
    if (timer == NULL || !timer->active || now_us < timer->deadline_us) return false;
    lock_auto_close_cancel(timer);
    return true;
}

uint32_t lock_auto_close_remaining_seconds(const lock_auto_close_core_t *timer,
                                           int64_t now_us)
{
    if (timer == NULL || !timer->active || now_us >= timer->deadline_us) return 0U;
    uint64_t remaining_us = (uint64_t)(timer->deadline_us - now_us);
    uint64_t seconds = (remaining_us + UINT64_C(999999)) / UINT64_C(1000000);
    return seconds > 15U ? 15U : (uint32_t)seconds;
}
