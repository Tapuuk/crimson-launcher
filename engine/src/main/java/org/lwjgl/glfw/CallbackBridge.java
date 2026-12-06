package org.lwjgl.glfw;

import android.content.res.Resources;
import android.util.Log;
import android.view.MotionEvent;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

import com.phonelauncher.engine.frames.PlHookNative;
import com.phonelauncher.engine.game.GameClipboard;

import net.kdt.pojavlaunch.EfficientAndroidLWJGLKeycode;
import net.kdt.pojavlaunch.GrabListener;
import net.kdt.pojavlaunch.LwjglGlfwKeycode;

import org.libsdl.app.SDL;
import org.libsdl.app.SDLActivity;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;

import dalvik.annotation.optimization.CriticalNative;

/**
 * The input and window bridge libpojavexec registers natives on and calls back into.
 * Kept under its original name; the launcher UI and gamepad parts of the engine's version are left out.
 * Games that use SDL instead of GLFW (Minecraft 26.3 and later) get the same input through SDLActivity.
 */
@Keep
public class CallbackBridge {
    public static final int CLIPBOARD_COPY = 2000;
    public static final int CLIPBOARD_PASTE = 2001;
    public static final int CLIPBOARD_OPEN = 2002;

    public static final int NOTIF_TYPE_SDL = 0;
    public static final int ACTION_INIT_LAUNCHER_INTEGRATION = 0;

    public static volatile int windowWidth, windowHeight;
    public static volatile int physicalWidth, physicalHeight;
    public static volatile float scaleFactor = 1f;
    public static float mouseX, mouseY;
    public static volatile boolean holdingAlt, holdingCapslock, holdingCtrl, holdingNumlock, holdingShift;

    public static final ByteBuffer sGamepadButtonBuffer;
    public static final FloatBuffer sGamepadAxisBuffer;

    private static volatile boolean isGrabbing = false;
    private static final ArrayList<GrabListener> grabListeners = new ArrayList<>();
    private static int sMouseButtonState = 0;

    public static void sendCursorPos(float x, float y) {
        float dx = x - mouseX;
        float dy = y - mouseY;
        mouseX = x;
        mouseY = y;
        nativeSendCursorPos(x, y);
        if (!SDL.enabled) return;
        int buttons = sdlButtonState();
        if (isGrabbing) SDLActivity.onNativeMouse(buttons, MotionEvent.ACTION_MOVE, dx, dy, true);
        else SDLActivity.onNativeMouse(buttons, MotionEvent.ACTION_MOVE, x, y, false);
    }

    public static void sendKeycode(int keycode, char keychar, int scancode, int modifiers, boolean isDown) {
        if (keycode != 0) nativeSendKey(keycode, scancode, isDown ? 1 : 0, modifiers);
        if (isDown && keychar != 0 && !Character.isISOControl(keychar)) {
            nativeSendCharMods(keychar, modifiers);
            nativeSendChar(keychar);
        }
        if (!SDL.enabled) return;
        if (keycode > 0 && keycode < LwjglGlfwKeycode.GLFW_KEY_LAST) {
            int androidKey = EfficientAndroidLWJGLKeycode.getAndroidKeycode(keycode);
            if (isDown) SDLActivity.onNativeKeyDown(androidKey);
            else SDLActivity.onNativeKeyUp(androidKey);
        }
        if (isDown && keychar != 0 && !Character.isISOControl(keychar)) SDL.commitText(String.valueOf(keychar));
    }

    public static void sendChar(char keychar, int modifiers) {
        nativeSendCharMods(keychar, modifiers);
        nativeSendChar(keychar);
        if (!SDL.enabled) return;
        SDL.commitText(String.valueOf(keychar));
    }

    public static void sendKeyPress(int keyCode, char keyChar, int scancode, int modifiers, boolean status) {
        sendKeycode(keyCode, keyChar, scancode, modifiers, status);
    }

    public static void sendKeyPress(int keyCode) {
        sendKeycode(keyCode, '\u0000', 0, getCurrentMods(), true);
        sendKeycode(keyCode, '\u0000', 0, getCurrentMods(), false);
    }

    public static void sendMouseButton(int button, boolean status) {
        sendMouseKeycode(button, getCurrentMods(), status);
    }

    public static void sendMouseKeycode(int button, int modifiers, boolean isDown) {
        int mask = 1 << button;
        boolean wasDown = (sMouseButtonState & mask) != 0;
        if (wasDown == isDown) return;
        sMouseButtonState = isDown ? (sMouseButtonState | mask) : (sMouseButtonState & ~mask);
        nativeSendMouseButton(button, isDown ? 1 : 0, modifiers);
        if (SDL.enabled) {
            SDLActivity.onNativeMouse(
                sdlButtonState(),
                isDown ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP,
                isGrabbing ? 0f : mouseX,
                isGrabbing ? 0f : mouseY,
                isGrabbing
            );
        }
    }

    /** The pressed buttons as MotionEvent.getButtonState() reports them, which is what SDL reads. */
    private static int sdlButtonState() {
        int state = 0;
        if ((sMouseButtonState & (1 << LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_LEFT)) != 0) state |= MotionEvent.BUTTON_PRIMARY;
        if ((sMouseButtonState & (1 << LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_RIGHT)) != 0) state |= MotionEvent.BUTTON_SECONDARY;
        if ((sMouseButtonState & (1 << LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_MIDDLE)) != 0) state |= MotionEvent.BUTTON_TERTIARY;
        // SDL reads BACK and FORWARD the other way round from GLFW's buttons 4 and 5.
        if ((sMouseButtonState & (1 << LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_4)) != 0) state |= MotionEvent.BUTTON_FORWARD;
        if ((sMouseButtonState & (1 << LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_5)) != 0) state |= MotionEvent.BUTTON_BACK;
        return state;
    }

    public static void sendScroll(float xoffset, float yoffset) {
        nativeSendScroll(xoffset, yoffset);
        if (SDL.enabled) SDLActivity.onNativeMouse(sdlButtonState(), MotionEvent.ACTION_SCROLL, xoffset, yoffset, false);
    }

    public static void sendUpdateWindowSize(int w, int h) {
        nativeSendScreenSize(w, h);
    }

    public static boolean isGrabbing() {
        return isGrabbing;
    }

    @Keep
    @SuppressWarnings("unused")
    public static @Nullable String accessAndroidClipboard(int type, String copy) {
        switch (type) {
            case CLIPBOARD_COPY:
                GameClipboard.copy(copy);
                return null;
            case CLIPBOARD_PASTE: {
                String text = GameClipboard.paste();
                return text == null ? "" : text;
            }
            case CLIPBOARD_OPEN:
                GameClipboard.openLink(copy);
                return null;
            default:
                return null;
        }
    }

    /**
     * Called by the engine's SDL_InitSubSystem hook before SDL starts. Loads SDL into the app's namespace and
     * points its JNI at the window GameActivity registered. Controller notifications are not handled.
     */
    @Keep
    @SuppressWarnings("unused")
    public static boolean notifyLauncher(int type, int... action) {
        if (type != NOTIF_TYPE_SDL || action.length == 0 || action[0] != ACTION_INIT_LAUNCHER_INTEGRATION) return false;
        try {
            System.loadLibrary("SDL3");
            System.loadLibrary("SDL2");
            int hooks = PlHookNative.nativeHookSdl();
            SDL.setupJNI();
            SDL.enabled = true;
            SDLActivity.nativeFocusChanged(true);
            if (SDLActivity.getSDLSurface() != null) SDLActivity.getSDLSurface().nativeResize(windowWidth, windowHeight);
            Log.i("PlGame", "SDL integration enabled, hooks 0x" + Integer.toHexString(hooks));
            return true;
        } catch (Throwable t) {
            Log.e("PlGame", "SDL integration failed", t);
            return false;
        }
    }

    public static int getCurrentMods() {
        int mods = 0;
        if (holdingAlt) mods |= LwjglGlfwKeycode.GLFW_MOD_ALT;
        if (holdingCapslock) mods |= LwjglGlfwKeycode.GLFW_MOD_CAPS_LOCK;
        if (holdingCtrl) mods |= LwjglGlfwKeycode.GLFW_MOD_CONTROL;
        if (holdingNumlock) mods |= LwjglGlfwKeycode.GLFW_MOD_NUM_LOCK;
        if (holdingShift) mods |= LwjglGlfwKeycode.GLFW_MOD_SHIFT;
        return mods;
    }

    public static void setModifiers(int keyCode, boolean isDown) {
        switch (keyCode) {
            case LwjglGlfwKeycode.GLFW_KEY_LEFT_SHIFT: holdingShift = isDown; return;
            case LwjglGlfwKeycode.GLFW_KEY_LEFT_CONTROL: holdingCtrl = isDown; return;
            case LwjglGlfwKeycode.GLFW_KEY_LEFT_ALT: holdingAlt = isDown; return;
            case LwjglGlfwKeycode.GLFW_KEY_CAPS_LOCK: holdingCapslock = isDown; return;
            case LwjglGlfwKeycode.GLFW_KEY_NUM_LOCK: holdingNumlock = isDown; return;
            default:
        }
    }

    @Keep
    @SuppressWarnings("unused")
    public static void onGrabStateChanged(final boolean grabbing) {
        isGrabbing = grabbing;
        synchronized (grabListeners) {
            for (GrabListener g : grabListeners) g.onGrabState(grabbing);
        }
    }

    public static void addGrabListener(GrabListener listener) {
        synchronized (grabListeners) {
            listener.onGrabState(isGrabbing);
            grabListeners.add(listener);
        }
    }

    public static void removeGrabListener(GrabListener listener) {
        synchronized (grabListeners) {
            grabListeners.remove(listener);
        }
    }

    /** True once the game asked for a joystick (a controller mod); controller input then goes to the gamepad buffers. */
    public static volatile boolean gamepadDirect = false;
    public static volatile Runnable onGamepadDirect;

    /** Called by libpojavexec, on a game thread, when the game's GLFW looks for a joystick. */
    @Keep
    @SuppressWarnings("unused")
    private static void onDirectInputEnable() {
        if (gamepadDirect) return;
        gamepadDirect = true;
        Runnable r = onGamepadDirect;
        if (r != null) r.run();
    }

    @Keep
    @SuppressWarnings("unused")
    private static float getAndroidDPI() {
        return Resources.getSystem().getDisplayMetrics().density * scaleFactor;
    }

    @Keep @CriticalNative public static native void nativeSetUseInputStackQueue(boolean useInputStackQueue);
    @Keep @CriticalNative private static native boolean nativeSendChar(char codepoint);
    @Keep @CriticalNative private static native boolean nativeSendCharMods(char codepoint, int mods);
    @Keep @CriticalNative private static native void nativeSendKey(int key, int scancode, int action, int mods);
    @Keep @CriticalNative private static native void nativeSendCursorPos(float x, float y);
    @Keep @CriticalNative private static native void nativeSendMouseButton(int button, int action, int mods);
    @Keep @CriticalNative private static native void nativeSendScroll(double xoffset, double yoffset);
    @Keep @CriticalNative private static native void nativeSendScreenSize(int width, int height);
    public static native void nativeSetWindowAttrib(int attrib, int value);
    private static native ByteBuffer nativeCreateGamepadButtonBuffer();
    private static native ByteBuffer nativeCreateGamepadAxisBuffer();

    static {
        System.loadLibrary("pojavexec");
        sGamepadButtonBuffer = nativeCreateGamepadButtonBuffer();
        sGamepadAxisBuffer = nativeCreateGamepadAxisBuffer().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
    }
}
