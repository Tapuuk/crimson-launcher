#pragma once

#include <stdbool.h>
#include <stdint.h>

/* SDL3 UI event ranges: window (0x200..0x2FF), keyboard/text (0x300..0x3FF), mouse (0x400..0x4FF). */
#define PL_SDL_UI_EVENT_MIN 0x200u
#define PL_SDL_UI_EVENT_MAX 0x4FFu

typedef bool (*pl_sdl_event_filter_fn)(void *userdata, void *event);

static inline bool pl_sdl_is_ui_event(uint32_t type) {
    return type >= PL_SDL_UI_EVENT_MIN && type <= PL_SDL_UI_EVENT_MAX;
}

bool pl_sdl_filter_dispatch(void *userdata, void *event);
void pl_sdl_filter_prepare_set(
    pl_sdl_event_filter_fn filter,
    void *userdata,
    pl_sdl_event_filter_fn *out_sdl_filter
);
bool pl_sdl_filter_resolve_get(
    bool has_sdl_filter,
    pl_sdl_event_filter_fn sdl_fn,
    void *sdl_ud,
    pl_sdl_event_filter_fn *out_filter,
    void **out_userdata
);
