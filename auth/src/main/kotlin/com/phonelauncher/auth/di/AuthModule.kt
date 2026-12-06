package com.phonelauncher.auth.di

import android.content.Context
import com.phonelauncher.auth.AuthStore
import com.phonelauncher.auth.KeystoreSecretCipher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AuthModule {
    // noBackupFilesDir: the Keystore key never leaves the phone, so backed-up secrets could not be decrypted anyway.
    @Provides
    @Singleton
    fun authStore(@ApplicationContext context: Context): AuthStore =
        AuthStore({ File(context.noBackupFilesDir, "auth") }, KeystoreSecretCipher())
}
