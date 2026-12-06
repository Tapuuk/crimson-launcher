#include "plhook.h"

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>

#define TAG "PLHook"

typedef jint (*jli_launch_t)(int argc, char **argv, int jargc, const char **jargv, int appclassc,
                             const char **appclassv, const char *fullversion, const char *dotversion,
                             const char *pname, const char *lname, jboolean javaargs, jboolean cpwildcard,
                             jboolean javaw, jint ergo);

/*
 * Same launch as the engine's VMLauncher.launchJVM, but with a NULL-terminated argv: JLI walks argv until
 * NULL, and the engine's own conversion leaves no terminator, so a short argument list reads past the end.
 */
JNIEXPORT __attribute__((visibility("default"))) jint
Java_com_phonelauncher_engine_frames_PlHookNative_nativeLaunchJvm(JNIEnv *env, jclass cls, jobjectArray args) {
    if (args == NULL) return -1;
    int argc = (*env)->GetArrayLength(env, args);
    char **argv = calloc((size_t) argc + 1, sizeof(char *));
    if (argv == NULL) return -1;
    for (int i = 0; i < argc; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, args, i);
        const char *utf = s == NULL ? NULL : (*env)->GetStringUTFChars(env, s, NULL);
        argv[i] = utf == NULL ? NULL : strdup(utf);
        if (utf != NULL) (*env)->ReleaseStringUTFChars(env, s, utf);
        if (s != NULL) (*env)->DeleteLocalRef(env, s);
        if (argv[i] == NULL) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Argument %d is null or out of memory", i);
            for (int j = 0; j < i; j++) free(argv[j]);
            free(argv);
            return -1;
        }
    }

    void *jli = dlopen("libjli.so", RTLD_LAZY | RTLD_GLOBAL);
    if (jli == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "libjli.so: %s", dlerror());
        return -1;
    }
    jli_launch_t launch = (jli_launch_t) dlsym(jli, "JLI_Launch");
    if (launch == NULL) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "JLI_Launch not found");
        return -1;
    }

    // A clean slate for the JVM's own handlers, except the crash signals, which keep the platform's crash
    // dumper (ART rejects SIG_DFL for SIGSEGV, and SIG_IGN there turns an early crash into an endless refault),
    // and bionic's reserved real-time signals, which libc itself uses.
    struct sigaction clean;
    memset(&clean, 0, sizeof(clean));
    clean.sa_handler = SIG_DFL;
    for (int sig = SIGHUP; sig < NSIG; sig++) {
        switch (sig) {
            case SIGSEGV: case SIGABRT: case SIGBUS: case SIGFPE: case SIGILL: case SIGTRAP: case SIGSYS: case SIGSTKFLT:
                continue;
            default:
                break;
        }
        if (sig >= __SIGRTMIN && sig < SIGRTMIN) continue;
        sigaction(sig, &clean, NULL);
    }
    int handlers = pl_crash_install_handlers();
    __android_log_print(ANDROID_LOG_INFO, TAG, "Crash handlers on %d signals", handlers);

    __android_log_print(ANDROID_LOG_INFO, TAG, "Calling JLI_Launch with %d args", argc);
    return launch(argc, argv, 0, NULL, 0, NULL, "1.8.0-internal", "1.8", argv[0], argv[0], JNI_FALSE, JNI_TRUE,
                  JNI_FALSE, 0);
}
