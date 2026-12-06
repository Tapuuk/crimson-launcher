#pragma once

#include <stdbool.h>
#include <stdint.h>

#define PL_VK_SUCCESS 0
#define PL_VK_NOT_READY 1
#define PL_VK_TIMEOUT 2
#define PL_VK_ERROR_OUT_OF_DATE_KHR (-1000001004)
#define PL_VK_ERROR_SURFACE_LOST_KHR (-1000000000)

/* A retry whose driver timeout is shorter than this sleeps this long first. */
#define PL_VK_GATE_NAP_NS 2000000

/* Calls the driver's acquire with the given timeout and returns its VkResult. */
typedef int32_t (*pl_vk_acquire_call)(void *arg, uint64_t timeout_ns);

/* The game's window is on screen (true) or its Activity is stopped and nothing consumes the swapchain (false). */
bool pl_vk_gate_set_foreground(bool foreground);

/* The gate starts in the foreground state; a call that finds the state already set changes nothing. */
bool pl_vk_gate_is_foreground(void);

/* Receives one line per gate state change and per acquire that starts or stops waiting. */
typedef void (*pl_vk_gate_log_fn)(const char *msg);
void pl_vk_gate_set_logger(pl_vk_gate_log_fn fn);

/* The Activity's window was replaced, so the next acquire after the game comes back reports the swapchain out of date. */
void pl_vk_gate_mark_stale(void);

/*
 * The game's window is gone for good: acquires waiting in the background return VK_ERROR_SURFACE_LOST_KHR, and the
 * gate opens with the swapchain marked out of date, so nothing blocks on it any more. A later window just opens it again.
 */
void pl_vk_gate_shutdown(void);

/* How long a foreground acquire keeps retrying VK_TIMEOUT / VK_NOT_READY before passing the result through. */
void pl_vk_gate_set_retry_limit_ms(uint64_t ms);

/*
 * An acquire that waits while the game is in the background and retries timeouts in the foreground.
 * Returns VK_ERROR_OUT_OF_DATE_KHR once after a background stretch that replaced the window.
 */
int32_t pl_vk_gate_acquire(pl_vk_acquire_call call, void *arg, uint64_t timeout_ns);
