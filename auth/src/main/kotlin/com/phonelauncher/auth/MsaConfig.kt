package com.phonelauncher.auth

import java.net.URI

/**
 * Microsoft sign-in settings, provided by :app.
 *
 * With a [clientId], sign-in uses that Azure app: [redirectUri] must be registered under "Mobile and desktop
 * applications", and :app must route it to an activity with an intent filter for [redirectScheme] and [redirectHost].
 * With a blank one, sign-in uses the official Minecraft launcher's public client, which only allows its own
 * https redirect, so the page loads in a WebView and the app reads that redirect itself.
 */
data class MsaConfig(val clientId: String, val redirectUri: String = DEFAULT_REDIRECT_URI) {
    val usesPublicClient: Boolean get() = clientId.isBlank()

    val effectiveClientId: String get() = if (usesPublicClient) PUBLIC_CLIENT_ID else clientId
    val effectiveRedirectUri: String get() = if (usesPublicClient) PUBLIC_REDIRECT_URI else redirectUri

    val redirectScheme: String get() = URI(effectiveRedirectUri).scheme
    val redirectHost: String? get() = URI(effectiveRedirectUri).host

    companion object {
        const val DEFAULT_REDIRECT_URI = "com.crimsonlauncher://auth"
        const val PUBLIC_CLIENT_ID = "00000000402b5328"
        const val PUBLIC_REDIRECT_URI = "https://login.live.com/oauth20_desktop.srf"
    }
}
