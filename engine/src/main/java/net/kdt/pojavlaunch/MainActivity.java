package net.kdt.pojavlaunch;

import androidx.annotation.Keep;

import com.phonelauncher.engine.game.GameClipboard;

/** libpojavexec_awt resolves these statics by class name in JNI_OnLoad. */
@Keep
public final class MainActivity {
    private MainActivity() {}

    @Keep
    public static void openLink(String link) {
        GameClipboard.openLink(link);
    }

    @Keep
    public static void querySystemClipboard() {
        String text = GameClipboard.paste();
        AWTInputBridge.nativeClipboardReceived(text, text == null ? null : "plain");
    }

    @Keep
    public static void putClipboardData(String data, String mimeType) {
        GameClipboard.copy(data);
    }
}
