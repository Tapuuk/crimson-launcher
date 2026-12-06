# Native code looks these up by name: the JVM launcher, the LWJGL and GLFW bridge, SDL's
# Java side and the exit and logging hooks. Their members are called through JNI.
-keep class com.oracle.dalvik.** { *; }
-keep class net.kdt.pojavlaunch.** { *; }
-keep class org.lwjgl.** { *; }
-keep class org.libsdl.app.** { *; }
-keep class com.phonelauncher.engine.frames.PlHookNative { *; }
-keepclasseswithmembernames,includedescriptorclasses class com.phonelauncher.engine.** {
    native <methods>;
}
