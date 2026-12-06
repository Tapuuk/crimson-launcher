package com.phonelauncher.core.model

import javax.inject.Qualifier

/** The one dispatcher for disk and network work, provided by :app. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher
