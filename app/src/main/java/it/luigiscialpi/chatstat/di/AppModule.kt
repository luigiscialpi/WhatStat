package it.luigiscialpi.chatstat.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import it.luigiscialpi.chatstat.data.cache.CacheManager
import it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider
import it.luigiscialpi.chatstat.data.db.WhatsAppDatabase
import it.luigiscialpi.chatstat.data.db.dao.ChatDao
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun provideWhatsAppDatabase(
        @ApplicationContext context: Context,
        telemetryRepository: it.luigiscialpi.chatstat.telemetry.TelemetryRepository,
    ): WhatsAppDatabase = WhatsAppDatabase(context, telemetryRepository)

    @Provides
    @Singleton
    fun provideActiveDatabaseProvider(
        whatsAppDatabase: WhatsAppDatabase,
        liteDatabase: LiteDatabase,
        @ApplicationContext context: Context,
    ): ActiveDatabaseProvider = ActiveDatabaseProvider(whatsAppDatabase, liteDatabase, context)

    @Provides
    @Singleton
    fun provideMessageDao(database: ActiveDatabaseProvider): MessageDao = MessageDao(database)

    @Provides
    @Singleton
    fun provideChatDao(database: ActiveDatabaseProvider): ChatDao = ChatDao(database)

    @Provides
    @Singleton
    fun provideContactDao(database: ActiveDatabaseProvider): ContactDao = ContactDao(database)

    @Provides
    @Singleton
    fun provideAnalyticsRepository(
        messageDao: MessageDao,
        chatDao: ChatDao,
        contactDao: ContactDao,
        cacheManager: CacheManager,
        liteDatabase: it.luigiscialpi.chatstat.data.lite.LiteDatabase,
        activeDatabaseProvider: ActiveDatabaseProvider,
        liteModeManager: it.luigiscialpi.chatstat.data.lite.LiteModeManager,
        filterStateHolder: it.luigiscialpi.chatstat.ui.state.FilterStateHolder,
        @ApplicationContext context: Context,
        telemetryRepository: it.luigiscialpi.chatstat.telemetry.TelemetryRepository,
    ): AnalyticsRepository =
        AnalyticsRepository(
            messageDao,
            chatDao,
            contactDao,
            cacheManager,
            liteDatabase,
            activeDatabaseProvider,
            liteModeManager,
            filterStateHolder,
            context,
            telemetryRepository,
        )
}
