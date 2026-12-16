package it.luigiscialpi.chatstat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import it.luigiscialpi.chatstat.MainActivity
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveImportCancelledException
import it.luigiscialpi.chatstat.data.archive.ArchiveImportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveImportProgress
import it.luigiscialpi.chatstat.data.archive.ArchiveImportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveImportStatus
import it.luigiscialpi.chatstat.data.archive.ArchiveImporter
import it.luigiscialpi.chatstat.data.archive.ArchivePassphraseHolder
import it.luigiscialpi.chatstat.data.archive.InvalidArchiveFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt

@AndroidEntryPoint
class ArchiveImportService : Service() {
    @Inject
    lateinit var archiveImporter: ArchiveImporter

    private val notificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var importJob: Job? = null
    private var importingFromPhone = false
    private var userCancelled = false

    companion object {
        const val ACTION_START = "it.luigiscialpi.chatstat.action.ARCHIVE_IMPORT_START"
        const val ACTION_CANCEL = "it.luigiscialpi.chatstat.action.ARCHIVE_IMPORT_CANCEL"
        const val EXTRA_URIS = "archive_import_uris"
        const val EXTRA_ARCHIVE_ID = "archive_import_id"
        const val EXTRA_REPLACE_LITE = "archive_import_replace_lite"
        const val EXTRA_CHOOSE_SELECTION = "archive_import_choose_selection"
        const val EXTRA_TOTAL_VOLUMES = "archive_import_total_volumes"
        const val EXTRA_PC_PORT = "archive_import_pc_port"
        const val EXTRA_PC_PAIRING_CODE = "archive_import_pc_pairing_code"

        private const val CHANNEL_ID = SetupService.CHANNEL_ID
        private const val NOTIFICATION_ID = 1004
        private const val TAG = "ArchiveImportService"
    }

    override fun onCreate() {
        super.onCreate()
        if (notificationManager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.setup_service_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.setup_service_channel_desc)
                }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                if (ArchiveImportStatus.cancelDecisions() ||
                    ArchiveImportStatus.cancelSelection() ||
                    ArchiveImportStatus.cancelOwnerSelection()
                ) {
                    return START_NOT_STICKY
                }
                if (importingFromPhone && importJob?.isActive == true) {
                    userCancelled = true
                    importJob?.cancel(CancellationException("Archive import cancelled by user"))
                }
                return START_NOT_STICKY
            }
            ACTION_START -> Unit
            else -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        if (importJob?.isActive == true) return START_NOT_STICKY

        val uriStrings = intent.getStringArrayListExtra(EXTRA_URIS)
        val archiveIdValue = intent.getStringExtra(EXTRA_ARCHIVE_ID)
        val pcPort = intent.getIntExtra(EXTRA_PC_PORT, 0)
        val pcPairingCode = intent.getStringExtra(EXTRA_PC_PAIRING_CODE)
        val hasUris = !uriStrings.isNullOrEmpty()
        val hasPcExtras = intent.hasExtra(EXTRA_PC_PORT) || intent.hasExtra(EXTRA_PC_PAIRING_CODE)
        val validPcSession = pcPort in 1..65535 && pcPairingCode?.matches(Regex("\\d{8}")) == true
        if (archiveIdValue.isNullOrBlank() ||
            hasUris == validPcSession ||
            (hasPcExtras && !validPcSession)
        ) {
            ArchiveImportStatus.publish(
                ArchiveImportJobState.Failed(InvalidArchiveFile("Archive import request is incomplete")),
            )
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val archiveId =
            try {
                UUID.fromString(archiveIdValue)
            } catch (e: IllegalArgumentException) {
                ArchiveImportStatus.publish(
                    ArchiveImportJobState.Failed(InvalidArchiveFile("Archive import request contains an invalid ID", e)),
                )
                stopSelfResult(startId)
                return START_NOT_STICKY
            }

        val replaceExistingLite = intent.getBooleanExtra(EXTRA_REPLACE_LITE, false)
        val chooseSelection = intent.getBooleanExtra(EXTRA_CHOOSE_SELECTION, false)
        val totalVolumes =
            intent.getIntExtra(EXTRA_TOTAL_VOLUMES, uriStrings?.size ?: 0)
                .coerceAtLeast(0)
        importingFromPhone = hasUris
        userCancelled = false
        startForeground(
            NOTIFICATION_ID,
            buildNotification(
                ArchiveImportProgress(
                    percent = null,
                    stage = ArchiveImportStage.SCANNING,
                    totalVolumes = totalVolumes,
                    fromPhone = hasUris,
                ),
            ),
        )
        ArchiveImportStatus.publish(
            ArchiveImportJobState.Running(
                archiveId = archiveId,
                progress =
                    ArchiveImportProgress(
                        percent = null,
                        stage = ArchiveImportStage.SCANNING,
                        totalVolumes = totalVolumes,
                        fromPhone = hasUris,
                    ),
            ),
        )
        importJob =
            serviceScope.launch {
                val passphrase = ArchivePassphraseHolder.takeImport(archiveId.toString())
                try {
                    val groups =
                        if (hasUris) {
                            archiveImporter.scan(requireNotNull(uriStrings).map(Uri::parse))
                        } else {
                            archiveImporter.scanPc(pcPort, requireNotNull(pcPairingCode))
                        }
                    val group =
                        groups.singleOrNull { it.archiveId == archiveId }
                            ?: throw InvalidArchiveFile("Selected archive group was not found")
                    val result =
                        archiveImporter.importGroup(
                            group = group,
                            replaceExistingLite = replaceExistingLite,
                            passphrase = passphrase,
                            resolveChatDecisions = { prompt ->
                                notificationManager.notify(NOTIFICATION_ID, buildWaitingNotification())
                                ArchiveImportStatus.awaitDecisions(prompt)
                            },
                            selectionResolver =
                                if (chooseSelection) {
                                    { prompt ->
                                        notificationManager.notify(NOTIFICATION_ID, buildWaitingNotification())
                                        ArchiveImportStatus.awaitSelection(prompt)
                                    }
                                } else {
                                    null
                                },
                            ownerSelectionResolver = { prompt ->
                                notificationManager.notify(NOTIFICATION_ID, buildWaitingNotification())
                                ArchiveImportStatus.awaitOwnerSelection(prompt)
                            },
                            onProgress = { progress -> publishProgress(archiveId, progress) },
                        )
                    ArchiveImportStatus.publish(ArchiveImportJobState.Completed(result))
                } catch (e: ArchiveImportCancelledException) {
                    ArchiveImportStatus.reset()
                } catch (e: CancellationException) {
                    if (userCancelled) {
                        ArchiveImportStatus.reset()
                    } else {
                        ArchiveImportStatus.publish(
                            ArchiveImportJobState.Failed(IOException("Archive import was cancelled", e)),
                        )
                    }
                    throw e
                } catch (e: Exception) {
                    val frames =
                        e.stackTrace.take(4).joinToString("|") {
                            "${it.className}.${it.methodName}:${it.lineNumber}"
                        }
                    val cause = e.cause?.javaClass?.simpleName ?: "none"
                    Log.e(TAG, "archive_import_failed type=${e.javaClass.simpleName} cause=$cause frames=$frames")
                    ArchiveImportStatus.publish(ArchiveImportJobState.Failed(e))
                } finally {
                    passphrase?.fill('\u0000')
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                }
            }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        handleArchiveImportTimeout(
            importJob = importJob,
            startId = startId,
            removeForegroundNotification = { stopForeground(STOP_FOREGROUND_REMOVE) },
            stopService = ::stopSelf,
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        importJob?.cancel()
        serviceScope.cancel()
        notificationManager.cancel(NOTIFICATION_ID)
    }

    private fun publishProgress(
        archiveId: UUID,
        update: ArchiveImportProgress,
    ) {
        val progress = update.copy(fromPhone = importingFromPhone)
        ArchiveImportStatus.publish(
            ArchiveImportJobState.Running(
                archiveId = archiveId,
                progress = progress,
            ),
        )
        notificationManager.notify(NOTIFICATION_ID, buildNotification(progress))
    }

    private fun buildNotification(progress: ArchiveImportProgress): Notification {
        val text =
            when {
                progress.stage == ArchiveImportStage.SCANNING ->
                    getString(R.string.archive_import_notification_scanning)
                progress.stage == ArchiveImportStage.CORE ->
                    getString(R.string.archive_import_notification_core)
                progress.stage == ArchiveImportStage.MEDIA && progress.currentVolumeIndex != null ->
                    getString(R.string.archive_import_notification_media, progress.currentVolumeIndex)
                else -> getString(R.string.archive_import_notification_starting)
            }
        val progressInt = progress.percent?.let { (it * 100).roundToInt().coerceIn(0, 100) } ?: 0
        return notificationBuilder(text)
            .setProgress(100, progressInt, progress.percent == null)
            .build()
    }

    private fun buildWaitingNotification(): Notification =
        notificationBuilder(getString(R.string.archive_import_notification_waiting))
            .setProgress(0, 0, false)
            .build()

    private fun notificationBuilder(text: String): NotificationCompat.Builder {
        val pendingIntent =
            PendingIntent.getActivity(
                this,
                1004,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                },
                PendingIntent.FLAG_IMMUTABLE,
            )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.archive_import_notification_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
    }
}

internal fun handleArchiveImportTimeout(
    importJob: Job?,
    startId: Int,
    removeForegroundNotification: () -> Unit,
    stopService: (Int) -> Unit,
) {
    importJob?.cancel(CancellationException("Archive import exceeded foreground service timeout"))
    removeForegroundNotification()
    stopService(startId)
}
