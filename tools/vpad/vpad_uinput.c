// One virtual input device per process, driven by a line protocol on stdin:
//   name <text>                       device name (before create)
//   id <bus> <vendor> <product> <ver>
//   key <code>                        enable one EV_KEY code
//   abs <code> <min> <max> <fuzz> <flat>
//   create                            register the device; prints "ready <sysname>"
//   ev <type> <code> <value> [...]    write events, then SYN_REPORT
//   sleep <ms>
//   quit                              destroy the device and exit (EOF does the same)
// Numbers accept 0x hex. Uses the uinput_user_dev setup so it also runs on kernels without UI_DEV_SETUP.
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

static struct uinput_user_dev dev;
static int fd = -1, created = 0;

static void die(const char *what) {
    printf("error %s: %s\n", what, strerror(errno));
    fflush(stdout);
    exit(1);
}

static long num(const char *s) { return strtol(s, NULL, 0); }

static void emit(int type, int code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof ev);
    ev.type = type;
    ev.code = code;
    ev.value = value;
    if (write(fd, &ev, sizeof ev) != sizeof ev) die("write");
}

static void destroy(void) {
    if (fd >= 0) {
        if (created) ioctl(fd, UI_DEV_DESTROY);
        close(fd);
        fd = -1;
    }
}

int main(int argc, char **argv) {
    const char *path = argc > 1 ? argv[1] : "/dev/uinput";
    char line[1024];
    setvbuf(stdout, NULL, _IOLBF, 0);
    fd = open(path, O_WRONLY | O_NONBLOCK);
    if (fd < 0) die("open");
    memset(&dev, 0, sizeof dev);
    strcpy(dev.name, "vpad");
    while (fgets(line, sizeof line, stdin)) {
        char *argv2[64];
        char *save = NULL;
        int n = 0;
        line[strcspn(line, "\r\n")] = 0;
        if (!strncmp(line, "name ", 5)) {
            strncpy(dev.name, line + 5, UINPUT_MAX_NAME_SIZE - 1);
            continue;
        }
        for (char *t = strtok_r(line, " \t", &save); t && n < 64; t = strtok_r(NULL, " \t", &save)) argv2[n++] = t;
        if (!n) continue;
        const char *c = argv2[0];
        if (!strcmp(c, "id") && n == 5) {
            dev.id.bustype = num(argv2[1]);
            dev.id.vendor = num(argv2[2]);
            dev.id.product = num(argv2[3]);
            dev.id.version = num(argv2[4]);
        } else if (!strcmp(c, "key") && n == 2) {
            if (ioctl(fd, UI_SET_EVBIT, EV_KEY) < 0 || ioctl(fd, UI_SET_KEYBIT, (int)num(argv2[1])) < 0) die("keybit");
        } else if (!strcmp(c, "abs") && n == 6) {
            int code = num(argv2[1]);
            if (code < 0 || code > ABS_MAX) continue;
            if (ioctl(fd, UI_SET_EVBIT, EV_ABS) < 0 || ioctl(fd, UI_SET_ABSBIT, code) < 0) die("absbit");
            dev.absmin[code] = num(argv2[2]);
            dev.absmax[code] = num(argv2[3]);
            dev.absfuzz[code] = num(argv2[4]);
            dev.absflat[code] = num(argv2[5]);
        } else if (!strcmp(c, "create")) {
            char sys[64] = "?";
            if (write(fd, &dev, sizeof dev) != sizeof dev) die("setup");
            if (ioctl(fd, UI_DEV_CREATE) < 0) die("create");
            created = 1;
#ifdef UI_GET_SYSNAME
            ioctl(fd, UI_GET_SYSNAME(sizeof sys), sys);
#endif
            printf("ready %s\n", sys);
        } else if (!strcmp(c, "ev") && n >= 4 && (n - 1) % 3 == 0) {
            for (int i = 1; i < n; i += 3) emit(num(argv2[i]), num(argv2[i + 1]), num(argv2[i + 2]));
            emit(EV_SYN, SYN_REPORT, 0);
        } else if (!strcmp(c, "sleep") && n == 2) {
            long ms = num(argv2[1]);
            struct timespec ts = {ms / 1000, (ms % 1000) * 1000000L};
            nanosleep(&ts, NULL);
        } else if (!strcmp(c, "quit")) {
            break;
        } else {
            printf("error bad command: %s\n", c);
        }
    }
    destroy();
    printf("bye\n");
    return 0;
}
