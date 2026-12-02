package it.luigiscialpi.chatstat.service

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import it.luigiscialpi.chatstat.ui.feedback.FeedbackNotificationHelper
import it.luigiscialpi.chatstat.util.DebugLogManager
import javax.inject.Inject

@AndroidEntryPoint
class ChatStatFirebaseMessagingService : FirebaseMessagingService() {
    @Inject
    lateinit var notificationHelper: FeedbackNotificationHelper

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        DebugLogManager.log("ChatStatFirebaseMessagingService.onNewToken | token=${token.take(10)}...")
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        DebugLogManager.log(
            "ChatStatFirebaseMessagingService.onMessageReceived | from=${remoteMessage.from} data=${remoteMessage.data}",
        )
        // Se la notifica riguarda un feedback reply o contiene il payload appropriato
        notificationHelper.showReplyNotification()
    }
}
