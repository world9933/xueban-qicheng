#include "lock_auto_close_core.h"

#include <assert.h>
#include <limits.h>
#include <stdio.h>

int main(void)
{
    lock_auto_close_core_t timer;
    lock_auto_close_init(&timer);
    assert(!timer.active);
    assert(lock_auto_close_remaining_seconds(&timer, 0) == 0U);
    assert(!lock_auto_close_tick(&timer, 0));

    lock_auto_close_arm(&timer, INT64_C(1000000));
    assert(timer.active);
    assert(lock_auto_close_remaining_seconds(&timer, INT64_C(1000000)) == 15U);
    assert(lock_auto_close_remaining_seconds(&timer, INT64_C(1000001)) == 15U);
    assert(lock_auto_close_remaining_seconds(&timer, INT64_C(15000000)) == 1U);
    assert(!lock_auto_close_tick(&timer, INT64_C(15999999)));

    /* The newest task start/end event replaces the previous deadline. */
    lock_auto_close_arm(&timer, INT64_C(15000000));
    assert(timer.deadline_us == INT64_C(30000000));
    assert(lock_auto_close_remaining_seconds(&timer, INT64_C(15000000)) == 15U);
    assert(!lock_auto_close_tick(&timer, INT64_C(29999999)));
    assert(lock_auto_close_tick(&timer, INT64_C(30000000)));
    assert(!timer.active);
    assert(lock_auto_close_remaining_seconds(&timer, INT64_C(30000000)) == 0U);
    assert(!lock_auto_close_tick(&timer, INT64_C(30000001)));

    lock_auto_close_arm(&timer, INT64_C(50000000));
    lock_auto_close_cancel(&timer);
    assert(!timer.active && timer.deadline_us == 0);
    assert(!lock_auto_close_tick(&timer, INT64_MAX));

    /* A regressing caller clock must not expose more than the 15-second UI cap. */
    lock_auto_close_arm(&timer, INT64_C(70000000));
    assert(lock_auto_close_remaining_seconds(&timer, INT64_C(69000000)) == 15U);

    puts("ALL LOCK AUTO CLOSE CORE TESTS PASSED");
    return 0;
}
