package it.luigiscialpi.chatstat.ui.screen.history

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.root.FileExtractor
import it.luigiscialpi.chatstat.domain.model.GroupEvent
import it.luigiscialpi.chatstat.domain.model.GroupEventUiModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class GroupHistoryViewModel
    @Inject
    constructor(
        private val analyticsRepository: AnalyticsRepository,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        private val _uiState = MutableStateFlow<HistoryUiState>(HistoryUiState.Loading)
        val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()

        private val _chatContextName = MutableStateFlow<String?>(null)
        val chatContextName: StateFlow<String?> = _chatContextName.asStateFlow()

        private val _chatContextAvatarPath = MutableStateFlow<String?>(null)
        val chatContextAvatarPath: StateFlow<String?> = _chatContextAvatarPath.asStateFlow()

        private val avatarDir: File by lazy { File(context.filesDir, FileExtractor.AVATAR_DIR_DEST) }

        private val dateFormatter = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
        private val timeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())

        fun loadHistory(chatId: Long) {
            viewModelScope.launch {
                _uiState.value = HistoryUiState.Loading

                try {
                    val chatInfo = analyticsRepository.getChatContextInfo(chatId)
                    _chatContextName.value = chatInfo.displayName
                    _chatContextAvatarPath.value = getAvatarPath(chatInfo.jid)

                    val events = analyticsRepository.getGroupHistory(chatId)

                    // Ricava il JID e il LID dell'utente corrente (auto-discovery)
                    val myJid = analyticsRepository.getMyJid()
                    val myLid = analyticsRepository.getMyLid()

                    // Raccogli tutti i JID unici per risolverli in batch
                    val jidsToResolve = mutableSetOf<String>()
                    events.forEach { event ->
                        when (event) {
                            is GroupEvent.ParticipantAction -> {
                                jidsToResolve.add(event.userJid)
                                event.adminJid?.let { jidsToResolve.add(it) }
                            }
                            is GroupEvent.NameChange -> {
                                jidsToResolve.add(event.userJid)
                            }
                            is GroupEvent.DescriptionChange -> {
                                jidsToResolve.add(event.userJid)
                            }
                        }
                    }

                    val resolvedNames = analyticsRepository.resolveContactNames(jidsToResolve.toList())

                    val uiModels =
                        events.map { event ->
                            val date = Date(event.timestamp)
                            val formattedDate = dateFormatter.format(date)
                            val formattedTime = timeFormatter.format(date)

                            when (event) {
                                is GroupEvent.ParticipantAction -> {
                                    val isMe =
                                        event.userJid == "me@s.whatsapp.net" ||
                                            event.userJid == myJid ||
                                            (myLid != null && event.userJid == myLid)
                                    val rawName = resolvedNames[event.userJid]
                                    val userName =
                                        when {
                                            isMe -> "Tu"
                                            rawName != null -> rawName
                                            else -> "Sconosciuto"
                                        }

                                    val primaryText =
                                        when (event.actionType) {
                                            1 -> if (isMe) "Sei stato aggiunto" else "$userName è stato aggiunto"
                                            2 -> if (isMe) "Sei stato rimosso" else "$userName è stato rimosso"
                                            3 -> if (isMe) "Ora è un amministratore" else "$userName è ora un amministratore"
                                            4 -> if (isMe) "Non è più un amministratore" else "$userName non è più un amministratore"
                                            5 -> if (isMe) "È entrato nel gruppo" else "$userName è entrato nel gruppo"
                                            6 -> if (isMe) "Ha abbandonato il gruppo" else "$userName ha abbandonato il gruppo"
                                            else -> "Azione partecipante: $userName"
                                        }
                                    GroupEventUiModel(
                                        event = event,
                                        userJid = event.userJid,
                                        userName = userName,
                                        isMe = isMe,
                                        isLeftAligned = false,
                                        // Azioni partecipanti a destra
                                        primaryText = primaryText,
                                        secondaryText = null,
                                        avatarPath = if (isMe) getAvatarPath("me@s.whatsapp.net") else getAvatarPath(event.userJid),
                                        formattedDate = formattedDate,
                                        formattedTime = formattedTime,
                                    )
                                }
                                is GroupEvent.NameChange -> {
                                    val isMe =
                                        event.userJid == "me@s.whatsapp.net" ||
                                            event.userJid == myJid ||
                                            (myLid != null && event.userJid == myLid)
                                    val rawName = resolvedNames[event.userJid]
                                    val userName =
                                        when {
                                            isMe -> "Tu"
                                            rawName != null -> rawName
                                            else -> "Sconosciuto"
                                        }
                                    GroupEventUiModel(
                                        event = event,
                                        userJid = event.userJid,
                                        userName = userName,
                                        isMe = isMe,
                                        isLeftAligned = true,
                                        // Info gruppo a sinistra
                                        primaryText = "",
                                        // Lasciamo solo il nuovo nome sotto
                                        secondaryText = event.newName,
                                        avatarPath = if (isMe) getAvatarPath("me@s.whatsapp.net") else getAvatarPath(event.userJid),
                                        formattedDate = formattedDate,
                                        formattedTime = formattedTime,
                                    )
                                }
                                is GroupEvent.DescriptionChange -> {
                                    val isMe =
                                        event.userJid == "me@s.whatsapp.net" ||
                                            event.userJid == myJid ||
                                            (myLid != null && event.userJid == myLid)
                                    val rawName = resolvedNames[event.userJid]
                                    val userName =
                                        when {
                                            isMe -> "Tu"
                                            rawName != null -> rawName
                                            else -> "Sconosciuto"
                                        }
                                    GroupEventUiModel(
                                        event = event,
                                        userJid = event.userJid,
                                        userName = userName,
                                        isMe = isMe,
                                        // Spostato a sinistra
                                        isLeftAligned = true,
                                        // Rimosso come richiesto (basta il colore giallo)
                                        primaryText = "",
                                        secondaryText = event.newDescription,
                                        avatarPath = if (isMe) getAvatarPath("me@s.whatsapp.net") else getAvatarPath(event.userJid),
                                        formattedDate = formattedDate,
                                        formattedTime = formattedTime,
                                        isDescriptionChange = true,
                                    )
                                }
                            }
                        }

                    _uiState.value = HistoryUiState.Success(uiModels)
                } catch (e: Exception) {
                    _uiState.value = HistoryUiState.Error(e.message ?: context.getString(R.string.error_unknown_simple))
                }
            }
        }

        private fun getAvatarPath(jid: String): String? {
            if (!avatarDir.exists()) return null
            if (jid == "me@s.whatsapp.net") {
                val me = File(avatarDir, "me.jpg")
                return if (me.exists()) me.absolutePath else null
            }
            val f = File(avatarDir, "$jid.jpg")
            return if (f.exists()) f.absolutePath else null
        }

        sealed class HistoryUiState {
            object Loading : HistoryUiState()

            data class Success(val events: List<GroupEventUiModel>) : HistoryUiState()

            data class Error(val message: String) : HistoryUiState()
        }
    }
