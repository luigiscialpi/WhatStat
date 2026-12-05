package it.luigiscialpi.chatstat.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import it.luigiscialpi.chatstat.data.archive.ArchiveStreamFactory
import it.luigiscialpi.chatstat.data.archive.PlainArchiveStreamFactory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ArchiveModule {
    @Provides
    @Singleton
    fun provideArchiveStreamFactory(): ArchiveStreamFactory = PlainArchiveStreamFactory
}
