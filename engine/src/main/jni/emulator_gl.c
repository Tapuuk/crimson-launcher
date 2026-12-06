#include "plhook.h"

#include <android/log.h>
#include <shadowhook.h>
#include <stdatomic.h>
#include <string.h>
#include <sys/system_properties.h>

#define TAG "PLHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define GLES_LIB "libGLESv2_emulation.so"
#define GL_UNPACK_IMAGE_HEIGHT 0x806E

typedef void (*tex_sub_image_2d_t)(unsigned, int, int, int, int, int, unsigned, unsigned, const void *);
typedef void (*tex_image_2d_t)(unsigned, int, int, int, int, int, unsigned, unsigned, const void *);
typedef void (*get_integerv_t)(unsigned, int *);
typedef void (*pixel_storei_t)(unsigned, int);

/*
 * The emulator's GLES encoder sizes a 2D upload with GL_UNPACK_IMAGE_HEIGHT, which GLES 3 applies only to 3D
 * and array uploads. After 26.2 sets it to 6144 for its cube maps, a 512x64 glTexSubImage2D is sent as 12 MB
 * read from a 128 KB buffer: the pipe write faults and the emulator hangs (API 30+) or aborts (API 26). Real
 * drivers ignore the value, so it is cleared around 2D uploads, in the emulator's GLES library only.
 */
static _Atomic(get_integerv_t) get_integerv;
static _Atomic(pixel_storei_t) pixel_storei;

static bool resolve(void) {
    if (atomic_load(&pixel_storei) != NULL) return true;
    void *lib = shadowhook_dlopen(GLES_LIB);
    if (lib == NULL) return false;
    get_integerv_t get = (get_integerv_t) shadowhook_dlsym(lib, "glGetIntegerv");
    pixel_storei_t store = (pixel_storei_t) shadowhook_dlsym(lib, "glPixelStorei");
    shadowhook_dlclose(lib);
    if (get == NULL || store == NULL) return false;
    atomic_store(&get_integerv, get);
    atomic_store(&pixel_storei, store);
    return true;
}

static int clear_image_height(void) {
    if (!resolve()) return 0;
    int height = 0;
    atomic_load(&get_integerv)(GL_UNPACK_IMAGE_HEIGHT, &height);
    if (height != 0) atomic_load(&pixel_storei)(GL_UNPACK_IMAGE_HEIGHT, 0);
    return height;
}

static void restore_image_height(int height) {
    if (height != 0) atomic_load(&pixel_storei)(GL_UNPACK_IMAGE_HEIGHT, height);
}

static void pl_tex_sub_image_2d(unsigned target, int level, int x, int y, int w, int h, unsigned format, unsigned type,
                                const void *pixels) {
    int height = clear_image_height();
    SHADOWHOOK_CALL_PREV(pl_tex_sub_image_2d, tex_sub_image_2d_t, target, level, x, y, w, h, format, type, pixels);
    restore_image_height(height);
    SHADOWHOOK_POP_STACK();
}

static void pl_tex_image_2d(unsigned target, int level, int internal_format, int w, int h, int border, unsigned format,
                            unsigned type, const void *pixels) {
    int height = clear_image_height();
    SHADOWHOOK_CALL_PREV(pl_tex_image_2d, tex_image_2d_t, target, level, internal_format, w, h, border, format, type, pixels);
    restore_image_height(height);
    SHADOWHOOK_POP_STACK();
}

static bool property_is(const char *name, const char *value) {
    char v[PROP_VALUE_MAX] = "";
    return __system_property_get(name, v) > 0 && strcmp(v, value) == 0;
}

int pl_emulator_gl_install(void) {
    if (!property_is("ro.kernel.qemu", "1") && !property_is("ro.boot.qemu", "1")) return 0;
    /* The library loads with the first EGL display; until then shadowhook keeps the hooks pending. */
    if (shadowhook_hook_sym_name(GLES_LIB, "glTexSubImage2D", (void *) pl_tex_sub_image_2d, NULL) == NULL ||
        shadowhook_hook_sym_name(GLES_LIB, "glTexImage2D", (void *) pl_tex_image_2d, NULL) == NULL) {
        LOGW("Emulator GL upload hooks failed: %s", shadowhook_to_errmsg(shadowhook_get_errno()));
        return 0;
    }
    LOGI("Emulator GL upload hooks installed");
    return PL_HOOK_EMULATOR_GL;
}
