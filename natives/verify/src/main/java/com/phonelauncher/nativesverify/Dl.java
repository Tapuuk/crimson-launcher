package com.phonelauncher.nativesverify;

public final class Dl {
    static {
        System.loadLibrary("plverify");
    }

    private Dl() {}

    /** Returns null when the library loaded, else the linker's error. */
    public static native String open(String path);

    public static native long pageSize();
}
