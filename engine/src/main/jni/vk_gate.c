#include "vk_gate.h"

#include <pthread.h>
#include <time.h>

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed = PTHREAD_COND_INITIALIZER;
/* Starts open: only an explicit set_foreground(false) closes the gate. */
static bool backgrounded = false;
static bool stale;
/* Bumped by pl_vk_gate_shutdown so an acquire waiting in the background gives up instead of waiting forever. */
static uint64_t shutdowns;
static pl_vk_gate_log_fn logger;
static uint64_t retry_limit_ms = 15000;

static uint64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t) ts.tv_sec * 1000u + (uint64_t) ts.tv_nsec / 1000000u;
}

void pl_vk_gate_set_logger(pl_vk_gate_log_fn fn) { logger = fn; }

static void say(const char *msg) {
    pl_vk_gate_log_fn fn = logger;
    if (fn != NULL) fn(msg);
}

bool pl_vk_gate_set_foreground(bool foreground) {
    pthread_mutex_lock(&lock);
    bool changed_state = backgrounded == foreground;
    backgrounded = !foreground;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
    if (changed_state) say(foreground ? "Vulkan gate open: game in the foreground" : "Vulkan gate closed: game in the background");
    return changed_state;
}

bool pl_vk_gate_is_foreground(void) {
    pthread_mutex_lock(&lock);
    bool fg = !backgrounded;
    pthread_mutex_unlock(&lock);
    return fg;
}

void pl_vk_gate_mark_stale(void) {
    pthread_mutex_lock(&lock);
    stale = true;
    pthread_mutex_unlock(&lock);
}

void pl_vk_gate_shutdown(void) {
    pthread_mutex_lock(&lock);
    bool was_waiting = backgrounded;
    backgrounded = false;
    stale = true;
    shutdowns++;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
    say(was_waiting ? "Vulkan gate shut down: releasing waiting acquires" : "Vulkan gate shut down");
}

void pl_vk_gate_set_retry_limit_ms(uint64_t ms) {
    pthread_mutex_lock(&lock);
    retry_limit_ms = ms;
    pthread_mutex_unlock(&lock);
}

/* Blocks while backgrounded; returns VK_SUCCESS, or the result to report instead of acquiring. */
static int32_t wait_for_foreground(uint64_t *limit_ms) {
    pthread_mutex_lock(&lock);
    uint64_t gen = shutdowns;
    bool waited = backgrounded;
    if (waited) {
        pthread_mutex_unlock(&lock);
        say("Vulkan acquire waiting for the game to come back");
        pthread_mutex_lock(&lock);
    }
    while (backgrounded && gen == shutdowns) pthread_cond_wait(&changed, &lock);
    bool lost = gen != shutdowns;
    bool out_of_date = stale;
    if (!lost) stale = false;
    *limit_ms = retry_limit_ms;
    pthread_mutex_unlock(&lock);
    if (waited) say("Vulkan acquire released");
    if (lost) return PL_VK_ERROR_SURFACE_LOST_KHR;
    return out_of_date ? PL_VK_ERROR_OUT_OF_DATE_KHR : PL_VK_SUCCESS;
}

int32_t pl_vk_gate_acquire(pl_vk_acquire_call call, void *arg, uint64_t timeout_ns) {
    uint64_t limit_ms;
    int32_t early = wait_for_foreground(&limit_ms);
    if (early != PL_VK_SUCCESS) return early;
    uint64_t foreground_since = now_ms();
    for (;;) {
        int32_t r = call(arg, timeout_ns);
        if (r != PL_VK_TIMEOUT && r != PL_VK_NOT_READY) return r;
        /* A timeout while the Activity is stopping is the consumer going away, not a hung GPU. */
        pthread_mutex_lock(&lock);
        bool away = backgrounded;
        pthread_mutex_unlock(&lock);
        if (away) {
            early = wait_for_foreground(&limit_ms);
            if (early != PL_VK_SUCCESS) return early;
            foreground_since = now_ms();
            continue;
        }
        if (now_ms() - foreground_since >= limit_ms) return r;
        /* A zero or tiny timeout returns at once, so give the consumer a moment instead of spinning. */
        if (timeout_ns < PL_VK_GATE_NAP_NS) {
            struct timespec nap = {0, PL_VK_GATE_NAP_NS};
            nanosleep(&nap, NULL);
        }
    }
}
