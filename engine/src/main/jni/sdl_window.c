#include <EGL/egl.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <shadowhook.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define TAG "PLHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define PL_SDL_WINDOWS 1
#define PL_SDL_MESSAGE_BOX 2
#define PL_SDL_LOAD_OBJECT 4
#define PL_SDL_EGL_CONTEXTS 8
#define PL_SDL_DESKTOP_GL 16
#define PL_SDL_INPUT_GUARD 32

/* SDL3 UI event ranges: window (0x200..0x2FF), keyboard/text (0x300..0x3FF), mouse (0x400..0x4FF). */
#define PL_SDL_UI_EVENT_MIN 0x200u
#define PL_SDL_UI_EVENT_MAX 0x4FFu

#define SDL_GL_CONTEXT_MAJOR_VERSION 17
#define SDL_GL_CONTEXT_MINOR_VERSION 18
#define SDL_GL_CONTEXT_PROFILE_MASK 20

#define SDL_WINDOW_HIDDEN 0x8ULL

typedef void *(*create_window_t)(const char *, int, int, uint64_t);
typedef void (*destroy_window_t)(void *);
typedef bool (*show_window_t)(void *);
typedef void *(*load_object_t)(const char *);
typedef void *(*loader_dlopen_t)(const char *, const char *, int);
typedef void (*load_vulkan_t)(void);
typedef bool (*dlsym_egl_t)(void);
typedef void (*reset_attributes_t)(void);
typedef bool (*set_attribute_t)(int, int);
typedef void *(*load_function_t)(void *, const char *);
typedef EGLBoolean (*make_current_t)(EGLDisplay, EGLSurface, EGLSurface, EGLContext);
typedef EGLBoolean (*destroy_context_t)(EGLDisplay, EGLContext);
typedef EGLBoolean (*query_context_t)(EGLDisplay, EGLContext, EGLint, EGLint *);
typedef EGLBoolean (*choose_config_t)(EGLDisplay, const EGLint *, EGLConfig *, EGLint, EGLint *);
typedef EGLSurface (*create_pbuffer_t)(EGLDisplay, EGLConfig, const EGLint *);
typedef EGLBoolean (*destroy_surface_t)(EGLDisplay, EGLSurface);
typedef EGLBoolean (*terminate_t)(EGLDisplay);
typedef EGLBoolean (*swap_buffers_t)(EGLDisplay, EGLSurface);
typedef const char *(*query_string_t)(EGLDisplay, EGLint);

/* The head of SDL_MessageBoxData, enough to log what the game wanted to say. */
typedef struct {
    uint32_t flags;
    void *window;
    const char *title;
    const char *message;
} message_box_head;

typedef void *(*create_window_with_properties_t)(uint32_t);
typedef bool (*get_boolean_property_t)(uint32_t, const char *, bool);
typedef int64_t (*get_number_property_t)(uint32_t, const char *, int64_t);
typedef const char *(*get_string_property_t)(uint32_t, const char *, const char *);

/*
 * SDL on Android has one window, the Activity's surface, and refuses a second one. Minecraft 26.3 opens a hidden
 * utility window for its GL context, a test window, and then the game window, all at once; lwjgl3ify 3 opens its
 * Display with SDL_CreateWindowWithProperties and then a hidden window for a shared GL context. Every window after
 * the first is the first one again; it is destroyed when the last of them is. The lock is recursive because an SDL
 * built without its dynamic API calls SDL_CreateWindowWithProperties from inside SDL_CreateWindow.
 */
static pthread_mutex_t window_lock = PTHREAD_RECURSIVE_MUTEX_INITIALIZER_NP;
static void *window;
static int window_refs;
static show_window_t show_window;
static get_boolean_property_t get_boolean_property;
static get_number_property_t get_number_property;
static get_string_property_t get_string_property;

/* Hands out the open window again, or NULL when none is open. Called with window_lock held. */
static void *reuse_window(bool hidden, bool *show) {
    if (window == NULL) return NULL;
    window_refs++;
    *show = !hidden;
    return window;
}

static void opened(void *r, bool show, const char *title, int open) {
    if (show && show_window != NULL) show_window(r);
    LOGI("SDL_CreateWindow \"%s\" -> %p (%d open)", title == NULL ? "" : title, r, open);
}

static void *pl_sdl_create_window(const char *title, int w, int h, uint64_t flags) {
    bool show = false;
    pthread_mutex_lock(&window_lock);
    void *r = reuse_window((flags & SDL_WINDOW_HIDDEN) != 0, &show);
    if (r == NULL) {
        r = SHADOWHOOK_CALL_PREV(pl_sdl_create_window, create_window_t, title, w, h, flags);
        if (r != NULL) {
            window = r;
            window_refs = 1;
        }
    }
    int open = window_refs;
    pthread_mutex_unlock(&window_lock);
    opened(r, show, title, open);
    SHADOWHOOK_POP_STACK();
    return r;
}

static void *pl_sdl_create_window_with_properties(uint32_t props) {
    bool show = false;
    bool hidden = (get_boolean_property != NULL && get_boolean_property(props, "SDL.window.create.hidden", false)) ||
                  (get_number_property != NULL && (get_number_property(props, "SDL.window.create.flags", 0) & SDL_WINDOW_HIDDEN) != 0);
    const char *title = get_string_property != NULL ? get_string_property(props, "SDL.window.create.title", "") : "";
    pthread_mutex_lock(&window_lock);
    void *r = reuse_window(hidden, &show);
    if (r == NULL) {
        r = SHADOWHOOK_CALL_PREV(pl_sdl_create_window_with_properties, create_window_with_properties_t, props);
        if (r != NULL) {
            window = r;
            window_refs = 1;
        }
    }
    int open = window_refs;
    pthread_mutex_unlock(&window_lock);
    opened(r, show, title, open);
    SHADOWHOOK_POP_STACK();
    return r;
}

static void pl_sdl_destroy_window(void *w) {
    bool destroy = true;
    pthread_mutex_lock(&window_lock);
    if (w != NULL && w == window) {
        if (--window_refs > 0) destroy = false;
        else window = NULL;
    }
    pthread_mutex_unlock(&window_lock);
    if (destroy) SHADOWHOOK_CALL_PREV(pl_sdl_destroy_window, destroy_window_t, w);
    SHADOWHOOK_POP_STACK();
}

/* SDL shows message boxes through SDLActivity, which the game window is not; calling it aborts the process. */
static bool pl_sdl_show_message_box(const message_box_head *data, int *button) {
    LOGW("SDL message box not shown: %s: %s", data && data->title ? data->title : "", data && data->message ? data->message : "");
    if (button != NULL) *button = -1;
    SHADOWHOOK_POP_STACK();
    return false;
}

static bool pl_sdl_show_simple_message_box(uint32_t flags, const char *title, const char *message, void *w) {
    LOGW("SDL message box not shown: %s: %s", title ? title : "", message ? message : "");
    SHADOWHOOK_POP_STACK();
    return false;
}

/*
 * SDL loads its EGL with a plain dlopen in the app's linker namespace. Mesa's libEGL_mesa.so for Zink needs
 * libcutils and libsync, which that namespace can't reach, so the load fails; it gets one more try through the
 * bridge's escape namespace. An SDL game never runs the bridge's GL setup, so loading SDL's EGL library also does its
 * two parts SDL needs: Zink's Vulkan (Turnip when the phone has it) before Mesa starts, and the bridge's EGL table
 * after, which libglxshim's glXGetProcAddress reads. Installed on Zink only.
 */
static void *pl_sdl_load_object(const char *name) {
    const char *egl = getenv("SDL_EGL_LIBRARY");
    void *bridge = name != NULL && egl != NULL && strcmp(name, egl) == 0 ? dlopen("libpojavexec.so", RTLD_NOW | RTLD_NOLOAD) : NULL;
    if (bridge != NULL && getenv("VULKAN_PTR") == NULL) {
        load_vulkan_t load_vulkan = (load_vulkan_t) dlsym(bridge, "load_vulkan");
        if (load_vulkan != NULL) load_vulkan();
    }
    void *r = SHADOWHOOK_CALL_PREV(pl_sdl_load_object, load_object_t, name);
    if (bridge != NULL) {
        loader_dlopen_t loader = (loader_dlopen_t) dlsym(bridge, "loader_dlopen");
        bool retried = r == NULL && loader != NULL;
        if (retried) r = loader(name, NULL, RTLD_NOW | RTLD_LOCAL);
        if (r != NULL) {
            void **egl_proc = (void **) dlsym(bridge, "eglGetProcAddress_p");
            dlsym_egl_t dlsym_egl = (dlsym_egl_t) dlsym(bridge, "dlsym_EGL");
            if (egl_proc != NULL && *egl_proc == NULL && dlsym_egl != NULL && !dlsym_egl()) LOGW("The bridge's EGL table did not load");
        }
        dlclose(bridge);
        LOGI("SDL_LoadObject %s%s -> %p, VULKAN_PTR=%s", name, retried ? " through the bridge's namespace" : "", r,
             getenv("VULKAN_PTR") ? getenv("VULKAN_PTR") : "unset");
    }
    SHADOWHOOK_POP_STACK();
    return r;
}

/*
 * Every SDL window here is the one Android window, so every context SDL binds to a window gets the same EGL surface.
 * A surface may be current on one thread only: Forge's splash draws on its own thread with the game's context while
 * lwjgl3ify's shared context is current on the main thread, and Mesa refuses the second bind with EGL_BAD_ACCESS.
 * The first context bound to the window keeps it, and any other context SDL binds to it gets no surface, or a 1x1
 * pbuffer where the EGL lacks surfaceless contexts. Trying the window first would not do: lwjgl3ify binds its shared
 * context on the main thread just after Forge releases the game's, and it would take the window the splash thread is
 * about to bind. A put-aside context that swaps while no thread has the window takes it over, since only a context
 * that presents swaps. Installed on Zink only.
 */
#define MAX_ASIDE 8

static pthread_mutex_t egl_lock = PTHREAD_MUTEX_INITIALIZER;
static make_current_t real_make_current;
static destroy_context_t real_destroy_context;
static terminate_t real_terminate;
static swap_buffers_t real_swap_buffers;
static query_string_t query_string;
static query_context_t query_context;
static choose_config_t choose_config;
static create_pbuffer_t create_pbuffer;
static destroy_surface_t destroy_surface;
static EGLContext window_context = EGL_NO_CONTEXT;
static bool window_held;
static int surfaceless = -1;
static struct { EGLContext context; EGLSurface pbuffer; } aside[MAX_ASIDE];
static EGLContext noted[MAX_ASIDE];
static __thread bool holds_window;
static __thread EGLContext aside_current;

/* Call with egl_lock held. */
static EGLSurface aside_slot(EGLContext ctx, int *free_slot) {
    *free_slot = -1;
    for (int i = 0; i < MAX_ASIDE; i++) {
        if (aside[i].context == ctx) return aside[i].pbuffer;
        if (aside[i].context == EGL_NO_CONTEXT && *free_slot < 0) *free_slot = i;
    }
    return EGL_NO_SURFACE;
}

/* Call with egl_lock held. True the first time a context is put aside. */
static bool note_aside(EGLContext ctx) {
    int free_slot = -1;
    for (int i = 0; i < MAX_ASIDE; i++) {
        if (noted[i] == ctx) return false;
        if (noted[i] == EGL_NO_CONTEXT && free_slot < 0) free_slot = i;
    }
    if (free_slot >= 0) noted[free_slot] = ctx;
    return true;
}

/* Records what this thread now has current after a successful bind. */
static void bound(bool window, EGLContext put_aside) {
    pthread_mutex_lock(&egl_lock);
    if (holds_window && !window) window_held = false;
    if (window) window_held = true;
    pthread_mutex_unlock(&egl_lock);
    holds_window = window;
    aside_current = put_aside;
}

static EGLSurface aside_pbuffer(EGLDisplay dpy, EGLContext ctx) {
    int free_slot;
    pthread_mutex_lock(&egl_lock);
    EGLSurface found = aside_slot(ctx, &free_slot);
    pthread_mutex_unlock(&egl_lock);
    if (found != EGL_NO_SURFACE || free_slot < 0 || query_context == NULL || choose_config == NULL || create_pbuffer == NULL || destroy_surface == NULL)
        return found;
    EGLint id = 0, count = 0;
    EGLConfig config;
    const EGLint size[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    if (!query_context(dpy, ctx, EGL_CONFIG_ID, &id)) return EGL_NO_SURFACE;
    const EGLint by_id[] = {EGL_CONFIG_ID, id, EGL_NONE};
    if (!choose_config(dpy, by_id, &config, 1, &count) || count < 1) return EGL_NO_SURFACE;
    EGLSurface made = create_pbuffer(dpy, config, size);
    if (made == EGL_NO_SURFACE) return made;
    pthread_mutex_lock(&egl_lock);
    found = aside_slot(ctx, &free_slot);
    if (found == EGL_NO_SURFACE && free_slot >= 0) {
        aside[free_slot].context = ctx;
        aside[free_slot].pbuffer = made;
        found = made;
    }
    pthread_mutex_unlock(&egl_lock);
    if (found != made) destroy_surface(dpy, made);
    return found;
}

/* SDL itself never binds without a surface, since the emulator's EGL crashes on it; only an EGL that says it can. */
static bool has_surfaceless(EGLDisplay dpy) {
    pthread_mutex_lock(&egl_lock);
    if (surfaceless < 0) {
        const char *ext = query_string == NULL ? NULL : query_string(dpy, EGL_EXTENSIONS);
        surfaceless = ext != NULL && strstr(ext, "EGL_KHR_surfaceless_context") != NULL;
    }
    bool r = surfaceless == 1;
    pthread_mutex_unlock(&egl_lock);
    return r;
}

static EGLBoolean pl_egl_make_current(EGLDisplay dpy, EGLSurface draw, EGLSurface read, EGLContext ctx) {
    if (ctx == EGL_NO_CONTEXT || draw == EGL_NO_SURFACE) {
        EGLBoolean r = real_make_current(dpy, draw, read, ctx);
        if (r) bound(false, EGL_NO_CONTEXT);
        return r;
    }
    pthread_mutex_lock(&egl_lock);
    if (window_context == EGL_NO_CONTEXT) window_context = ctx;
    bool put_aside = ctx != window_context;
    pthread_mutex_unlock(&egl_lock);
    if (!put_aside) {
        EGLBoolean r = real_make_current(dpy, draw, read, ctx);
        if (r) bound(true, EGL_NO_CONTEXT);
        return r;
    }
    pthread_mutex_lock(&egl_lock);
    bool first = note_aside(ctx);
    pthread_mutex_unlock(&egl_lock);
    if (has_surfaceless(dpy) && real_make_current(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, ctx)) {
        if (first) LOGI("EGL context %p bound with no surface beside the window's %p", ctx, window_context);
        bound(false, ctx);
        return EGL_TRUE;
    }
    EGLSurface pbuffer = aside_pbuffer(dpy, ctx);
    if (first) LOGI("EGL context %p bound to a pbuffer %p beside the window's %p", ctx, pbuffer, window_context);
    if (pbuffer == EGL_NO_SURFACE || !real_make_current(dpy, pbuffer, pbuffer, ctx)) return EGL_FALSE;
    bound(false, ctx);
    return EGL_TRUE;
}

static EGLBoolean pl_egl_swap_buffers(EGLDisplay dpy, EGLSurface surface) {
    EGLContext ctx = aside_current;
    if (ctx != EGL_NO_CONTEXT && !holds_window) {
        pthread_mutex_lock(&egl_lock);
        bool take = !window_held;
        if (take) window_held = true;
        pthread_mutex_unlock(&egl_lock);
        if (take && real_make_current(dpy, surface, surface, ctx)) {
            pthread_mutex_lock(&egl_lock);
            EGLContext previous = window_context;
            window_context = ctx;
            pthread_mutex_unlock(&egl_lock);
            holds_window = true;
            aside_current = EGL_NO_CONTEXT;
            LOGI("EGL context %p swapped while the window was free; it takes the window from %p", ctx, previous);
        } else if (take) {
            pthread_mutex_lock(&egl_lock);
            window_held = false;
            pthread_mutex_unlock(&egl_lock);
        }
    }
    return real_swap_buffers(dpy, surface);
}

static EGLBoolean pl_egl_destroy_context(EGLDisplay dpy, EGLContext ctx) {
    EGLSurface pbuffer = EGL_NO_SURFACE;
    pthread_mutex_lock(&egl_lock);
    if (ctx == window_context) window_context = EGL_NO_CONTEXT;
    for (int i = 0; i < MAX_ASIDE; i++) {
        if (aside[i].context == ctx) {
            pbuffer = aside[i].pbuffer;
            aside[i].context = EGL_NO_CONTEXT;
            aside[i].pbuffer = EGL_NO_SURFACE;
        }
        if (noted[i] == ctx) noted[i] = EGL_NO_CONTEXT;
    }
    pthread_mutex_unlock(&egl_lock);
    EGLBoolean r = real_destroy_context(dpy, ctx);
    if (pbuffer != EGL_NO_SURFACE && destroy_surface != NULL) destroy_surface(dpy, pbuffer);
    return r;
}

/* SDL unloads EGL after its last window with eglTerminate, which frees every context and pbuffer without eglDestroyContext. */
static EGLBoolean pl_egl_terminate(EGLDisplay dpy) {
    pthread_mutex_lock(&egl_lock);
    window_context = EGL_NO_CONTEXT;
    window_held = false;
    surfaceless = -1;
    memset(aside, 0, sizeof(aside));
    memset(noted, 0, sizeof(noted));
    pthread_mutex_unlock(&egl_lock);
    holds_window = false;
    aside_current = EGL_NO_CONTEXT;
    return real_terminate(dpy);
}

/* SDL looks up each EGL function through SDL_LoadFunction; four of them come back wrapped. */
static void *pl_sdl_load_function(void *handle, const char *name) {
    void *r = SHADOWHOOK_CALL_PREV(pl_sdl_load_function, load_function_t, handle, name);
    if (r != NULL && name != NULL && strcmp(name, "eglMakeCurrent") == 0) {
        query_string = (query_string_t) dlsym(handle, "eglQueryString");
        query_context = (query_context_t) dlsym(handle, "eglQueryContext");
        choose_config = (choose_config_t) dlsym(handle, "eglChooseConfig");
        create_pbuffer = (create_pbuffer_t) dlsym(handle, "eglCreatePbufferSurface");
        destroy_surface = (destroy_surface_t) dlsym(handle, "eglDestroySurface");
        real_make_current = (make_current_t) r;
        r = (void *) pl_egl_make_current;
    } else if (r != NULL && name != NULL && strcmp(name, "eglSwapBuffers") == 0) {
        real_swap_buffers = (swap_buffers_t) r;
        r = (void *) pl_egl_swap_buffers;
    } else if (r != NULL && name != NULL && strcmp(name, "eglDestroyContext") == 0) {
        real_destroy_context = (destroy_context_t) r;
        r = (void *) pl_egl_destroy_context;
    } else if (r != NULL && name != NULL && strcmp(name, "eglTerminate") == 0) {
        real_terminate = (terminate_t) r;
        r = (void *) pl_egl_terminate;
    }
    SHADOWHOOK_POP_STACK();
    return r;
}

/*
 * SDL for Android defaults to an OpenGL ES 2 context, which MobileGlues and Krypton expect since they translate GL
 * to ES. Zink is desktop OpenGL; a game that names no profile, as lwjgl3ify does for 1.7.10, would get ES 2 from Mesa.
 * Its defaults become desktop OpenGL 2.1, as on a desktop SDL, and a game that names a profile still gets that.
 */
static set_attribute_t set_attribute;

static void pl_sdl_gl_reset_attributes(void) {
    SHADOWHOOK_CALL_PREV(pl_sdl_gl_reset_attributes, reset_attributes_t);
    if (set_attribute != NULL) {
        set_attribute(SDL_GL_CONTEXT_PROFILE_MASK, 0);
        set_attribute(SDL_GL_CONTEXT_MAJOR_VERSION, 2);
        set_attribute(SDL_GL_CONTEXT_MINOR_VERSION, 1);
    }
    SHADOWHOOK_POP_STACK();
}

typedef bool (*sdl_event_filter_t)(void *, void *);
typedef void (*set_event_filter_t)(sdl_event_filter_t, void *);
typedef void (*flush_event_t)(uint32_t);
typedef void (*flush_events_t)(uint32_t, uint32_t);

/*
 * Mods that attach to the shared libSDL3.so (such as Controlify) can install an SDL event filter or flush events,
 * which drops the launcher's injected mouse, keyboard, and window events. Keep UI events always passing through.
 */
static pthread_mutex_t event_filter_lock = PTHREAD_MUTEX_INITIALIZER;
static sdl_event_filter_t mod_event_filter;
static void *mod_event_filter_userdata;
static bool logged_flush_block;

static bool is_ui_event(uint32_t type) {
    return type >= PL_SDL_UI_EVENT_MIN && type <= PL_SDL_UI_EVENT_MAX;
}

static bool pl_sdl_event_filter(void *userdata, void *event) {
    (void) userdata;
    if (event != NULL && is_ui_event(*(const uint32_t *) event)) return true;
    pthread_mutex_lock(&event_filter_lock);
    sdl_event_filter_t fn = mod_event_filter;
    void *ud = mod_event_filter_userdata;
    pthread_mutex_unlock(&event_filter_lock);
    return fn == NULL ? true : fn(ud, event);
}

static void pl_sdl_set_event_filter(sdl_event_filter_t filter, void *userdata) {
    pthread_mutex_lock(&event_filter_lock);
    mod_event_filter = filter;
    mod_event_filter_userdata = userdata;
    pthread_mutex_unlock(&event_filter_lock);
    if (filter == NULL) {
        SHADOWHOOK_CALL_PREV(pl_sdl_set_event_filter, set_event_filter_t, NULL, NULL);
    } else {
        SHADOWHOOK_CALL_PREV(pl_sdl_set_event_filter, set_event_filter_t, pl_sdl_event_filter, NULL);
    }
    SHADOWHOOK_POP_STACK();
}

static void pl_sdl_flush_event(uint32_t type) {
    if (is_ui_event(type)) {
        if (!logged_flush_block) {
            logged_flush_block = true;
            LOGW("Blocked SDL_FlushEvent for UI event 0x%x", type);
        }
        SHADOWHOOK_POP_STACK();
        return;
    }
    SHADOWHOOK_CALL_PREV(pl_sdl_flush_event, flush_event_t, type);
    SHADOWHOOK_POP_STACK();
}

static void pl_sdl_flush_events(uint32_t min_type, uint32_t max_type) {
    if (max_type < PL_SDL_UI_EVENT_MIN || min_type > PL_SDL_UI_EVENT_MAX) {
        SHADOWHOOK_CALL_PREV(pl_sdl_flush_events, flush_events_t, min_type, max_type);
        SHADOWHOOK_POP_STACK();
        return;
    }
    if (!logged_flush_block) {
        logged_flush_block = true;
        LOGW("Preserved UI events during SDL_FlushEvents(0x%x..0x%x)", min_type, max_type);
    }
    if (min_type < PL_SDL_UI_EVENT_MIN) {
        SHADOWHOOK_CALL_PREV(pl_sdl_flush_events, flush_events_t, min_type, PL_SDL_UI_EVENT_MIN - 1u);
    }
    if (max_type > PL_SDL_UI_EVENT_MAX) {
        SHADOWHOOK_CALL_PREV(pl_sdl_flush_events, flush_events_t, PL_SDL_UI_EVENT_MAX + 1u, max_type);
    }
    SHADOWHOOK_POP_STACK();
}

static jint hook_sdl(void) {
    jint flags = 0;
    void *sdl = dlopen("libSDL3.so", RTLD_NOW | RTLD_NOLOAD);
    if (sdl != NULL) {
        show_window = (show_window_t) dlsym(sdl, "SDL_ShowWindow");
        get_boolean_property = (get_boolean_property_t) dlsym(sdl, "SDL_GetBooleanProperty");
        get_number_property = (get_number_property_t) dlsym(sdl, "SDL_GetNumberProperty");
        get_string_property = (get_string_property_t) dlsym(sdl, "SDL_GetStringProperty");
        set_attribute = (set_attribute_t) dlsym(sdl, "SDL_GL_SetAttribute");
        dlclose(sdl);
    }
    /*
     * All or none: a create hook without the destroy hook would hand out a window SDL has already freed. Destroy goes
     * first, so no window is shared before it is counted.
     */
    void *destroy = shadowhook_hook_sym_name("libSDL3.so", "SDL_DestroyWindow", (void *) pl_sdl_destroy_window, NULL);
    void *with_properties = destroy == NULL ? NULL :
        shadowhook_hook_sym_name("libSDL3.so", "SDL_CreateWindowWithProperties", (void *) pl_sdl_create_window_with_properties, NULL);
    void *create = with_properties == NULL ? NULL :
        shadowhook_hook_sym_name("libSDL3.so", "SDL_CreateWindow", (void *) pl_sdl_create_window, NULL);
    if (create != NULL) {
        flags |= PL_SDL_WINDOWS;
    } else {
        LOGW("SDL window hooks not installed: %s", shadowhook_to_errmsg(shadowhook_get_errno()));
        if (with_properties != NULL) shadowhook_unhook(with_properties);
        if (destroy != NULL) shadowhook_unhook(destroy);
    }
    if (shadowhook_hook_sym_name("libSDL3.so", "SDL_ShowMessageBox", (void *) pl_sdl_show_message_box, NULL) != NULL &&
        shadowhook_hook_sym_name("libSDL3.so", "SDL_ShowSimpleMessageBox", (void *) pl_sdl_show_simple_message_box, NULL) != NULL)
        flags |= PL_SDL_MESSAGE_BOX;
    if (shadowhook_hook_sym_name("libSDL3.so", "SDL_SetEventFilter", (void *) pl_sdl_set_event_filter, NULL) != NULL &&
        shadowhook_hook_sym_name("libSDL3.so", "SDL_FlushEvent", (void *) pl_sdl_flush_event, NULL) != NULL &&
        shadowhook_hook_sym_name("libSDL3.so", "SDL_FlushEvents", (void *) pl_sdl_flush_events, NULL) != NULL)
        flags |= PL_SDL_INPUT_GUARD;
    const char *renderer = getenv("AMETHYST_RENDERER");
    if (renderer != NULL && strstr(renderer, "zink") != NULL) {
        if (shadowhook_hook_sym_name("libSDL3.so", "SDL_LoadObject", (void *) pl_sdl_load_object, NULL) != NULL)
            flags |= PL_SDL_LOAD_OBJECT;
        if (shadowhook_hook_sym_name("libSDL3.so", "SDL_LoadFunction", (void *) pl_sdl_load_function, NULL) != NULL)
            flags |= PL_SDL_EGL_CONTEXTS;
        if (shadowhook_hook_sym_name("libSDL3.so", "SDL_GL_ResetAttributes", (void *) pl_sdl_gl_reset_attributes, NULL) != NULL)
            flags |= PL_SDL_DESKTOP_GL;
    }
    LOGI("SDL hooks installed, flags=0x%x", flags);
    return flags;
}

static pthread_once_t hook_once = PTHREAD_ONCE_INIT;
static jint hook_flags;

static void hook_sdl_once(void) { hook_flags = hook_sdl(); }

JNIEXPORT __attribute__((visibility("default"))) jint
Java_com_phonelauncher_engine_frames_PlHookNative_nativeHookSdl(JNIEnv *env, jclass cls) {
    pthread_once(&hook_once, hook_sdl_once);
    return hook_flags;
}
