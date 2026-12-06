#pragma once

#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>

/* Layout is mirrored by com.phonelauncher.engine.frames.FrameRingLayout; change both together. */
#define PL_RING_MAGIC 0x524C5050u
#define PL_RING_VERSION 1u
#define PL_RING_HEADER_BYTES 256u

#define PL_SOURCE_NONE 0
#define PL_SOURCE_GL_SWAP 1
#define PL_SOURCE_VK_PRESENT 2
#define PL_SOURCE_SURFACE 3

typedef struct {
    uint32_t magic;
    uint32_t version;
    uint32_t capacity;
    uint32_t reserved0;
    uint8_t pad0[48];
    _Atomic uint64_t write_idx;   /* offset 64 */
    uint8_t pad1[56];
    _Atomic uint64_t read_idx;    /* offset 128 */
    uint8_t pad2[56];
    _Atomic uint64_t dropped;     /* offset 192 */ /* written by the consumer */
    _Atomic int64_t first_frame_ns;   /* 200 */
    _Atomic int64_t context_ns;       /* 208 */
    _Atomic int32_t source;           /* 216 */
    _Atomic int32_t hook_flags;       /* 220 */
    _Atomic int64_t surface_first_ns; /* 224 */
    _Atomic uint64_t surface_frames;  /* 232 */
    _Atomic int64_t heap_used;        /* 240 */ /* written by the consumer from the JVM agent's samples */
    _Atomic int64_t heap_max;         /* 248 */
} pl_ring_header;

_Static_assert(sizeof(pl_ring_header) == PL_RING_HEADER_BYTES, "ring header size");

typedef struct {
    pl_ring_header *hdr;
    int64_t *entries;
    size_t map_bytes;
} pl_ring;

bool pl_ring_map(pl_ring *ring, const char *path, bool init, uint32_t capacity);
void pl_ring_unmap(pl_ring *ring);
/* Never blocks; overwrites the oldest entry when the consumer is a full ring behind. */
void pl_ring_offer(pl_ring *ring, int64_t ts);
/* Single consumer. Skips entries the producer overwrote, or may have overwritten while they were copied, and adds them to dropped. */
uint32_t pl_ring_drain(pl_ring *ring, int64_t *out, uint32_t max);
/* The newest entries, oldest first, without consuming them; safe beside the consumer and the producer. */
uint32_t pl_ring_peek(pl_ring *ring, int64_t *out, uint32_t max);
int64_t pl_now_ns(void);
