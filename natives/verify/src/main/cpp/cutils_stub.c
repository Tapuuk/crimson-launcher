// libcutils is a private system library that apps can't load; the engine reaches it through androidnsbypass.
// These stubs only let the Mesa libraries resolve their imports so the test can show they load on 16 KB pages.
#include <stdint.h>
#include <string.h>

void atrace_begin_body(const char *name) { (void)name; }
void atrace_end_body(void) {}
uint64_t atrace_get_enabled_tags(void) { return 0; }
void atrace_init(void) {}

int property_get(const char *key, char *value, const char *default_value) {
    (void)key;
    if (!default_value) default_value = "";
    size_t n = strlen(default_value);
    memcpy(value, default_value, n + 1);
    return (int)n;
}
