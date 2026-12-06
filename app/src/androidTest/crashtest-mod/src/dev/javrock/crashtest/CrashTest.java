package dev.javrock.crashtest;

import net.fabricmc.api.ModInitializer;

/** Stops the game on purpose, so the launcher's turn-off-and-retry can be tested on a device. */
public class CrashTest implements ModInitializer {
    @Override
    public void onInitialize() {
        throw new IllegalStateException("crashtest stops the game on purpose");
    }
}
