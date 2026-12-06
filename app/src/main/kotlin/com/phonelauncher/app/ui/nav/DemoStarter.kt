package com.phonelauncher.app.ui.nav

import android.app.Activity
import android.content.Intent
import java.io.File

/** Bound only in debug builds, where adb can open any screen with demo data. */
interface DemoStarter {
    /**
     * Turns the fake-data demo on for `--es screen <name>` and off for `--ez demo false`. The fakes
     * are picked when the process starts, so a switch restarts it; returns true when that happens.
     */
    fun restartIfModeChanges(activity: Activity, intent: Intent): Boolean

    /** The back stack to open for [intent], or null for a normal start. */
    suspend fun stack(intent: Intent): List<Any>?

    /** A modpack the import screen should open instead of asking for one; returned once. */
    fun takeModpack(): File?

    /** Font scale to apply on top of the system one, from `--ef fontScale`; 1 when absent. */
    fun fontScale(intent: Intent): Float
}
