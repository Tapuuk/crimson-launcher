package com.phonelauncher.core.net

import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject

class UserAgentInterceptor @Inject constructor(appInfo: AppInfo) : Interceptor {
    val userAgent = "CrimsonLauncher/${appInfo.versionName} ($REPO_URL)"

    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())

    companion object {
        const val REPO_URL = "https://github.com/Tapuuk/crimson-launcher"
    }
}
