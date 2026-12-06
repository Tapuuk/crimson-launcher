package com.phonelauncher.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class KeystoreSecretCipherDeviceTest {
    private val alias = "auth.test.${UUID.randomUUID()}"
    private val plain = "refresh-token-ABC123".toByteArray()

    @After
    fun deleteKey() = deleteKeystoreAlias(alias)

    @Test
    fun sealThenUnseal() {
        val cipher = KeystoreSecretCipher(alias)
        val sealed = cipher.encrypt(plain)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("refresh-token"))
        assertFalse(sealed.contentEquals(cipher.encrypt(plain)))
        assertArrayEquals(plain, cipher.decrypt(sealed))
    }

    @Test
    fun newInstanceStillDecrypts() {
        val sealed = KeystoreSecretCipher(alias).encrypt(plain)
        assertArrayEquals(plain, KeystoreSecretCipher(alias).decrypt(sealed))
    }

    @Test
    fun corruptedDataFailsWithTypedError() {
        val cipher = KeystoreSecretCipher(alias)
        val sealed = cipher.encrypt(plain)
        val badTag = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        val badIv = sealed.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(SecretUnreadableException::class.java) { cipher.decrypt(badTag) }
        assertThrows(SecretUnreadableException::class.java) { cipher.decrypt(badIv) }
        assertThrows(SecretUnreadableException::class.java) { cipher.decrypt(sealed.copyOf(12)) }
    }

    @Test
    fun deletedKeyFailsWithTypedErrorAndANewKeyWorks() {
        val cipher = KeystoreSecretCipher(alias)
        val sealed = cipher.encrypt(plain)
        deleteKeystoreAlias(alias)
        assertThrows(SecretUnreadableException::class.java) { cipher.decrypt(sealed) }
        assertThrows(SecretUnreadableException::class.java) { KeystoreSecretCipher(alias).decrypt(sealed) }
        assertArrayEquals(plain, cipher.decrypt(cipher.encrypt(plain)))
    }
}

fun deleteKeystoreAlias(alias: String) {
    KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
}
