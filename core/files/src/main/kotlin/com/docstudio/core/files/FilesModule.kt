package com.docstudio.core.files

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object FilesModule {

    private const val ROOT_DIR_NAME = "docstudio"

    @Provides
    @Singleton
    fun provideProjectFiles(@ApplicationContext context: Context): ProjectFiles =
        LocalProjectFiles(File(context.filesDir, ROOT_DIR_NAME))

    @Provides
    @Singleton
    fun provideAssetStore(impl: LocalAssetStore): AssetStore = impl
}
