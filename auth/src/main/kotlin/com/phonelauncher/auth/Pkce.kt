package com.phonelauncher.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal object Pkce {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    /** 32 random bytes as base64url: 43 characters, inside RFC 7636's 43..128 range. */
    fun newVerifier(): String = randomToken(32)

    fun newState(): String = randomToken(16)

    fun challenge(verifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun randomToken(bytes: Int): String = encoder.encodeToString(ByteArray(bytes).also(random::nextBytes))
}
