#include <dlfcn.h>
#include <jni.h>
#include <unistd.h>

/* dlopen without running JNI_OnLoad, so loading proves only that the linker maps the file. Returns null or dlerror(). */
JNIEXPORT jstring JNICALL
Java_com_phonelauncher_nativesverify_Dl_open(JNIEnv *env, jclass cls, jstring path) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    void *h = dlopen(p, RTLD_NOW | RTLD_LOCAL);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (h != NULL) return NULL;
    const char *e = dlerror();
    return (*env)->NewStringUTF(env, e ? e : "dlopen failed");
}

JNIEXPORT jlong JNICALL
Java_com_phonelauncher_nativesverify_Dl_pageSize(JNIEnv *env, jclass cls) {
    return sysconf(_SC_PAGESIZE);
}
