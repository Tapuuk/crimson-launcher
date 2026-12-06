// libhardware and libsync are private system libraries too; Turnip imports these from them.
#include <errno.h>

struct hw_module_t;

int hw_get_module(const char *id, const struct hw_module_t **module) { (void)id; (void)module; return -ENOENT; }
