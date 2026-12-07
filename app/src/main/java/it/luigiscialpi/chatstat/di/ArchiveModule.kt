package it.luigiscialpi.chatstat.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import it.luigiscialpi.chatstat.data.archive.ArchiveJobStore
import it.luigiscialpi.chatstat.data.archive.ArchiveStreamFactory
import it.luigiscialpi.chatstat.data.archive.EncryptedArchiveStreamFactory
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ArchiveModule {
    @Provides
    @Singleton
    fun provideArchiveStreamFactory(): ArchiveStreamFactory = EncryptedArchiveStreamFactory

    @Provides
    @Singleton
    fun provideArchiveJobStore(
        @ApplicationContext context: Context,
    ): ArchiveJobStore = ArchiveJobStore(File(context.filesDir, "archive_jobs"))
}
