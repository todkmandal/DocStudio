package com.docstudio.core.common.coroutines

import javax.inject.Qualifier

/** Marks a [kotlinx.coroutines.CoroutineDispatcher] for disk/network IO. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/** Marks a CPU-bound [kotlinx.coroutines.CoroutineDispatcher]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DefaultDispatcher

/** Marks an application-lifetime [kotlinx.coroutines.CoroutineScope]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
