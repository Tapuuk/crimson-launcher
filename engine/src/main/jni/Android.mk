ENGINE_JNI_PATH := $(call my-dir)

include $(ENGINE_JNI_PATH)/../../../../third_party/amethyst/app_pojavlauncher/src/main/jni/Android.mk

LOCAL_PATH := $(ENGINE_JNI_PATH)
include $(CLEAR_VARS)
LOCAL_MODULE := plhook
LOCAL_SRC_FILES := frame_ring.c plhook.c crash_capture.c jvm_launch.c sdl_window.c sdl_event_filter.c emulator_gl.c bridge_guard.c vk_gate.c
LOCAL_C_INCLUDES := $(ENGINE_JNI_PATH)/../../../../third_party/amethyst/app_pojavlauncher/src/main/jni
LOCAL_SHARED_LIBRARIES := bytehook shadowhook
LOCAL_LDLIBS := -llog -ldl
LOCAL_CFLAGS := -Wall -Werror -fvisibility=hidden
include $(BUILD_SHARED_LIBRARY)

$(call import-module,prefab/shadowhook)
