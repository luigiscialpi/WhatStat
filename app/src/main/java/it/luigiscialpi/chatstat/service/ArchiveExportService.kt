package it.luigiscialpi.chatstat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import it.luigiscialpi.chatstat.MainActivity
import it.luigiscialpi.chatstat.R
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJobState
import it.luigiscialpi.chatstat.data.archive.ArchiveExportJobStatus
import it.luigiscialpi.chatstat.data.archive.ArchiveExportProgress
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStage
import it.luigiscialpi.chatstat.data.archive.ArchiveExportStatus
import it.luigiscialpi.chatstat.data.archive.ArchiveExporter
import it.luigiscialpi.chatstat.data.archive.ArchiveJobStore
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaPlanner
import it.luigiscialpi.chatstat.data.archive.ArchivePassphraseHolder
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeRole
import it.luigiscialpi.chatstat.data.archive.MediaPacker
import it.luigiscialpi.chatstat.data.archive.PcArchiveExportTarget
import it.luigiscialpi.chatstat.data.archive.PcArchiveTransferClient
import it.luigiscialpi.chatstat.data.archive.PhoneFolderExportTarget
import it.luigiscialpi.chatstat.data.archive.archiveVolumeFileName
import it.luigiscialpi.chatstat.data.archive.buildArchiveExportSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt

@AndroidEntryPoint
class ArchiveExportService : Service() {
    @Inject
    lateinit var archiveExporter: ArchiveExporter

    @Inject
    lateinit var archiveMediaPlanner: ArchiveMediaPlanner

    @Inject
    lateinit var archiveJobStore: ArchiveJobStore

    @Inject
    lateinit var mediaPacker: MediaPacker

    @Inject
    lateinit var pcArchiveTransferClient: PcArchiveTransferClient

    private val notificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var exportJob: Job? = null
    private var currentArchiveId: String? = null
    private var exportingToPhone = false
    private var userCancelled = false
    private var confirmationDeferred: CompletableDeferred<Boolean>? = null

    companion object {
        const val ACTION_START = "it.luigiscialpi.chatstat.action.ARCHIVE_EXPORT_START"
        const val ACTION_CONFIRM = "it.luigiscialpi.chatstat.action.ARCHIVE_EXPORT_CONFIRM"
        const val ACTION_CANCEL = "it.luigiscialpi.chatstat.action.ARCHIVE_EXPORT_CANCEL"
        const val EXTRA_ARCHIVE_ID = "archive_export_id"
        const val EXTRA_PORT = "archive_export_port"
        const val EXTRA_PAIRING_CODE = "archive_export_pairing_code"

        private const val CHANNEL_ID = SetupService.CHANNEL_ID
        private const val NOTIFICATION_ID = 1003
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
            ACTION_CONFIRM -> {
                confirmationDeferred?.complete(true)
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                if (confirmationDeferred != null) {
                    confirmationDeferred?.complete(false)
                } else if (exportingToPhone && exportJob?.isActive == true) {
                    userCancelled = true
                    exportJob?.cancel(CancellationException("Archive export cancelled by user"))
                }
                return START_NOT_STICKY
            }
            ACTION_START -> Unit
            else -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        if (exportJob?.isActive == true) return START_NOT_STICKY

        val archiveIdValue = intent.getStringExtra(EXTRA_ARCHIVE_ID)
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        val pairingCode = intent.getStringExtra(EXTRA_PAIRING_CODE)
        if (archiveIdValue.isNullOrBlank()) {
            ArchiveExportStatus.publish(
                ArchiveExportJobState.Failed(IOException("Archive export request is incomplete")),
            )
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val archiveId =
            try {
                UUID.fromString(archiveIdValue)
            } catch (e: IllegalArgumentException) {
                ArchiveExportStatus.publish(ArchiveExportJobState.Failed(IOException("Archive export ID is invalid", e)))
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        currentArchiveId = archiveIdValue
        startForeground(
            NOTIFICATION_ID,
            buildNotification(
                ArchiveExportProgress(
                    stage = ArchiveExportStage.PLANNING,
                    percent = null,
                ),
            ),
        )
        archiveJobStore.updateStatus(archiveId.toString(), ArchiveExportJobStatus.RUNNING)
        userCancelled = false
        exportingToPhone = archiveJobStore.load(archiveId.toString()).destinationTreeUri != null
        ArchiveExportStatus.publish(
            ArchiveExportJobState.Running(
                archiveId = archiveId,
                progress =
                    ArchiveExportProgress(
                        stage = ArchiveExportStage.PLANNING,
                        percent = null,
                        toPhone = exportingToPhone,
                    ),
            ),
        )

        exportJob =
            serviceScope.launch {
                val passphrase = ArchivePassphraseHolder.takeExport(archiveId.toString())
                try {
                    val job = archiveJobStore.load(archiveId.toString())
                    val folder = job.destinationTreeUri
                    val session =
                        if (folder == null) {
                            if (port <= 0 || pairingCode == null) {
                                throw IOException("Archive export connection details are incomplete")
                            }
                            pcArchiveTransferClient.openSession(port, pairingCode)
                        } else {
                            null
                        }
                    session.use {
                        val target =
                            session?.let(::PcArchiveExportTarget)
                                ?: PhoneFolderExportTarget(applicationContext, Uri.parse(requireNotNull(folder)))
                        val destinationFreeBytes = target.availableBytes()
                        val plan =
                            if (job.planReady) {
                                archiveJobStore.readPlan(job.archiveId)
                            } else {
                                val newPlan =
                                    archiveMediaPlanner.createPlan(
                                        source = job.source,
                                        chatIds = job.selectedChatIds.toSet(),
                                        mediaTypes = job.mediaTypes.toSet(),
                                        startTimeMs = job.startTimeMs,
                                        endTimeMs = job.endTimeMs,
                                        maxVolumeBytes = job.maxVolumeBytes,
                                        onProgress = { percent ->
                                            publishProgress(
                                                ArchiveExportProgress(
                                                    stage = ArchiveExportStage.PLANNING,
                                                    percent = percent,
                                                ),
                                            )
                                        },
                                    )
                                archiveJobStore.writePlan(job.archiveId, newPlan)
                                newPlan
                            }
                        if (job.completedVolumes.isEmpty()) {
                            val phoneSpace =
                                if (target.onPhone) archiveExporter.phoneExportSpace(target, job, plan) else null
                            val summary =
                                buildArchiveExportSummary(
                                    plan = plan,
                                    receiverFreeBytes = destinationFreeBytes,
                                    phoneSpace = phoneSpace,
                                )
                            val deferred = CompletableDeferred<Boolean>()
                            confirmationDeferred = deferred
                            notificationManager.notify(
                                NOTIFICATION_ID,
                                buildNotification(
                                    ArchiveExportProgress(
                                        stage = ArchiveExportStage.AWAITING_CONFIRMATION,
                                        percent = null,
                                        totalVolumes = plan.volumeCount,
                                    ),
                                ),
                            )
                            ArchiveExportStatus.publish(
                                ArchiveExportJobState.AwaitingConfirmation(
                                    archiveId = archiveId,
                                    summary = summary,
                                ),
                            )
                            val confirmed =
                                try {
                                    deferred.await()
                                } finally {
                                    confirmationDeferred = null
                                }
                            if (!confirmed) {
                                archiveJobStore.delete(archiveId.toString())
                                ArchiveExportStatus.publish(ArchiveExportJobState.Idle)
                                return@launch
                            }
                            if (plan.volumeCount > 0) {
                                publishProgress(
                                    ArchiveExportProgress(
                                        stage = ArchiveExportStage.MEDIA,
                                        percent = null,
                                        volumeIndex = 1,
                                        totalVolumes = plan.volumeCount,
                                    ),
                                )
                            }
                        }
                        val result =
                            archiveExporter.exportFullArchive(
                                target = target,
                                job = job,
                                plan = plan,
                                mediaPacker = mediaPacker,
                                jobStore = archiveJobStore,
                                passphrase = passphrase,
                                onProgress = ::publishProgress,
                            )
                        ArchiveExportStatus.publish(
                            ArchiveExportJobState.Completed(result),
                        )
                    }
                } catch (e: CancellationException) {
                    if (userCancelled) {
                        withContext(NonCancellable) {
                            cleanupCancelledPhoneExport(archiveIdValue, archiveId)
                        }
                        ArchiveExportStatus.reset()
                    } else {
                        archiveIdValue?.let {
                            archiveJobStore.updateStatus(it, ArchiveExportJobStatus.INTERRUPTED)
                        }
                        ArchiveExportStatus.publish(ArchiveExportJobState.Interrupted(archiveId))
                    }
                    throw e
                } catch (e: Exception) {
                    archiveJobStore.updateStatus(archiveId.toString(), ArchiveExportJobStatus.INTERRUPTED)
                    ArchiveExportStatus.publish(ArchiveExportJobState.Failed(e))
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
        currentArchiveId?.let {
            archiveJobStore.updateStatus(it, ArchiveExportJobStatus.INTERRUPTED)
        }
        handleArchiveExportTimeout(
            exportJob = exportJob,
            archiveId = currentArchiveId?.let { UUID.fromString(it) },
            removeForegroundNotification = { stopForeground(STOP_FOREGROUND_REMOVE) },
            stopService = ::stopSelf,
            startId = startId,
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        exportJob?.cancel()
        serviceScope.cancel()
        notificationManager.cancel(NOTIFICATION_ID)
    }

    private suspend fun cleanupCancelledPhoneExport(
        archiveIdValue: String,
        archiveId: UUID,
    ) {
        withContext(Dispatchers.IO) {
            val job = runCatching { archiveJobStore.load(archiveIdValue) }.getOrNull()
            val folder = job?.destinationTreeUri
            if (folder != null) {
                val target = PhoneFolderExportTarget(applicationContext, Uri.parse(folder))
                job.completedVolumes.forEach { volume ->
                    target.deleteVolume(volume.fileName)
                }
                target.deleteVolume(archiveVolumeFileName(archiveId, ArchiveVolumeRole.CORE, 0))
            }
            runCatching { archiveJobStore.delete(archiveIdValue) }
        }
    }

    private fun publishProgress(update: ArchiveExportProgress) {
        val archiveId = UUID.fromString(requireNotNull(currentArchiveId))
        val progress = update.copy(toPhone = exportingToPhone)
        ArchiveExportStatus.publish(
            ArchiveExportJobState.Running(
                archiveId = archiveId,
                progress = progress,
            ),
        )
        notificationManager.notify(NOTIFICATION_ID, buildNotification(progress))
    }

    private fun buildNotification(progress: ArchiveExportProgress): Notification {
        val text =
            when (progress.stage) {
                ArchiveExportStage.PLANNING ->
                    getString(R.string.archive_export_notification_planning)
                ArchiveExportStage.AWAITING_CONFIRMATION ->
                    getString(R.string.archive_export_notification_awaiting_confirmation)
                ArchiveExportStage.MEDIA ->
                    getString(
                        if (progress.toPhone) {
                            R.string.archive_export_notification_media_phone
                        } else {
                            R.string.archive_export_notification_media
                        },
                        progress.volumeIndex ?: 1,
                    )
                ArchiveExportStage.CORE_PREPARATION ->
                    getString(R.string.archive_export_notification_core_preparation)
                ArchiveExportStage.CORE ->
                    getString(
                        if (progress.toPhone) {
                            R.string.archive_export_notification_core_phone
                        } else {
                            R.string.archive_export_notification_core
                        },
                    )
                ArchiveExportStage.COMPLETE ->
                    getString(R.string.archive_export_notification_complete)
            }
        val pendingIntent =
            PendingIntent.getActivity(
                this,
                NOTIFICATION_ID,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                },
                PendingIntent.FLAG_IMMUTABLE,
            )
        val progressInt = progress.percent?.let { (it * 100).roundToInt().coerceIn(0, 100) } ?: 0

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.archive_export_notification_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setProgress(100, progressInt, progress.percent == null)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}

internal fun handleArchiveExportTimeout(
    exportJob: Job?,
    archiveId: UUID?,
    removeForegroundNotification: () -> Unit,
    stopService: (Int) -> Unit,
    startId: Int,
) {
    exportJob?.cancel(CancellationException("Archive export exceeded foreground service timeout"))
    if (archiveId != null) {
        ArchiveExportStatus.publish(ArchiveExportJobState.Interrupted(archiveId))
    }
    removeForegroundNotification()
    stopService(startId)
}
