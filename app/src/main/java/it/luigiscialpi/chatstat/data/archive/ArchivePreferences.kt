package it.luigiscialpi.chatstat.data.archive

import kotlinx.serialization.Serializable

@Serializable
data class ArchivedBadgeUnlocks(
    val root: ArchivedBadgeUnlockState,
    val lite: ArchivedBadgeUnlockState,
)

@Serializable
data class ArchivedBadgeUnlockState(
    val initialized: Boolean,
    val unlockedIds: Set<String>,
)

@Serializable
data class ArchivedSenderColorOverrides(
    val overrides: Map<String, Int>,
)
