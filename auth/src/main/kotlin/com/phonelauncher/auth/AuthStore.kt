package com.phonelauncher.auth

import com.phonelauncher.core.model.Account
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class AccountSecrets(
    val refreshToken: String,
    val minecraftToken: String,
    val minecraftTokenExpiresAtEpochMs: Long,
) {
    override fun toString() = "AccountSecrets(<redacted>, expiresAt=$minecraftTokenExpiresAtEpochMs)"
}

@Serializable
internal data class PendingSignIn(val state: String, val verifier: String, val createdAtEpochMs: Long) {
    override fun toString() = "PendingSignIn(<redacted>, createdAt=$createdAtEpochMs)"
}

@Serializable
internal data class AccountList(val activeId: String? = null, val accounts: List<Account> = emptyList())

@Serializable
internal data class AuthFlags(val offlineUnlocked: Boolean = false)

/** The account list didn't parse; it was moved aside to [preservedAs] and reads as empty from now on. */
internal class AccountListCorruptException(val preservedAs: File, cause: Throwable) :
    java.io.IOException("accounts.json was damaged and moved to ${preservedAs.name}", cause)

/**
 * Account list in plain JSON (no tokens; [Account.accessToken] is transient). Tokens and the pending
 * PKCE verifier are sealed with [SecretCipher], one file each.
 */
class AuthStore(dirOf: () -> File, private val cipher: SecretCipher) {
    constructor(dir: File, cipher: SecretCipher) : this({ dir }, cipher)

    /** Resolved on first use, so creating the store reads nothing from disk. */
    private val dir by lazy(dirOf)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val listFile get() = File(dir, "accounts.json")
    private val pendingFile get() = File(dir, "pending.bin")
    private val flagsFile get() = File(dir, "flags.json")
    private fun secretsFile(accountId: String) = File(dir, "secrets-${safeName(accountId)}.bin")

    internal suspend fun readList(): AccountList = mutex.withLock {
        if (!listFile.exists()) return AccountList()
        try {
            json.decodeFromString<AccountList>(listFile.readText())
        } catch (e: IllegalArgumentException) {
            val preserved = File(dir, "accounts.json.corrupt")
            preserved.delete()
            if (!listFile.renameTo(preserved)) listFile.delete()
            throw AccountListCorruptException(preserved, e)
        }
    }

    internal suspend fun writeList(list: AccountList) = mutex.withLock {
        writeAtomic(listFile, json.encodeToString(list).toByteArray())
    }

    /** Kept apart from the account list so a damaged list never takes the offline unlock with it. */
    internal suspend fun readFlags(): AuthFlags = mutex.withLock {
        if (!flagsFile.exists()) return AuthFlags()
        decodeOrNull<AuthFlags>(flagsFile.readText()) ?: AuthFlags()
    }

    internal suspend fun writeFlags(flags: AuthFlags) = mutex.withLock {
        writeAtomic(flagsFile, json.encodeToString(flags).toByteArray())
    }

    internal suspend fun readSecrets(accountId: String): AccountSecrets? = mutex.withLock {
        readSealed(secretsFile(accountId))?.let { decodeOrNull<AccountSecrets>(it) }
    }

    internal suspend fun writeSecrets(accountId: String, secrets: AccountSecrets) = mutex.withLock {
        writeAtomic(secretsFile(accountId), cipher.encrypt(json.encodeToString(secrets).toByteArray()))
    }

    internal suspend fun deleteSecrets(accountId: String) = mutex.withLock {
        secretsFile(accountId).delete()
        Unit
    }

    internal suspend fun readPending(): PendingSignIn? = mutex.withLock {
        readSealed(pendingFile)?.let { decodeOrNull<PendingSignIn>(it) }
    }

    internal suspend fun writePending(pending: PendingSignIn) = mutex.withLock {
        writeAtomic(pendingFile, cipher.encrypt(json.encodeToString(pending).toByteArray()))
    }

    internal suspend fun clearPending() = mutex.withLock {
        pendingFile.delete()
        Unit
    }

    /** A file that no longer decrypts (key lost after a restore or "Clear data") reads as missing. */
    private fun readSealed(file: File): String? {
        if (!file.exists()) return null
        return try {
            String(cipher.decrypt(file.readBytes()))
        } catch (e: SecretUnreadableException) {
            null
        }
    }

    private inline fun <reified T> decodeOrNull(text: String): T? = try {
        json.decodeFromString<T>(text)
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        dir.mkdirs()
        val tmp = File(dir, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.delete()
            check(tmp.renameTo(target)) { "Could not write ${target.name}" }
        }
    }

    private fun safeName(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
