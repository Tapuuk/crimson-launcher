#include <errno.h>

int sync_wait(int fd, int timeout) { (void)fd; (void)timeout; return -1; }
int sync_merge(const char *name, int fd1, int fd2) { (void)name; (void)fd1; (void)fd2; errno = ENOSYS; return -1; }
