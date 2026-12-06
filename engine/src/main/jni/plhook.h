#pragma once

#include <signal.h>
#include <stdbool.h>
#include <stddef.h>
#include "frame_ring.h"

#define PL_HOOK_DLSYM 1
#define PL_HOOK_EXIT 2
#define PL_HOOK_SIGACTION 4
#define PL_HOOK_INLINE_SWAP 8
#define PL_HOOK_INLINE_VK 16
#define PL_HOOK_EMULATOR_GL 32
#define PL_HOOK_BRIDGE_GUARD 64
#define PL_HOOK_BYTEHOOK_FAILED 0x100
#define PL_HOOK_RING_FAILED 0x200

extern pl_ring pl_game_ring;

/* First call per process wins (O_EXCL); the launcher reads the file after the process dies. */
void pl_write_exit_once(int exit_code, int signal);
bool pl_crash_capture_init(const char *crash_path);
int pl_sigaction_call_prev(int sig, const struct sigaction *act, struct sigaction *old);
int pl_crash_install_handlers(void);
int pl_crash_sigaction_hook(int sig, const struct sigaction *act, struct sigaction *old);
/* Writes [v] in decimal without libc formatting, so signal handlers can use it; returns the length. */
size_t pl_fmt_dec(char *out, long v);
/* Works around the emulator's GLES encoder on 2D uploads; returns PL_HOOK_EMULATOR_GL, or 0 off an emulator. */
int pl_emulator_gl_install(void);
/* Makes libpojavexec's GLFW entry points safe when pojavInit never set up its br_* bridge; returns PL_HOOK_BRIDGE_GUARD. */
int pl_bridge_guard_install(void);
