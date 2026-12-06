package com.phonelauncher.app.ui.firstrun

import com.phonelauncher.core.model.NetworkPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSignInTest {
    private val redirect = "https://login.live.com/oauth20_desktop.srf"

    @Test
    fun theRedirectPageIsRecognisedWithAnyQuery() {
        assertTrue(isSignInRedirect("$redirect?code=M.C507_BAY.2.U.abc", redirect))
        assertTrue(isSignInRedirect("$redirect?error=access_denied&error_description=no", redirect))
        assertTrue(isSignInRedirect(redirect, redirect))
        assertTrue(isSignInRedirect("HTTPS://LOGIN.LIVE.COM/oauth20_desktop.srf?code=x", redirect))
    }

    @Test
    fun otherPagesAreNotTheRedirect() {
        assertFalse(isSignInRedirect("https://login.live.com/oauth20_authorize.srf?code=x", redirect))
        assertFalse(isSignInRedirect("https://login.live.com/oauth20_desktop.srf.evil/x", redirect))
        assertFalse(isSignInRedirect("https://evil.example/oauth20_desktop.srf?code=x", redirect))
        assertFalse(isSignInRedirect("http://login.live.com/oauth20_desktop.srf?code=x", redirect))
        assertFalse(isSignInRedirect("com.phonelauncher://auth?code=x", redirect))
        assertFalse(isSignInRedirect("not a url", redirect))
    }

    @Test
    fun theWebViewLoadsOnlyMicrosoftSignInPagesOverHttps() {
        listOf(
            "https://login.live.com/oauth20_authorize.srf?client_id=1",
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize",
            "https://account.live.com/Abuse",
            "https://account.microsoft.com/",
            "https://fpt.live.com/?session_id=x",
            "https://logincdn.msftauth.net/shared/1.0/content/js/x.js",
            "https://aadcdn.msauth.net/ests/2.1/content/x.css",
        ).forEach { assertTrue(it, isAllowedSignInUrl(it)) }
    }

    @Test
    fun everythingElseIsBlocked() {
        listOf(
            "http://login.live.com/oauth20_authorize.srf",
            "https://evil.example/",
            "https://browser.events.data.microsoft.com/x",
            "https://login.live.com.evil.example/",
            "https://evillive.com/",
            "https://notlive.com/",
            "https://example.com/?u=login.live.com",
            "intent://scan/#Intent;scheme=zxing;end",
            "javascript:alert(1)",
            "file:///data/data/x",
            "https://user:pw@evil.example@login.live.com/",
            "about:blank",
        ).forEach { assertFalse(it, isAllowedSignInUrl(it)) }
    }

    @Test
    fun hostMatchingIsExactOrSubdomain() {
        assertTrue(NetworkPolicy.isSignInWebHost("login.live.com"))
        assertTrue(NetworkPolicy.isSignInWebHost("LOGIN.LIVE.COM."))
        assertTrue(NetworkPolicy.isSignInWebHost("a.b.msauth.net"))
        assertFalse(NetworkPolicy.isSignInWebHost("xmsauth.net"))
        assertFalse(NetworkPolicy.isSignInWebHost("live.com"))
        assertFalse(NetworkPolicy.isSignInWebHost(null))
        assertFalse(NetworkPolicy.isSignInWebHost(""))
    }
}
