/* Host test of the SDL event filter guard: cc -Wall -Werror -pthread -I../../main/jni sdl_event_filter_test.c ../../main/jni/sdl_event_filter.c && ./a.out */
#include "sdl_event_filter.h"

#include <assert.h>
#include <stdio.h>

static pl_sdl_event_filter_fn sdl_filter;
static void *sdl_userdata;

static void fake_sdl_set_event_filter(pl_sdl_event_filter_fn filter, void *userdata) {
    pl_sdl_event_filter_fn target = NULL;
    pl_sdl_filter_prepare_set(filter, userdata, &target);
    sdl_filter = target;
    sdl_userdata = NULL;
}

static bool fake_sdl_get_event_filter(pl_sdl_event_filter_fn *filter, void **userdata) {
    return pl_sdl_filter_resolve_get(sdl_filter != NULL, sdl_filter, sdl_userdata, filter, userdata);
}

static bool fake_sdl_dispatch(uint32_t type) {
    if (sdl_filter == NULL) return true;
    return sdl_filter(sdl_userdata, &type);
}

static int first_calls;
static int second_calls;

static bool first_filter(void *userdata, void *event) {
    (void) userdata;
    first_calls++;
    uint32_t type = *(const uint32_t *) event;
    return type != 0x601u;
}

typedef struct {
    pl_sdl_event_filter_fn prev;
    void *prev_ud;
} chain_ctx;

static bool second_filter(void *userdata, void *event) {
    second_calls++;
    chain_ctx *ctx = (chain_ctx *) userdata;
    uint32_t type = *(const uint32_t *) event;
    if (type == 0x602u) return false;
    return ctx->prev != NULL ? ctx->prev(ctx->prev_ud, event) : true;
}

static void reset_state(void) {
    fake_sdl_set_event_filter(NULL, NULL);
    first_calls = 0;
    second_calls = 0;
}

int main(void) {
    reset_state();

    /* No filter set yet: get returns false and NULL outputs. */
    pl_sdl_event_filter_fn got_fn = (pl_sdl_event_filter_fn) (uintptr_t) 0x1;
    void *got_ud = (void *) (uintptr_t) 0x1;
    assert(!fake_sdl_get_event_filter(&got_fn, &got_ud));
    assert(got_fn == NULL && got_ud == NULL);

    /* A mod installs a filter; get returns that mod filter, never the internal wrapper. */
    int tag_a = 42;
    fake_sdl_set_event_filter(first_filter, &tag_a);
    assert(sdl_filter == pl_sdl_filter_dispatch);
    assert(fake_sdl_get_event_filter(&got_fn, &got_ud));
    assert(got_fn == first_filter && got_ud == &tag_a);

    /* A second mod saves the first filter via SDL_GetEventFilter and chains to it without recursion. */
    chain_ctx ctx = {got_fn, got_ud};
    fake_sdl_set_event_filter(second_filter, &ctx);
    assert(fake_sdl_get_event_filter(&got_fn, &got_ud));
    assert(got_fn == second_filter && got_ud == &ctx);

    /* UI events always pass through without touching the mod chain. */
    assert(fake_sdl_dispatch(0x300u));
    assert(first_calls == 0 && second_calls == 0);

    /* Non-UI events run through second -> first cleanly. */
    assert(fake_sdl_dispatch(0x600u));
    assert(second_calls == 1 && first_calls == 1);
    assert(!fake_sdl_dispatch(0x601u));
    assert(second_calls == 2 && first_calls == 2);
    assert(!fake_sdl_dispatch(0x602u));
    assert(second_calls == 3 && first_calls == 2);

    /* Restoring the previous filter restores first_filter. */
    fake_sdl_set_event_filter(ctx.prev, ctx.prev_ud);
    assert(fake_sdl_get_event_filter(&got_fn, &got_ud));
    assert(got_fn == first_filter && got_ud == &tag_a);

    /* Passing the wrapper pointer itself to SDL_SetEventFilter does not overwrite mod_event_filter or recurse. */
    fake_sdl_set_event_filter(pl_sdl_filter_dispatch, NULL);
    assert(fake_sdl_get_event_filter(&got_fn, &got_ud));
    assert(got_fn == first_filter && got_ud == &tag_a);
    assert(!fake_sdl_dispatch(0x601u));
    assert(first_calls == 3);

    /* A pre-hook filter installed directly in SDL is returned untouched. */
    reset_state();
    sdl_filter = first_filter;
    sdl_userdata = &tag_a;
    assert(fake_sdl_get_event_filter(&got_fn, &got_ud));
    assert(got_fn == first_filter && got_ud == &tag_a);
    assert(fake_sdl_get_event_filter(NULL, NULL));

    puts("sdl_event_filter ok");
    return 0;
}
