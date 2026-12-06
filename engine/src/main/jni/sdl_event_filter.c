#include "sdl_event_filter.h"

#include <pthread.h>
#include <stddef.h>

static pthread_mutex_t event_filter_lock = PTHREAD_MUTEX_INITIALIZER;
static pl_sdl_event_filter_fn mod_event_filter;
static void *mod_event_filter_userdata;

bool pl_sdl_filter_dispatch(void *userdata, void *event) {
    (void) userdata;
    if (event != NULL && pl_sdl_is_ui_event(*(const uint32_t *) event)) return true;
    pthread_mutex_lock(&event_filter_lock);
    pl_sdl_event_filter_fn fn = mod_event_filter;
    void *ud = mod_event_filter_userdata;
    pthread_mutex_unlock(&event_filter_lock);
    return (fn != NULL && fn != pl_sdl_filter_dispatch) ? fn(ud, event) : true;
}

void pl_sdl_filter_prepare_set(
    pl_sdl_event_filter_fn filter,
    void *userdata,
    pl_sdl_event_filter_fn *out_sdl_filter
) {
    if (filter == pl_sdl_filter_dispatch) {
        *out_sdl_filter = pl_sdl_filter_dispatch;
        return;
    }
    pthread_mutex_lock(&event_filter_lock);
    mod_event_filter = filter;
    mod_event_filter_userdata = userdata;
    pthread_mutex_unlock(&event_filter_lock);
    *out_sdl_filter = filter == NULL ? NULL : pl_sdl_filter_dispatch;
}

bool pl_sdl_filter_resolve_get(
    bool has_sdl_filter,
    pl_sdl_event_filter_fn sdl_fn,
    void *sdl_ud,
    pl_sdl_event_filter_fn *out_filter,
    void **out_userdata
) {
    if (!has_sdl_filter) {
        if (out_filter != NULL) *out_filter = NULL;
        if (out_userdata != NULL) *out_userdata = NULL;
        return false;
    }
    if (sdl_fn == pl_sdl_filter_dispatch) {
        pthread_mutex_lock(&event_filter_lock);
        sdl_fn = mod_event_filter;
        sdl_ud = mod_event_filter_userdata;
        pthread_mutex_unlock(&event_filter_lock);
    }
    if (out_filter != NULL) *out_filter = sdl_fn;
    if (out_userdata != NULL) *out_userdata = sdl_ud;
    return sdl_fn != NULL;
}
