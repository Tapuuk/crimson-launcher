#include "plhook.h"
#include "vk_gate.h"

#include <android/log.h>
#include <bytehook.h>
#include <dlfcn.h>
#include <shadowhook.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define TAG "PLHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

pl_ring pl_game_ring;
static char exit_path[512];

static void record(int source) {
    pl_ring_header *h = pl_game_ring.hdr;
    if (h == NULL) return;
    int32_t current = atomic_load_explicit(&h->source, memory_order_relaxed);
    if (current == PL_SOURCE_NONE) {
        int32_t expected = PL_SOURCE_NONE;
        if (!atomic_compare_exchange_strong(&h->source, &expected, source)) current = expected;
        else current = source;
    }
    if (current != source) return;
    pl_ring_offer(&pl_game_ring, pl_now_ns());
}

void pl_write_exit_once(int exit_code, int signal) {
    if (exit_path[0] == 0) return;
    int fd = open(exit_path, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char buf[48];
    const char *key = signal != 0 ? "signal=" : "exitCode=";
    size_t n = strlen(key);
    memcpy(buf, key, n);
    n += pl_fmt_dec(buf + n, signal != 0 ? signal : exit_code);
    buf[n++] = '\n';
    write(fd, buf, n);
    fsync(fd);
    close(fd);
}

/* Each resolved function pointer gets its own wrapper slot, so different libraries
 * (SDL2 vs SDL3, loader vs driver vkQueuePresentKHR) never share a forwarding target. */
#define SLOTS 6

typedef void (*fn_void)(void);
typedef void *(*fn_ctx)(void *);
typedef uintptr_t (*fn_sdl_swap)(void *);
typedef void *(*fn_proc_addr)(void *, const char *);
typedef int32_t (*fn_present)(void *, const void *);
typedef int32_t (*fn_acquire)(void *, void *, uint64_t, void *, void *, uint32_t *);
typedef int32_t (*fn_acquire2)(void *, const void *, uint32_t *);

static _Atomic(void *) real_gl_swap[SLOTS];
static _Atomic(void *) real_ctx[SLOTS];
static _Atomic(void *) real_sdl_swap[SLOTS];
static _Atomic(bool) sdl2_swap[SLOTS];
static _Atomic(void *) real_gipa[SLOTS];
static _Atomic(void *) real_gdpa[SLOTS];
static _Atomic(void *) real_present[SLOTS];
static _Atomic(void *) real_acquire[SLOTS];
static _Atomic(void *) real_acquire2[SLOTS];

static void *wrap_vk_proc(const char *name, void *real);

static __thread bool in_swap_wrapper;

#define DEF_GL_SWAP(i) static void w_gl_swap_##i(void) { \
    record(PL_SOURCE_GL_SWAP); \
    in_swap_wrapper = true; ((fn_void) atomic_load(&real_gl_swap[i]))(); in_swap_wrapper = false; }
#define DEF_CTX(i) static void *w_ctx_##i(void *src) { \
    void *r = ((fn_ctx) atomic_load(&real_ctx[i]))(src); \
    int64_t zero = 0; if (pl_game_ring.hdr) atomic_compare_exchange_strong(&pl_game_ring.hdr->context_ns, &zero, pl_now_ns()); \
    return r; }
/* SDL3's swap returns whether it presented; SDL2's returns nothing, so every SDL2 swap counts. */
#define DEF_SDL_SWAP(i) static uintptr_t w_sdl_swap_##i(void *win) { \
    uintptr_t r = ((fn_sdl_swap) atomic_load(&real_sdl_swap[i]))(win); \
    if ((r & 0xff) != 0 || atomic_load(&sdl2_swap[i])) record(PL_SOURCE_GL_SWAP); \
    return r; }
#define DEF_GIPA(i) static void *w_gipa_##i(void *inst, const char *name) { return wrap_vk_proc(name, ((fn_proc_addr) atomic_load(&real_gipa[i]))(inst, name)); }
#define DEF_GDPA(i) static void *w_gdpa_##i(void *dev, const char *name) { return wrap_vk_proc(name, ((fn_proc_addr) atomic_load(&real_gdpa[i]))(dev, name)); }
#define DEF_PRESENT(i) static int32_t w_present_##i(void *queue, const void *info) { record(PL_SOURCE_VK_PRESENT); return ((fn_present) atomic_load(&real_present[i]))(queue, info); }
/* Minecraft treats an acquire timeout as fatal, and the TextureView consumer stops taking buffers in the background. */
typedef struct { fn_acquire real; void *dev, *swapchain, *semaphore, *fence; uint32_t *index; } acquire_args;
static int32_t call_acquire(void *p, uint64_t timeout) {
    acquire_args *a = p;
    return a->real(a->dev, a->swapchain, timeout, a->semaphore, a->fence, a->index);
}
typedef struct { fn_acquire2 real; void *dev; const void *info; uint32_t *index; } acquire2_args;
static int32_t call_acquire2(void *p, uint64_t timeout) {
    acquire2_args *a = p;
    return a->real(a->dev, a->info, a->index);
}
/* VkAcquireNextImageInfoKHR: sType, pNext, swapchain, then the timeout. */
#if UINTPTR_MAX == 0xffffffffu
#define ACQUIRE2_TIMEOUT_OFFSET 16
#else
#define ACQUIRE2_TIMEOUT_OFFSET 24
#endif
#define DEF_ACQUIRE(i) static int32_t w_acquire_##i(void *dev, void *swapchain, uint64_t timeout, void *semaphore, void *fence, uint32_t *index) { \
    acquire_args a = {(fn_acquire) atomic_load(&real_acquire[i]), dev, swapchain, semaphore, fence, index}; \
    return pl_vk_gate_acquire(call_acquire, &a, timeout); }
#define DEF_ACQUIRE2(i) static int32_t w_acquire2_##i(void *dev, const void *info, uint32_t *index) { \
    acquire2_args a = {(fn_acquire2) atomic_load(&real_acquire2[i]), dev, info, index}; \
    uint64_t timeout = info == NULL ? 0 : *(const uint64_t *) ((const char *) info + ACQUIRE2_TIMEOUT_OFFSET); \
    return pl_vk_gate_acquire(call_acquire2, &a, timeout); }
#define DEF_ALL(M) M(0) M(1) M(2) M(3) M(4) M(5)

DEF_ALL(DEF_GL_SWAP)
DEF_ALL(DEF_CTX)
DEF_ALL(DEF_SDL_SWAP)
DEF_ALL(DEF_GIPA)
DEF_ALL(DEF_GDPA)
DEF_ALL(DEF_PRESENT)
DEF_ALL(DEF_ACQUIRE)
DEF_ALL(DEF_ACQUIRE2)

#define TABLE(name) { (void *) name##_0, (void *) name##_1, (void *) name##_2, (void *) name##_3, (void *) name##_4, (void *) name##_5 }
static void *const wrappers_gl_swap[SLOTS] = TABLE(w_gl_swap);
static void *const wrappers_ctx[SLOTS] = TABLE(w_ctx);
static void *const wrappers_sdl_swap[SLOTS] = TABLE(w_sdl_swap);
static void *const wrappers_gipa[SLOTS] = TABLE(w_gipa);
static void *const wrappers_gdpa[SLOTS] = TABLE(w_gdpa);
static void *const wrappers_present[SLOTS] = TABLE(w_present);
static void *const wrappers_acquire[SLOTS] = TABLE(w_acquire);
static void *const wrappers_acquire2[SLOTS] = TABLE(w_acquire2);

static void *slot_for(_Atomic(void *) *reals, void *const *wrappers, void *real) {
    if (real == NULL) return NULL;
    for (int i = 0; i < SLOTS; i++) {
        if (wrappers[i] == real) return real;
    }
    for (int i = 0; i < SLOTS; i++) {
        void *cur = atomic_load(&reals[i]);
        if (cur == real) return wrappers[i];
        if (cur == NULL) {
            void *expected = NULL;
            if (atomic_compare_exchange_strong(&reals[i], &expected, real)) return wrappers[i];
            if (expected == real) return wrappers[i];
        }
    }
    return real;
}

static void *wrap_vk_proc(const char *name, void *real) {
    if (name == NULL || real == NULL) return real;
    if (strcmp(name, "vkQueuePresentKHR") == 0) return slot_for(real_present, wrappers_present, real);
    if (strcmp(name, "vkAcquireNextImageKHR") == 0) {
        LOGI("Vulkan acquire gated");
        return slot_for(real_acquire, wrappers_acquire, real);
    }
    if (strcmp(name, "vkAcquireNextImage2KHR") == 0) {
        LOGI("Vulkan acquire2 gated");
        return slot_for(real_acquire2, wrappers_acquire2, real);
    }
    if (strcmp(name, "vkGetDeviceProcAddr") == 0) return slot_for(real_gdpa, wrappers_gdpa, real);
    if (strcmp(name, "vkGetInstanceProcAddr") == 0) return slot_for(real_gipa, wrappers_gipa, real);
    return real;
}

typedef void *(*dlsym_t)(void *, const char *);
typedef void (*exit_t)(int);
typedef int (*sigaction_t)(int, const struct sigaction *, struct sigaction *);

static void *pl_dlsym(void *handle, const char *symbol) {
    void *r = BYTEHOOK_CALL_PREV(pl_dlsym, dlsym_t, handle, symbol);
    BYTEHOOK_POP_STACK();
    if (r == NULL || symbol == NULL) return r;
    if (strcmp(symbol, "pojavSwapBuffers") == 0) return slot_for(real_gl_swap, wrappers_gl_swap, r);
    if (strcmp(symbol, "pojavCreateContext") == 0) return slot_for(real_ctx, wrappers_ctx, r);
    if (strcmp(symbol, "SDL_GL_SwapWindow") == 0) {
        void *w = slot_for(real_sdl_swap, wrappers_sdl_swap, r);
        Dl_info info;
        bool sdl2 = dladdr(r, &info) != 0 && info.dli_fname != NULL && strstr(info.dli_fname, "SDL2") != NULL;
        for (int i = 0; i < SLOTS; i++) if (wrappers_sdl_swap[i] == w) atomic_store(&sdl2_swap[i], sdl2);
        return w;
    }
    return wrap_vk_proc(symbol, r);
}

/* An inline hook on libc's exit sees every caller, including libraries bytehook must leave alone. */
static void pl_exit(int code) {
    pl_write_exit_once(code, 0);
    SHADOWHOOK_CALL_PREV(pl_exit, exit_t, code);
}

/* Callee-side frame hooks for 16 KB pages, where LWJGL's own dlsym calls cannot be hooked. */
static void pl_swap_inline(void) {
    if (!in_swap_wrapper) record(PL_SOURCE_GL_SWAP);
    SHADOWHOOK_CALL_PREV(pl_swap_inline, fn_void);
    SHADOWHOOK_POP_STACK();
}

static void *pl_gipa_inline(void *inst, const char *name) {
    void *r = SHADOWHOOK_CALL_PREV(pl_gipa_inline, fn_proc_addr, inst, name);
    SHADOWHOOK_POP_STACK();
    return wrap_vk_proc(name, r);
}

static void *pl_gdpa_inline(void *dev, const char *name) {
    void *r = SHADOWHOOK_CALL_PREV(pl_gdpa_inline, fn_proc_addr, dev, name);
    SHADOWHOOK_POP_STACK();
    return wrap_vk_proc(name, r);
}

/* Only valid while pl_sigaction is on the stack (bytehook resolves "prev" per hook frame). */
static __thread sigaction_t current_prev_sigaction;

int pl_sigaction_call_prev(int sig, const struct sigaction *act, struct sigaction *old) {
    return current_prev_sigaction(sig, act, old);
}

static int pl_sigaction(int sig, const struct sigaction *act, struct sigaction *old) {
    int r;
    current_prev_sigaction = (sigaction_t) bytehook_get_prev_func((void *) pl_sigaction);
    if (sig == SIGABRT) {
        r = pl_crash_sigaction_hook(sig, act, old);
    } else {
        r = current_prev_sigaction(sig, act, old);
    }
    BYTEHOOK_POP_STACK();
    return r;
}

static bool hooks_installed = false;
static jint installed_flags = 0;

static jint install(const char *ring_path, const char *crash_path, const char *exit_file) {
    jint flags = 0;
    snprintf(exit_path, sizeof(exit_path), "%s", exit_file);
    if (!pl_ring_map(&pl_game_ring, ring_path, false, 0)) {
        LOGW("Cannot map frame ring %s: %s", ring_path, strerror(errno));
        flags |= PL_HOOK_RING_FAILED;
    }
    pl_crash_capture_init(crash_path);
    if (hooks_installed) {
        flags |= installed_flags;
        if (pl_game_ring.hdr != NULL) atomic_store(&pl_game_ring.hdr->hook_flags, flags);
        return flags;
    }
    int status = bytehook_init(BYTEHOOK_MODE_AUTOMATIC, false);
    if (status != BYTEHOOK_STATUS_CODE_OK) {
        LOGW("bytehook_init failed: %d", status);
        flags |= PL_HOOK_BYTEHOOK_FAILED;
    } else {
        if (bytehook_hook_all(NULL, "dlsym", (void *) pl_dlsym, NULL, NULL) != NULL) flags |= PL_HOOK_DLSYM;
        if (bytehook_hook_all(NULL, "sigaction", (void *) pl_sigaction, NULL, NULL) != NULL) flags |= PL_HOOK_SIGACTION;
    }
    if (shadowhook_hook_sym_name("libc.so", "exit", (void *) pl_exit, NULL) != NULL) flags |= PL_HOOK_EXIT;
    if (getpagesize() > 4096) {
        if (shadowhook_hook_sym_name("libpojavexec.so", "pojavSwapBuffers", (void *) pl_swap_inline, NULL) != NULL)
            flags |= PL_HOOK_INLINE_SWAP;
        if (shadowhook_hook_sym_name("libvulkan.so", "vkGetInstanceProcAddr", (void *) pl_gipa_inline, NULL) != NULL &&
            shadowhook_hook_sym_name("libvulkan.so", "vkGetDeviceProcAddr", (void *) pl_gdpa_inline, NULL) != NULL)
            flags |= PL_HOOK_INLINE_VK;
    }
    flags |= pl_emulator_gl_install();
    flags |= pl_bridge_guard_install();
    hooks_installed = true;
    installed_flags = flags & ~(PL_HOOK_RING_FAILED);
    if (pl_game_ring.hdr != NULL) atomic_store(&pl_game_ring.hdr->hook_flags, flags);
    LOGI("Hooks installed, flags=0x%x", flags);
    return flags;
}

#define JNI_FN(name) JNIEXPORT __attribute__((visibility("default"))) Java_com_phonelauncher_engine_frames_PlHookNative_##name

static const char EMPTY[] = "";
static const char *utf(JNIEnv *env, jstring s) {
    const char *c = s == NULL ? NULL : (*env)->GetStringUTFChars(env, s, NULL);
    return c == NULL ? EMPTY : c;
}
static void release(JNIEnv *env, jstring s, const char *c) { if (s != NULL && c != EMPTY) (*env)->ReleaseStringUTFChars(env, s, c); }

jint JNI_FN(nativeInstall)(JNIEnv *env, jclass cls, jstring ring, jstring crash, jstring exit_file) {
    const char *r = utf(env, ring), *c = utf(env, crash), *e = utf(env, exit_file);
    jint flags = install(r, c, e);
    release(env, ring, r); release(env, crash, c); release(env, exit_file, e);
    return flags;
}

/* bytehook 1.1 on arm64 watches dlopen through shadowhook. Without shadowhook_init every bytehook task
 * fails with INITERR_DLMTR, and bytehook remembers the failure, so this must run before the first hook. */
/* Keeps bytehook out of a library the linker loaded in 16 KB compat mode: after patching a GOT it restores
 * the segment's own protection, which drops exec from code sharing that writable-executable page. */
void JNI_FN(nativeIgnoreCaller)(JNIEnv *env, jclass cls, jstring path_suffix) {
    const char *p = utf(env, path_suffix);
    bytehook_add_ignore(p);
    release(env, path_suffix, p);
}

jint JNI_FN(nativeInitShadowhook)(JNIEnv *env, jclass cls) {
    int r = shadowhook_init(SHADOWHOOK_MODE_SHARED, false);
    if (r != 0) LOGW("shadowhook_init failed: %d", r);
    return r;
}

void JNI_FN(nativeWriteExit)(JNIEnv *env, jclass cls, jint code, jint signal) {
    pl_write_exit_once(code, signal);
}

/* The game's Activity is started (true) or stopped (false); a Vulkan acquire waits out the stopped stretch. */
static void gate_log(const char *msg) { LOGI("%s", msg); }

__attribute__((constructor)) static void gate_init(void) { pl_vk_gate_set_logger(gate_log); }

void JNI_FN(nativeSetForeground)(JNIEnv *env, jclass cls, jboolean foreground) {
    pl_vk_gate_set_foreground(foreground == JNI_TRUE);
}

void JNI_FN(nativeMarkSwapchainStale)(JNIEnv *env, jclass cls) {
    pl_vk_gate_mark_stale();
}

void JNI_FN(nativeShutdownGate)(JNIEnv *env, jclass cls) {
    pl_vk_gate_shutdown();
}

void JNI_FN(nativeSurfaceFrame)(JNIEnv *env, jclass cls, jlong now_ns) {
    pl_ring_header *h = pl_game_ring.hdr;
    if (h == NULL) return;
    atomic_fetch_add(&h->surface_frames, 1);
    int64_t zero = 0;
    atomic_compare_exchange_strong(&h->surface_first_ns, &zero, now_ns);
    record(PL_SOURCE_SURFACE);
}

jboolean JNI_FN(nativeCreateRing)(JNIEnv *env, jclass cls, jstring path, jint capacity) {
    const char *p = utf(env, path);
    pl_ring ring;
    bool ok = pl_ring_map(&ring, p, true, (uint32_t) capacity);
    if (ok) pl_ring_unmap(&ring);
    release(env, path, p);
    return ok;
}

jlong JNI_FN(nativeOpen)(JNIEnv *env, jclass cls, jstring path) {
    const char *p = utf(env, path);
    pl_ring *ring = calloc(1, sizeof(pl_ring));
    bool ok = ring != NULL && pl_ring_map(ring, p, false, 0);
    release(env, path, p);
    if (!ok) { free(ring); return 0; }
    return (jlong) (intptr_t) ring;
}

jint JNI_FN(nativeDrain)(JNIEnv *env, jclass cls, jlong handle, jlongArray out) {
    pl_ring *ring = (pl_ring *) (intptr_t) handle;
    if (ring == NULL || out == NULL) return 0;
    jsize len = (*env)->GetArrayLength(env, out);
    jlong *buf = (*env)->GetLongArrayElements(env, out, NULL);
    if (buf == NULL) return 0;
    uint32_t n = pl_ring_drain(ring, (int64_t *) buf, (uint32_t) len);
    (*env)->ReleaseLongArrayElements(env, out, buf, 0);
    return (jint) n;
}

jint JNI_FN(nativePeek)(JNIEnv *env, jclass cls, jlong handle, jlongArray out) {
    pl_ring *ring = (pl_ring *) (intptr_t) handle;
    if (ring == NULL || out == NULL) return 0;
    jsize len = (*env)->GetArrayLength(env, out);
    jlong *buf = (*env)->GetLongArrayElements(env, out, NULL);
    if (buf == NULL) return 0;
    uint32_t n = pl_ring_peek(ring, (int64_t *) buf, (uint32_t) len);
    (*env)->ReleaseLongArrayElements(env, out, buf, 0);
    return (jint) n;
}

jlong JNI_FN(nativeHeaderLong)(JNIEnv *env, jclass cls, jlong handle, jint offset) {
    pl_ring *ring = (pl_ring *) (intptr_t) handle;
    if (ring == NULL || offset < 0 || offset > (jint) (PL_RING_HEADER_BYTES - 8) || (offset & 7) != 0) return 0;
    return (jlong) atomic_load((_Atomic int64_t *) ((uint8_t *) ring->hdr + offset));
}

void JNI_FN(nativePublishHeap)(JNIEnv *env, jclass cls, jlong handle, jlong used, jlong max) {
    pl_ring *ring = (pl_ring *) (intptr_t) handle;
    if (ring == NULL) return;
    atomic_store(&ring->hdr->heap_max, (int64_t) max);
    atomic_store(&ring->hdr->heap_used, (int64_t) used);
}

jint JNI_FN(nativeHeaderInt)(JNIEnv *env, jclass cls, jlong handle, jint offset) {
    pl_ring *ring = (pl_ring *) (intptr_t) handle;
    if (ring == NULL || offset < 0 || offset > (jint) (PL_RING_HEADER_BYTES - 4) || (offset & 3) != 0) return 0;
    return (jint) atomic_load((_Atomic int32_t *) ((uint8_t *) ring->hdr + offset));
}

void JNI_FN(nativeClose)(JNIEnv *env, jclass cls, jlong handle) {
    pl_ring *ring = (pl_ring *) (intptr_t) handle;
    if (ring == NULL) return;
    pl_ring_unmap(ring);
    free(ring);
}
