package com.phonelauncher.auth

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray

    /** @throws SecretUnreadableException when the data is damaged or the key is gone. */
    fun decrypt(sealed: ByteArray): ByteArray
}

class SecretUnreadableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * AES-256/GCM with a non-exportable key in the Android Keystore. Output is the 12-byte IV followed by
 * the ciphertext and tag.
 */
class KeystoreSecretCipher(private val alias: String = DEFAULT_ALIAS) : SecretCipher {

    override fun encrypt(plain: ByteArray): ByteArray = try {
        encryptWith(existingKey() ?: newKey(), plain)
    } catch (e: KeyPermanentlyInvalidatedException) {
        // Whatever the old key sealed is unreadable now anyway, so a fresh key only costs a sign-in.
        encryptWith(replaceKey(), plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        if (sealed.size <= IV_BYTES) throw SecretUnreadableException("Sealed data is too short")
        return try {
            val key = existingKey() ?: throw SecretUnreadableException("Keystore key $alias is missing")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (e: GeneralSecurityException) {
            throw SecretUnreadableException("Sealed data could not be decrypted", e)
        }
    }

    private fun encryptWith(key: SecretKey, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(plain)
    }

    @Synchronized
    private fun replaceKey(): SecretKey {
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias)
        return newKey()
    }

    @Synchronized
    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return (store.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    @Synchronized
    private fun newKey(): SecretKey {
        existingKey()?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    companion object {
        const val DEFAULT_ALIAS = "phonelauncher.auth.v1"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
