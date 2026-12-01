package it.luigiscialpi.chatstat.update

sealed interface ForceUpdateState {
    data object Idle : ForceUpdateState

    data class Required(val customMessage: String) : ForceUpdateState
}
