/* Host test of the Vulkan acquire gate: cc -pthread -I../../main/jni vk_gate_test.c ../../main/jni/vk_gate.c && ./a.out */
#include "vk_gate.h"

#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <time.h>
#include <unistd.h>

static atomic_int calls;
static int32_t script[8];
static int script_len;

static int32_t scripted(void *arg, uint64_t timeout) {
    (void) arg; (void) timeout;
    int i = atomic_fetch_add(&calls, 1);
    return i < script_len ? script[i] : PL_VK_SUCCESS;
}

static int32_t always_timeout(void *arg, uint64_t timeout) {
    (void) arg; (void) timeout;
    atomic_fetch_add(&calls, 1);
    return PL_VK_TIMEOUT;
}

static void reset(int n, const int32_t *results) {
    atomic_store(&calls, 0);
    script_len = n;
    for (int i = 0; i < n; i++) script[i] = results[i];
    pl_vk_gate_set_foreground(true);
    pl_vk_gate_set_retry_limit_ms(15000);
}

static atomic_int log_lines;
static void count_log(const char *msg) { (void) msg; atomic_fetch_add(&log_lines, 1); }

static atomic_int done;
static atomic_int result;
static void *acquirer(void *arg) {
    (void) arg;
    atomic_store(&result, pl_vk_gate_acquire(scripted, NULL, 1000000000ull));
    atomic_store(&done, 1);
    return NULL;
}

static void *run_acquire(pthread_t *t) {
    atomic_store(&done, 0);
    pthread_create(t, NULL, acquirer, NULL);
    return NULL;
}

int main(void) {
    /* A foreground timeout is retried until the driver delivers an image. */
    int32_t timeouts[] = {PL_VK_TIMEOUT, PL_VK_NOT_READY, PL_VK_TIMEOUT};
    reset(3, timeouts);
    assert(pl_vk_gate_acquire(scripted, NULL, 1000000000ull) == PL_VK_SUCCESS);
    assert(atomic_load(&calls) == 4);

    /* A timeout that never clears is passed through once the retry limit is up. */
    int32_t forever[8] = {PL_VK_TIMEOUT, PL_VK_TIMEOUT, PL_VK_TIMEOUT, PL_VK_TIMEOUT, PL_VK_TIMEOUT, PL_VK_TIMEOUT, PL_VK_TIMEOUT, PL_VK_TIMEOUT};
    reset(8, forever);
    pl_vk_gate_set_retry_limit_ms(0);
    assert(pl_vk_gate_acquire(scripted, NULL, 1000000000ull) == PL_VK_TIMEOUT);

    /* In the background the driver is not called at all; resuming lets the same call through. */
    reset(0, NULL);
    pl_vk_gate_set_foreground(false);
    pthread_t t;
    run_acquire(&t);
    sleep(1);
    assert(atomic_load(&done) == 0 && atomic_load(&calls) == 0);
    pl_vk_gate_set_foreground(true);
    pthread_join(t, NULL);
    assert(atomic_load(&result) == PL_VK_SUCCESS && atomic_load(&calls) == 1);

    /* A window replaced in the background is reported out of date once, then acquires go through. */
    reset(0, NULL);
    pl_vk_gate_set_foreground(false);
    pl_vk_gate_mark_stale();
    run_acquire(&t);
    usleep(200000);
    pl_vk_gate_set_foreground(true);
    pthread_join(t, NULL);
    assert(atomic_load(&result) == PL_VK_ERROR_OUT_OF_DATE_KHR && atomic_load(&calls) == 0);
    assert(pl_vk_gate_acquire(scripted, NULL, 1000000000ull) == PL_VK_SUCCESS);

    /* A gate nobody has touched lets an acquire straight through: no set_foreground call is needed after the library loads. */
    assert(pl_vk_gate_is_foreground());
    assert(pl_vk_gate_acquire(scripted, NULL, 1000000000ull) == PL_VK_SUCCESS);

    /* Opening an open gate changes nothing and logs nothing; each real change logs one line. */
    atomic_store(&log_lines, 0);
    pl_vk_gate_set_logger(count_log);
    assert(!pl_vk_gate_set_foreground(true));
    assert(atomic_load(&log_lines) == 0);
    assert(pl_vk_gate_set_foreground(false) && !pl_vk_gate_is_foreground());
    assert(!pl_vk_gate_set_foreground(false));
    assert(pl_vk_gate_set_foreground(true) && pl_vk_gate_is_foreground());
    assert(atomic_load(&log_lines) == 2);

    /* An open that arrives while an acquire waits releases it, even if the close was sent twice. */
    reset(0, NULL);
    pl_vk_gate_set_foreground(false);
    pl_vk_gate_set_foreground(false);
    run_acquire(&t);
    usleep(200000);
    pl_vk_gate_set_foreground(true);
    pthread_join(t, NULL);
    assert(atomic_load(&result) == PL_VK_SUCCESS);

    /* A shutdown releases an acquire stuck in the background with surface lost, and later acquires no longer block. */
    reset(0, NULL);
    pl_vk_gate_set_foreground(false);
    run_acquire(&t);
    usleep(200000);
    assert(atomic_load(&done) == 0);
    pl_vk_gate_shutdown();
    pthread_join(t, NULL);
    assert(atomic_load(&result) == PL_VK_ERROR_SURFACE_LOST_KHR && atomic_load(&calls) == 0);
    assert(pl_vk_gate_is_foreground());
    assert(pl_vk_gate_acquire(scripted, NULL, 1000000000ull) == PL_VK_ERROR_OUT_OF_DATE_KHR);
    assert(pl_vk_gate_acquire(scripted, NULL, 1000000000ull) == PL_VK_SUCCESS);

    /* A timeout shorter than the nap is retried at the nap's pace, not in a busy loop. */
    reset(0, NULL);
    pl_vk_gate_set_retry_limit_ms(100);
    assert(pl_vk_gate_acquire(always_timeout, NULL, 1000ull) == PL_VK_TIMEOUT);
    assert(atomic_load(&calls) <= 100000000 / PL_VK_GATE_NAP_NS + 2);

    puts("vk_gate ok");
    return 0;
}
