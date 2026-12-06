package net.kdt.pojavlaunch;

import androidx.annotation.Keep;

/** Holds the natives libpojavexec binds under this class name. */
@Keep
public final class Tools {
    private Tools() {}

    public static native String jObjectToString(Object object);
    public static native long getJavaVMPointer();

    @Keep
    public static final class SDL {
        private SDL() {}
        public static native void initializeControllerSubsystems();
    }
}
