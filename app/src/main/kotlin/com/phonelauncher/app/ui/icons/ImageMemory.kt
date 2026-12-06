package com.phonelauncher.app.ui.icons

import java.util.concurrent.CopyOnWriteArrayList

/** The launcher's in-memory image caches, dropped when Android runs short of memory or a game starts. */
object ImageMemory {
    private val caches = CopyOnWriteArrayList<() -> Unit>()

    fun register(clear: () -> Unit) {
        caches += clear
    }

    fun clear() {
        for (c in caches) c()
    }
}
