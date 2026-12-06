// Built into ../assets/libpltest.so with:
// $NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android26-clang -shared -O2 -s \
//   -Wl,-soname,libpltest.so -Wl,-z,max-page-size=16384 pltest.c -o ../assets/libpltest.so
int pltest_answer(void) { return 42; }
