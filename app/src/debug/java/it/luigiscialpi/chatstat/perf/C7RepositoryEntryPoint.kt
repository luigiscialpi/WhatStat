package it.luigiscialpi.chatstat.perf

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider
import it.luigiscialpi.chatstat.data.db.WhatsAppDatabase
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.ui.state.FilterStateHolder

@EntryPoint
@InstallIn(SingletonComponent::class)
interface C7RepositoryEntryPoint {
    fun activeDatabaseProvider(): ActiveDatabaseProvider

    fun whatsAppDatabase(): WhatsAppDatabase

    fun analyticsRepository(): AnalyticsRepository

    fun contactDao(): ContactDao

    fun filterStateHolder(): FilterStateHolder

    fun messageDao(): MessageDao
}
