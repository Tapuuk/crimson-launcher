package com.phonelauncher.auth

import com.phonelauncher.core.model.AuthError

internal object XboxErrors {
    const val BANNED = 2148916227L
    const val NO_XBOX_ACCOUNT = 2148916233L
    const val COUNTRY_UNAVAILABLE = 2148916235L
    const val ADULT_VERIFICATION = 2148916236L
    const val ADULT_VERIFICATION_2 = 2148916237L
    const val CHILD_ACCOUNT = 2148916238L
    const val UNKNOWN_RARE = 2148916262L

    fun toAuthError(xErr: Long?, httpCode: Int): AuthError = when (xErr) {
        NO_XBOX_ACCOUNT -> AuthError.NoXboxAccount()
        CHILD_ACCOUNT -> AuthError.ChildAccount()
        BANNED -> AuthError.Other("This account is banned from Xbox Live, so it can't sign in to Minecraft.")
        COUNTRY_UNAVAILABLE -> AuthError.RegionUnavailable()
        ADULT_VERIFICATION, ADULT_VERIFICATION_2 ->
            AuthError.Other("This account must finish adult checks on xbox.com before it can sign in.")
        UNKNOWN_RARE -> AuthError.Other("Xbox Live turned down this sign-in (code $xErr). Try again later.")
        null -> AuthError.Other("Xbox Live sign-in failed (HTTP $httpCode). Try again.", transient = httpCode == 429 || httpCode >= 500)
        else -> AuthError.Other("Xbox Live turned down this sign-in (code $xErr).")
    }
}
