package dev.javrock.crashtest;

import java.lang.reflect.Field;
import java.util.concurrent.Executor;
import net.fabricmc.api.ClientModInitializer;

/** Stops the game on purpose a few seconds after the title screen shows, from the render thread. */
public class CrashLate implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        Thread t = new Thread(CrashLate::waitForTitle, "crashlate");
        t.setDaemon(true);
        t.start();
    }

    private static void waitForTitle() {
        try {
            // Intermediary names for 1.20.1: MinecraftClient, getInstance, currentScreen, TitleScreen.
            Class<?> mc = Class.forName("net.minecraft.class_310");
            Field screen = mc.getField("field_1755");
            Class<?> title = Class.forName("net.minecraft.class_442");
            Object client = null;
            while (client == null || !title.isInstance(screen.get(client))) {
                Thread.sleep(500);
                client = mc.getMethod("method_1551").invoke(null);
            }
            Thread.sleep(5_000);
            // The render loop catches Exceptions from tasks but not Errors, so this ends the game with a crash report.
            ((Executor) client).execute(() -> { throw new CrashLateError(); });
        } catch (ReflectiveOperationException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class CrashLateError extends Error {
        CrashLateError() {
            super("crashlate stops the game on purpose after the title screen");
        }
    }
}
