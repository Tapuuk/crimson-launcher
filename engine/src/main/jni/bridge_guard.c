#include "plhook.h"

#include <EGL/egl.h>
#include <android/log.h>
#include <dlfcn.h>
#include <environ/environ.h>
#include <pthread.h>
#include <shadowhook.h>
#include <stddef.h>

#define TAG "PLHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define RENDERER_VULKAN 4

/*
 * libpojavexec's GLFW entry points call through br_* function pointers that only pojavInit fills in. A game that
 * opens its window through SDL (Minecraft 26.3 and newer) never runs pojavInit, so any mod that still calls GLFW,
 * such as Crash Assistant's glfwGetCurrentContext, would jump to address 0. These wrappers do what the entry point
 * would have done when the pointer is set and otherwise answer as a GLFW with no window of its own would.
 */
static void *bridge;
static void **p_get_current;
static void **p_swap_buffers;
static void **p_make_current;
static void **p_init_context;
static void **p_swap_interval;
static struct pojav_environ_s **p_environ;
static EGLContext (**p_egl_current)(void);
static pthread_once_t resolved = PTHREAD_ONCE_INIT;
static EGLContext (*libegl_current)(void);

static void resolve(void) {
    bridge = dlopen("libpojavexec.so", RTLD_NOW | RTLD_NOLOAD);
    if (bridge == NULL) return;
    p_get_current = dlsym(bridge, "br_get_current");
    p_swap_buffers = dlsym(bridge, "br_swap_buffers");
    p_make_current = dlsym(bridge, "br_make_current");
    p_init_context = dlsym(bridge, "br_init_context");
    p_swap_interval = dlsym(bridge, "br_swap_interval");
    p_environ = dlsym(bridge, "pojav_environ");
    p_egl_current = dlsym(bridge, "eglGetCurrentContext_p");
    void *egl = dlopen("libEGL.so", RTLD_NOW);
    if (egl != NULL) libegl_current = (EGLContext (*)(void)) dlsym(egl, "eglGetCurrentContext");
}

static bool unset(void **slot) {
    pthread_once(&resolved, resolve);
    return slot != NULL && *slot == NULL;
}

/* The calling thread's current EGL context from the EGL the game uses, or NULL. */
static void *current_egl_context(void) {
    pthread_once(&resolved, resolve);
    EGLContext (*get)(void) = p_egl_current != NULL && *p_egl_current != NULL ? *p_egl_current : libegl_current;
    return get != NULL ? (void *) get() : NULL;
}

static void *pl_get_current_context(void) {
    if (unset(p_get_current)) {
        SHADOWHOOK_POP_STACK();
        return current_egl_context();
    }
    void *r = SHADOWHOOK_CALL_PREV(pl_get_current_context, void *(*)(void));
    SHADOWHOOK_POP_STACK();
    return r;
}

static void pl_swap_buffers(void) {
    if (unset(p_swap_buffers)) {
        SHADOWHOOK_POP_STACK();
        return;
    }
    SHADOWHOOK_CALL_PREV(pl_swap_buffers, void (*)(void));
    SHADOWHOOK_POP_STACK();
}

static void pl_make_current(void *window) {
    if (unset(p_make_current)) {
        SHADOWHOOK_POP_STACK();
        return;
    }
    SHADOWHOOK_CALL_PREV(pl_make_current, void (*)(void *), window);
    SHADOWHOOK_POP_STACK();
}

/* A Vulkan window never reaches br_init_context: the entry point hands back the Android window itself. */
static void *pl_create_context(void *src) {
    pthread_once(&resolved, resolve);
    bool vulkan = p_environ != NULL && *p_environ != NULL && (*p_environ)->config_renderer == RENDERER_VULKAN;
    if (unset(p_init_context) && !vulkan) {
        SHADOWHOOK_POP_STACK();
        return NULL;
    }
    void *r = SHADOWHOOK_CALL_PREV(pl_create_context, void *(*)(void *), src);
    SHADOWHOOK_POP_STACK();
    return r;
}

static void pl_swap_interval(int interval) {
    if (unset(p_swap_interval)) {
        SHADOWHOOK_POP_STACK();
        return;
    }
    SHADOWHOOK_CALL_PREV(pl_swap_interval, void (*)(int), interval);
    SHADOWHOOK_POP_STACK();
}

int pl_bridge_guard_install(void) {
    pthread_once(&resolved, resolve);
    static const struct { const char *name; void *wrapper; } guards[] = {
        {"pojavGetCurrentContext", (void *) pl_get_current_context},
        {"pojavSwapBuffers", (void *) pl_swap_buffers},
        {"pojavMakeCurrent", (void *) pl_make_current},
        {"pojavCreateContext", (void *) pl_create_context},
        {"pojavSwapInterval", (void *) pl_swap_interval},
    };
    int hooked = 0;
    for (size_t i = 0; i < sizeof(guards) / sizeof(guards[0]); i++) {
        if (shadowhook_hook_sym_name("libpojavexec.so", guards[i].name, guards[i].wrapper, NULL) != NULL) hooked++;
        else LOGW("Cannot guard %s", guards[i].name);
    }
    LOGI("Bridge guards installed: %d of %zu", hooked, sizeof(guards) / sizeof(guards[0]));
    return hooked == (int) (sizeof(guards) / sizeof(guards[0])) ? PL_HOOK_BRIDGE_GUARD : 0;
}
