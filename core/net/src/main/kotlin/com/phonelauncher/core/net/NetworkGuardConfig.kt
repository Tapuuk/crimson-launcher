package com.phonelauncher.core.net

/** Provided by :app from its BuildConfig, since library modules cannot see it. */
class NetworkGuardConfig(val debug: Boolean, val blackholeFile: java.io.File? = null)

/** Provided by :app; [versionName] goes into the User-Agent. */
data class AppInfo(val versionName: String)
