package com.docstudio.core.database

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): DocStudioDatabase =
        Room.databaseBuilder(context, DocStudioDatabase::class.java, DocStudioDatabase.NAME)
            .build()

    @Provides
    fun provideProjectDao(database: DocStudioDatabase): ProjectDao = database.projectDao()

    @Provides
    @Singleton
    fun provideProjectRepository(impl: RoomProjectRepository): ProjectRepository = impl
}
