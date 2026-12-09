package it.luigiscialpi.chatstat.perf

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaPlanner
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.root.RootMediaInventory

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PlanningEntryPoint {
    fun archiveMediaPlanner(): ArchiveMediaPlanner

    fun analyticsRepository(): AnalyticsRepository

    fun rootMediaInventory(): RootMediaInventory
}
