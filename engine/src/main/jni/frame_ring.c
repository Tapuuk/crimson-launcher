#include "frame_ring.h"

#include <fcntl.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

static atomic_flag offer_lock = ATOMIC_FLAG_INIT;

int64_t pl_now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t) ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

bool pl_ring_map(pl_ring *ring, const char *path, bool init, uint32_t capacity) {
    memset(ring, 0, sizeof(*ring));
    if (init && (capacity == 0 || (capacity & (capacity - 1)) != 0)) return false;
    int fd = open(path, init ? (O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC) : (O_RDWR | O_CLOEXEC), 0600);
    if (fd < 0) return false;
    if (!init) {
        pl_ring_header probe;
        if (pread(fd, &probe, sizeof(probe), 0) != (ssize_t) sizeof(probe) ||
            probe.magic != PL_RING_MAGIC || probe.version != PL_RING_VERSION ||
            probe.capacity == 0 || (probe.capacity & (probe.capacity - 1)) != 0) {
            close(fd);
            return false;
        }
        capacity = probe.capacity;
    }
    size_t bytes = PL_RING_HEADER_BYTES + (size_t) capacity * sizeof(int64_t);
    if (init && ftruncate(fd, (off_t) bytes) != 0) {
        close(fd);
        return false;
    }
    void *mem = mmap(NULL, bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    close(fd);
    if (mem == MAP_FAILED) return false;
    ring->hdr = (pl_ring_header *) mem;
    ring->entries = (int64_t *) ((uint8_t *) mem + PL_RING_HEADER_BYTES);
    ring->map_bytes = bytes;
    if (init) {
        memset(mem, 0, PL_RING_HEADER_BYTES);
        ring->hdr->magic = PL_RING_MAGIC;
        ring->hdr->version = PL_RING_VERSION;
        ring->hdr->capacity = capacity;
    }
    return true;
}

void pl_ring_unmap(pl_ring *ring) {
    if (ring->hdr != NULL) munmap(ring->hdr, ring->map_bytes);
    memset(ring, 0, sizeof(*ring));
}

void pl_ring_offer(pl_ring *ring, int64_t ts) {
    pl_ring_header *h = ring->hdr;
    if (h == NULL) return;
    while (atomic_flag_test_and_set_explicit(&offer_lock, memory_order_acquire)) {}
    uint64_t w = atomic_load_explicit(&h->write_idx, memory_order_relaxed);
    ring->entries[w & (h->capacity - 1)] = ts;
    atomic_store_explicit(&h->write_idx, w + 1, memory_order_release);
    atomic_flag_clear_explicit(&offer_lock, memory_order_release);
    int64_t zero = 0;
    atomic_compare_exchange_strong(&h->first_frame_ns, &zero, ts);
}

uint32_t pl_ring_drain(pl_ring *ring, int64_t *out, uint32_t max) {
    pl_ring_header *h = ring->hdr;
    if (h == NULL || max == 0) return 0;
    uint64_t cap = h->capacity;
    uint64_t r = atomic_load_explicit(&h->read_idx, memory_order_relaxed);
    uint64_t w = atomic_load_explicit(&h->write_idx, memory_order_acquire);
    uint64_t lost = 0;
    if (w - r > cap) {
        lost += w - cap - r;
        r = w - cap;
    }
    uint64_t avail = w - r;
    uint32_t n = avail < max ? (uint32_t) avail : max;
    for (uint32_t i = 0; i < n; i++) {
        out[i] = ((volatile int64_t *) ring->entries)[(r + i) & (cap - 1)];
    }
    atomic_thread_fence(memory_order_acquire);
    /* Index w2 may be mid-write, so its slot (index w2 - cap) is not trusted either. */
    uint64_t w2 = atomic_load_explicit(&h->write_idx, memory_order_acquire);
    if (w2 + 1 > cap && w2 + 1 - cap > r) {
        uint64_t bad = w2 + 1 - cap - r;
        if (bad > n) bad = n;
        if (bad > 0) {
            memmove(out, out + bad, (size_t) (n - bad) * sizeof(int64_t));
            n -= (uint32_t) bad;
            r += bad;
            lost += bad;
        }
    }
    if (lost > 0) atomic_fetch_add_explicit(&h->dropped, lost, memory_order_relaxed);
    atomic_store_explicit(&h->read_idx, r + n, memory_order_release);
    return n;
}

uint32_t pl_ring_peek(pl_ring *ring, int64_t *out, uint32_t max) {
    pl_ring_header *h = ring->hdr;
    if (h == NULL || max == 0) return 0;
    uint64_t cap = h->capacity;
    uint64_t w = atomic_load_explicit(&h->write_idx, memory_order_acquire);
    uint64_t n = w < max ? w : max;
    if (n > cap - 1) n = cap - 1;
    uint64_t start = w - n;
    for (uint64_t i = 0; i < n; i++) {
        out[i] = ((volatile int64_t *) ring->entries)[(start + i) & (cap - 1)];
    }
    atomic_thread_fence(memory_order_acquire);
    uint64_t w2 = atomic_load_explicit(&h->write_idx, memory_order_acquire);
    if (w2 + 1 > cap && w2 + 1 - cap > start) {
        uint64_t bad = w2 + 1 - cap - start;
        if (bad > n) bad = n;
        memmove(out, out + bad, (size_t) (n - bad) * sizeof(int64_t));
        n -= bad;
    }
    return (uint32_t) n;
}
