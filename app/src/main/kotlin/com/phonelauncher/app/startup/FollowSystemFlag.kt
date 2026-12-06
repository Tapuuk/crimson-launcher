package com.phonelauncher.app.startup

import android.content.Context
import android.content.SharedPreferences
import kotlin.concurrent.thread

/**
 * The follow-system theme choice, mirrored in a plain file because the window background comes from the theme
 * and the settings are not loaded yet when the first activity starts. [preload] reads it off the main thread at app start.
 */
internal object FollowSystemFlag {
    private const val FILE = "launcher_theme"
    private const val KEY = "follow_system"

    @Volatile private var prefs: SharedPreferences? = null

    @Volatile private var cached: Boolean? = null

    fun preload(context: Context) {
        val app = context.applicationContext
        thread(name = "follow-system-flag") { load(app) }
    }

    /** The saved choice; reads the file here only when [preload] hasn't finished yet. */
    fun read(context: Context): Boolean = cached ?: load(context.applicationContext)

    fun write(context: Context, followSystem: Boolean) {
        cached = followSystem
        (prefs ?: context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
            .edit().putBoolean(KEY, followSystem).apply()
    }

    @Synchronized
    private fun load(app: Context): Boolean {
        cached?.let { return it }
        val p = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = p
        val saved = p.getBoolean(KEY, false)
        return cached ?: saved.also { cached = it }
    }
}
