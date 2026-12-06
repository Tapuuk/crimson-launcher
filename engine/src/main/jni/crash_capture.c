#include "plhook.h"

#include <dlfcn.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/ucontext.h>
#include <unistd.h>

static char crash_path[512];
static struct sigaction prev_handler[NSIG];
static volatile sig_atomic_t have_prev[NSIG];
static int crash_written = 0;

static const int crash_signals[] = {SIGABRT, SIGSEGV, SIGBUS, SIGILL, SIGFPE};

bool pl_crash_capture_init(const char *path) {
    size_t n = strlen(path);
    if (n >= sizeof(crash_path)) n = sizeof(crash_path) - 1;
    memcpy(crash_path, path, n);
    crash_path[n] = 0;
    return crash_path[0] != 0;
}

size_t pl_fmt_dec(char *out, long v) {
    char tmp[24];
    size_t n = 0, len = 0;
    unsigned long u = v < 0 ? 0UL - (unsigned long) v : (unsigned long) v;
    do { tmp[n++] = (char) ('0' + u % 10); u /= 10; } while (u != 0);
    if (v < 0) out[len++] = '-';
    while (n > 0) out[len++] = tmp[--n];
    return len;
}

static size_t fmt_hex(char *out, uintptr_t v, int min_digits) {
    char tmp[2 * sizeof(uintptr_t)];
    int n = 0;
    do { tmp[n++] = "0123456789abcdef"[v & 0xf]; v >>= 4; } while (v != 0);
    while (n < min_digits) tmp[n++] = '0';
    size_t len = 0;
    while (n > 0) out[len++] = tmp[--n];
    return len;
}

static size_t put_str(char *out, size_t at, size_t cap, const char *s) {
    while (*s != 0 && at < cap) out[at++] = *s++;
    return at;
}

static const char *signal_name(int sig) {
    switch (sig) {
        case SIGABRT: return "SIGABRT";
        case SIGSEGV: return "SIGSEGV";
        case SIGBUS: return "SIGBUS";
        case SIGILL: return "SIGILL";
        case SIGFPE: return "SIGFPE";
        default: return "?";
    }
}

static uintptr_t fault_pc(void *uc) {
    if (uc == NULL) return 0;
    const ucontext_t *ctx = uc;
#if defined(__aarch64__)
    return (uintptr_t) ctx->uc_mcontext.pc;
#elif defined(__arm__)
    return (uintptr_t) ctx->uc_mcontext.arm_pc;
#elif defined(__x86_64__)
    return (uintptr_t) ctx->uc_mcontext.gregs[REG_RIP];
#elif defined(__i386__)
    return (uintptr_t) ctx->uc_mcontext.gregs[REG_EIP];
#else
    return 0;
#endif
}

static bool parse_hex(const char **p, uintptr_t *out) {
    uintptr_t v = 0;
    const char *s = *p;
    for (;; s++) {
        char c = *s;
        int d = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;
        if (d < 0) break;
        v = (v << 4) | (uintptr_t) d;
    }
    if (s == *p) return false;
    *p = s;
    *out = v;
    return true;
}

/* One /proc/self/maps line: its address range, file offset and file path (empty for anonymous memory). */
static bool parse_maps_line(const char *line, uintptr_t *start, uintptr_t *end, uintptr_t *off, const char **path) {
    const char *p = line;
    if (!parse_hex(&p, start) || *p++ != '-' || !parse_hex(&p, end)) return false;
    while (*p == ' ') p++;
    while (*p != 0 && *p != ' ') p++;
    while (*p == ' ') p++;
    if (!parse_hex(&p, off)) return false;
    for (int field = 0; field < 2; field++) {
        while (*p == ' ') p++;
        while (*p != 0 && *p != ' ') p++;
    }
    while (*p == ' ') p++;
    *path = p;
    return true;
}

static size_t copy_str(char *dst, size_t cap, const char *src) {
    size_t n = 0;
    while (src[n] != 0 && n < cap - 1) { dst[n] = src[n]; n++; }
    dst[n] = 0;
    return n;
}

/* dladdr takes the linker's lock, so the library holding [pc] is looked up in /proc/self/maps with plain reads.
 * [rel] is pc's offset from the library's first mapping, the load base dladdr would have given. */
static bool find_mapping(uintptr_t pc, uintptr_t *rel, char *path, size_t cap) {
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[512], line[320];
    uintptr_t base = 0;
    size_t len = 0;
    bool found = false, overflow = false;
    path[0] = 0;
    ssize_t got;
    while (!found && (got = read(fd, buf, sizeof(buf))) > 0) {
        for (ssize_t i = 0; i < got && !found; i++) {
            if (buf[i] != '\n') {
                if (len < sizeof(line) - 1) line[len++] = buf[i]; else overflow = true;
                continue;
            }
            line[len] = 0;
            len = 0;
            uintptr_t start, end, off;
            const char *name;
            if (overflow || !parse_maps_line(line, &start, &end, &off, &name)) {
                overflow = false;
                continue;
            }
            if (off == 0 && name[0] != 0) {
                base = start;
                copy_str(path, cap, name);
            }
            if (pc < start || pc >= end) continue;
            if (name[0] != 0 && strcmp(name, path) == 0) {
                *rel = pc - base;
            } else {
                *rel = pc - start + off;
                copy_str(path, cap, name);
            }
            found = true;
        }
    }
    close(fd);
    return found;
}

/* Only open, read, write, fsync, close and prctl, with the text built on the stack, so a crash on a thread that holds
 * the malloc, stdio or linker lock still gets its report and still reaches the dumper. The system tombstone has the
 * backtrace. */
static void write_crash_report(int sig, siginfo_t *info, void *uc) {
    if (crash_path[0] == 0 || __atomic_exchange_n(&crash_written, 1, __ATOMIC_ACQ_REL)) return;
    int fd = open(crash_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char line[256];
    size_t cap = sizeof(line), n = 0;
    char thread[17] = {0};
    prctl(PR_GET_NAME, thread, 0, 0, 0);
    n = put_str(line, n, cap, "signal ");
    n += pl_fmt_dec(line + n, sig);
    n = put_str(line, n, cap, " (");
    n = put_str(line, n, cap, signal_name(sig));
    n = put_str(line, n, cap, "), code ");
    n += pl_fmt_dec(line + n, info != NULL ? info->si_code : 0);
    n = put_str(line, n, cap, ", fault addr 0x");
    n += fmt_hex(line + n, info != NULL ? (uintptr_t) info->si_addr : 0, 1);
    n = put_str(line, n, cap, "\npid ");
    n += pl_fmt_dec(line + n, getpid());
    n = put_str(line, n, cap, ", tid ");
    n += pl_fmt_dec(line + n, gettid());
    n = put_str(line, n, cap, ", thread \"");
    n = put_str(line, n, cap, thread);
    n = put_str(line, n, cap, "\"\n");
    write(fd, line, n);
    fsync(fd);

    uintptr_t pc = fault_pc(uc), rel;
    char lib[200];
    if (pc != 0 && find_mapping(pc, &rel, lib, sizeof(lib)) && lib[0] != 0) {
        n = put_str(line, 0, cap, "\nfaulting frame:\n  #00 pc ");
        n += fmt_hex(line + n, rel, 16);
        n = put_str(line, n, cap, "  ");
        n = put_str(line, n, cap - 1, lib);
        line[n++] = '\n';
        write(fd, line, n);
        fsync(fd);
    }
    close(fd);
}

/* Straight to the kernel: libplhook's own sigaction calls go through the bytehook sigaction hook, which must not run
 * inside a crash. SIG_DFL with no flags and an empty mask is all zeros in every ABI's kernel sigaction. */
static void reset_to_default(int sig) {
    struct {
        void *handler;
        unsigned long flags;
        void *restorer;
        uint64_t mask;
    } dfl = {0};
    syscall(__NR_rt_sigaction, sig, &dfl, NULL, sizeof(dfl.mask));
}

static void crash_handler(int sig, siginfo_t *info, void *uc) {
    pl_write_exit_once(0, sig);
    write_crash_report(sig, info, uc);
    if (sig > 0 && sig < NSIG && have_prev[sig]) {
        struct sigaction *prev = &prev_handler[sig];
        if (prev->sa_flags & SA_SIGINFO) {
            if (prev->sa_sigaction != NULL) {
                prev->sa_sigaction(sig, info, uc);
                return;
            }
        } else if (prev->sa_handler != SIG_DFL && prev->sa_handler != SIG_IGN) {
            prev->sa_handler(sig);
            return;
        }
    }
    reset_to_default(sig);
    raise(sig);
}

static bool is_mine(const struct sigaction *act) {
    return (act->sa_flags & SA_SIGINFO) && act->sa_sigaction == crash_handler;
}

/* Ours runs in place of [chained], so it takes on the flags that change how the kernel delivers to it. */
static void fill_mine(struct sigaction *mine, const struct sigaction *chained) {
    memset(mine, 0, sizeof(*mine));
    mine->sa_sigaction = crash_handler;
    mine->sa_mask = chained->sa_mask;
    mine->sa_flags = SA_SIGINFO | SA_ONSTACK | (chained->sa_flags & (SA_RESTART | SA_RESETHAND | SA_NODEFER));
}

static bool in_jvm(const struct sigaction *act) {
    void *fn = (act->sa_flags & SA_SIGINFO) ? (void *) act->sa_sigaction : (void *) act->sa_handler;
    Dl_info dl;
    return fn != NULL && dladdr(fn, &dl) != 0 && dl.dli_fname != NULL && strstr(dl.dli_fname, "libjvm.so") != NULL;
}

/* Puts the crash handler on SIGABRT, SIGSEGV, SIGBUS, SIGILL and SIGFPE, chaining to whatever was there (the
 * platform's crash dumper), so the dumper still runs after native-crash.txt and the exit file are written. The JVM
 * later replaces all but SIGABRT with its own and keeps ours as the chained handler. A fault it does not recognise
 * goes to that chained handler before its fatal-error path, so without ours on SIGSEGV a crash went straight to the
 * dumper and left no record; below API 30 nothing else tells the launcher it was a crash.
 * The JVM's handler has to stay in front: it turns faults into NullPointerExceptions, StackOverflowErrors and
 * safepoints. Ours never goes in front of it, so after the JVM is up only SIGABRT is taken. */
int pl_crash_install_handlers(void) {
    int installed = 0;
    for (size_t i = 0; i < sizeof(crash_signals) / sizeof(crash_signals[0]); i++) {
        int sig = crash_signals[i];
        struct sigaction old;
        if (sigaction(sig, NULL, &old) != 0) continue;
        if (sig != SIGABRT && in_jvm(&old)) continue;
        if (is_mine(&old)) {
            installed++;
            continue;
        }
        prev_handler[sig] = old;
        have_prev[sig] = 1;
        struct sigaction mine;
        fill_mine(&mine, &old);
        mine.sa_flags |= SA_RESTART;
        if (sigaction(sig, &mine, NULL) == 0) installed++;
    }
    return installed;
}

/* Someone installing their own SIGABRT handler later (the engine's abort trap) gets chained behind ours. Callers are
 * told the handler ours stands in for was the previous one, so putting it back later restores the real one. */
int pl_crash_sigaction_hook(int sig, const struct sigaction *act, struct sigaction *old) {
    struct sigaction saved = prev_handler[sig];
    sig_atomic_t had = have_prev[sig];
    struct sigaction before;
    int r;
    if (act == NULL || is_mine(act)) {
        r = pl_sigaction_call_prev(sig, act, &before);
    } else if (act->sa_handler == SIG_DFL || act->sa_handler == SIG_IGN) {
        r = pl_sigaction_call_prev(sig, act, &before);
        if (r == 0) have_prev[sig] = 0;
    } else {
        struct sigaction mine;
        fill_mine(&mine, act);
        prev_handler[sig] = *act;
        have_prev[sig] = 1;
        r = pl_sigaction_call_prev(sig, &mine, &before);
        if (r != 0) {
            prev_handler[sig] = saved;
            have_prev[sig] = had;
        }
    }
    if (r == 0 && old != NULL) {
        if (!is_mine(&before)) {
            *old = before;
        } else if (had) {
            *old = saved;
        } else {
            memset(old, 0, sizeof(*old));
            old->sa_handler = SIG_DFL;
        }
    }
    return r;
}
