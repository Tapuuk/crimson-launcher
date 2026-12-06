#include "plhook.h"

#include <jni.h>
#include <signal.h>
#include <stdbool.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

/* Test-only, loaded by CrashHandlerTest. It carries its own copy of the engine's crash_capture.c, with the two
 * PLHook functions it calls stubbed out, and runs each check in a forked child so the handlers never touch the
 * test process. A result is the child's fatal signal, 1000 plus its exit status, or -1 when it hung. */

void pl_write_exit_once(int exit_code, int sig) {
    (void) exit_code;
    (void) sig;
}

int pl_sigaction_call_prev(int sig, const struct sigaction *act, struct sigaction *old) {
    return sigaction(sig, act, old);
}

static int wait_child(pid_t pid) {
    for (int i = 0; i < 600; i++) {
        int status;
        if (waitpid(pid, &status, WNOHANG) == pid) return WIFSIGNALED(status) ? WTERMSIG(status) : 1000 + WEXITSTATUS(status);
        usleep(50000);
    }
    kill(pid, SIGKILL);
    waitpid(pid, NULL, 0);
    return -1;
}

__attribute__((noinline)) static void fault_at_0x10(void) {
    *(volatile int *) 0x10 = 1;
}

JNIEXPORT jint JNICALL Java_com_phonelauncher_app_CrashHandlerProbe_crashInChild(JNIEnv *env, jclass cls, jstring jpath) {
    char path[512];
    const char *utf = (*env)->GetStringUTFChars(env, jpath, NULL);
    strncpy(path, utf, sizeof(path) - 1);
    path[sizeof(path) - 1] = 0;
    (*env)->ReleaseStringUTFChars(env, jpath, utf);
    pid_t pid = fork();
    if (pid == 0) {
        struct sigaction dfl;
        memset(&dfl, 0, sizeof(dfl));
        dfl.sa_handler = SIG_DFL;
        sigaction(SIGSEGV, &dfl, NULL);
        pl_crash_capture_init(path);
        pl_crash_install_handlers();
        fault_at_0x10();
        _exit(3);
    }
    return pid < 0 ? -2 : wait_child(pid);
}

static volatile sig_atomic_t a_calls;
static void handler_a(int sig, siginfo_t *info, void *uc) { a_calls++; }
static void handler_b(int sig, siginfo_t *info, void *uc) {}

static bool runs(const struct sigaction *act, void *fn) {
    return (act->sa_flags & SA_SIGINFO) && (void *) act->sa_sigaction == fn;
}

/* Exit status bits, each a failed check: 1 ours is not in front of A, 2 ours lacks A's SA_RESETHAND and SA_NODEFER,
 * 4 installing B handed back something other than A, 8 ours is not in front of B, 16 ours did not take B's flags,
 * 32 a query did not see B, 64 putting A back handed back something other than B, 128 a SIGABRT did not run A once
 * and leave the default action, as SA_RESETHAND asks. */
JNIEXPORT jint JNICALL Java_com_phonelauncher_app_CrashHandlerProbe_abortHandOffInChild(JNIEnv *env, jclass cls) {
    pid_t pid = fork();
    if (pid == 0) {
        int bad = 0;
        struct sigaction a, b, now, old;
        memset(&a, 0, sizeof(a));
        a.sa_sigaction = handler_a;
        a.sa_flags = SA_SIGINFO | SA_RESETHAND | SA_NODEFER;
        sigemptyset(&a.sa_mask);
        sigaction(SIGABRT, &a, NULL);
        pl_crash_install_handlers();
        sigaction(SIGABRT, NULL, &now);
        if (runs(&now, handler_a) || !(now.sa_flags & SA_SIGINFO)) bad |= 1;
        if ((now.sa_flags & (SA_RESETHAND | SA_NODEFER)) != (SA_RESETHAND | SA_NODEFER)) bad |= 2;

        b = a;
        b.sa_sigaction = handler_b;
        b.sa_flags = SA_SIGINFO | SA_RESTART;
        if (pl_crash_sigaction_hook(SIGABRT, &b, &old) != 0 || !runs(&old, handler_a)) bad |= 4;
        sigaction(SIGABRT, NULL, &now);
        if (runs(&now, handler_b) || !(now.sa_flags & SA_SIGINFO)) bad |= 8;
        if ((now.sa_flags & (SA_RESETHAND | SA_NODEFER)) != 0 || !(now.sa_flags & SA_RESTART)) bad |= 16;
        if (pl_crash_sigaction_hook(SIGABRT, NULL, &old) != 0 || !runs(&old, handler_b)) bad |= 32;

        if (pl_crash_sigaction_hook(SIGABRT, &a, &old) != 0 || !runs(&old, handler_b)) bad |= 64;
        raise(SIGABRT);
        sigaction(SIGABRT, NULL, &now);
        if (a_calls != 1 || now.sa_handler != SIG_DFL) bad |= 128;
        _exit(bad);
    }
    return pid < 0 ? -2 : wait_child(pid);
}

static void handler_front(int sig, siginfo_t *info, void *uc) { handler_a(sig, info, uc); }

/* The last step of the hand-off with no crash_capture.c code in it: a handler with the flags ours takes from A,
 * which calls A, then a raised SIGABRT. Bits: 1 A did not run once, 2 the default action was not left in place. */
JNIEXPORT jint JNICALL Java_com_phonelauncher_app_CrashHandlerProbe_resetHandControlInChild(JNIEnv *env, jclass cls) {
    pid_t pid = fork();
    if (pid == 0) {
        int bad = 0;
        struct sigaction front, now;
        memset(&front, 0, sizeof(front));
        front.sa_sigaction = handler_front;
        front.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESETHAND | SA_NODEFER;
        sigemptyset(&front.sa_mask);
        sigaction(SIGABRT, &front, NULL);
        raise(SIGABRT);
        sigaction(SIGABRT, NULL, &now);
        if (a_calls != 1) bad |= 1;
        if (now.sa_handler != SIG_DFL) bad |= 2;
        _exit(bad);
    }
    return pid < 0 ? -2 : wait_child(pid);
}
