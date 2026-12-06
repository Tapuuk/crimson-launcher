package net.kdt.pojavlaunch;

import android.content.Context;

import androidx.annotation.Keep;

import com.phonelauncher.engine.game.GameExitBridge;

/** Looked up by name from libpojavexec's exit trap; reports a non-zero JVM exit to the game process. */
@Keep
public final class ExitActivity {
    private ExitActivity() {}

    @Keep
    public static void showExitMessage(Context ctx, int code, boolean isSignal) {
        GameExitBridge.onNativeExit(code, isSignal);
    }
}
