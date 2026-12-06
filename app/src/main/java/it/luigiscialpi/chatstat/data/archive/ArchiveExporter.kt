package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.os.StatFs
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Converted databases waiting to be written. Closing it deletes the temporary copies. */
class PreparedCoreArchive(
    val header: ArchiveHeader,
    val manifest: ArchiveManifest,
    val snapshot: ArchiveCoreSnapshot,
    private val workDirectory: File,
) : Closeable {
    override fun close() {
        workDirectory.deleteRecursively()
    }
}

data class ArchiveCoreExportResult(
    val manifest: ArchiveManifest,
    val transfer: PcArchiveTransferResult,
)

class ArchiveExportSpaceException(
    val onReceiver: Boolean,
    val requiredBytes: Long,
    val availableBytes: Long,
) : IOException(
        "Not enough free space on the ${if (onReceiver) "PC" else "phone"}: " +
            "required $requiredBytes bytes, available $availableBytes",
    )

/**
 * Core-only export (databases, avatars, preferences) to the desktop receiver.
 * Media volumes are not generated yet.
 *
 * The Root source database must not be in use while it is converted: the converter
 * checkpoints its WAL and fails if another connection keeps it busy.
 */
@Singleton
class ArchiveExporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val rootToLiteConverter: RootToLiteConverter,
        private val liteCoreExporter: LiteCoreExporter,
        private val coreBuilder: ArchiveCoreBuilder,
    ) {
        suspend fun sendCoreToPc(
            session: PcArchiveTransferClient.Session,
            source: ArchiveSource,
            onProgress: (Long) -> Unit = {},
        ): ArchiveCoreExportResult {
            // Fail on a wrong code or a full PC before the long database conversion.
            val receiverFreeBytes = session.checkReady()
            val requiredBytes = sourceBytes(source)
            if (receiverFreeBytes < requiredBytes) {
                throw ArchiveExportSpaceException(true, requiredBytes, receiverFreeBytes)
            }

            return prepareCore(source).use { core ->
                val transfer =
                    session.sendVolume(core.header, onProgress) { output ->
                        writeCore(core, output)
                    }
                ArchiveCoreExportResult(core.manifest, transfer)
            }
        }

        suspend fun prepareCore(source: ArchiveSource): PreparedCoreArchive =
            withContext(Dispatchers.IO) {
                requirePhoneSpace(sourceBytes(source))

                val archiveId = UUID.randomUUID()
                val createdAtMs = System.currentTimeMillis()
                val workDirectory = File(context.cacheDir, "$WORK_DIRECTORY_PREFIX$archiveId")
                try {
                    val snapshot = createSnapshot(source, workDirectory, createdAtMs)
                    PreparedCoreArchive(
                        header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, archiveId),
                        manifest = createManifest(archiveId, createdAtMs, source, snapshot),
                        snapshot = snapshot,
                        workDirectory = workDirectory,
                    )
                } catch (e: Exception) {
                    workDirectory.deleteRecursively()
                    throw e
                }
            }

        /** Writes the complete `.chatstat` core volume and closes [output]'s ZIP layer. */
        suspend fun writeCore(
            core: PreparedCoreArchive,
            output: OutputStream,
        ) {
            coreBuilder.write(output, core.header, core.manifest, core.snapshot)
        }

        private suspend fun createSnapshot(
            source: ArchiveSource,
            workDirectory: File,
            createdAtMs: Long,
        ): ArchiveCoreSnapshot =
            when (source) {
                ArchiveSource.ROOT ->
                    rootToLiteConverter.convert(
                        sourceMsgstoreDb = File(context.filesDir, ROOT_MSGSTORE),
                        sourceWaDb = File(context.filesDir, ROOT_WA_DB).takeIf { it.isFile && it.length() > 0L },
                        outputDirectory = workDirectory,
                        exportTimestampMs = createdAtMs,
                    )
                ArchiveSource.LITE -> liteCoreExporter.export(workDirectory)
            }

        private fun createManifest(
            archiveId: UUID,
            createdAtMs: Long,
            source: ArchiveSource,
            snapshot: ArchiveCoreSnapshot,
        ): ArchiveManifest =
            ArchiveManifest(
                formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                archiveId = archiveId.toString(),
                createdAtMs = createdAtMs,
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                source = source,
                liteSchemaVersion = LITE_SCHEMA_VERSION,
                counts = snapshot.counts,
                // The core cannot contain its own final size.
                volumes =
                    listOf(
                        ArchiveVolumeInfo(
                            role = ArchiveVolumeRole.CORE,
                            index = 0,
                            fileName = "chatstat-$archiveId-core.chatstat",
                            bytes = 0L,
                        ),
                    ),
                warnings = (snapshot.warnings + WARNING_MEDIA_NOT_INCLUDED).distinct(),
            )

        private fun sourceBytes(source: ArchiveSource): Long {
            val names =
                when (source) {
                    ArchiveSource.ROOT -> listOf(ROOT_MSGSTORE, ROOT_WA_DB)
                    ArchiveSource.LITE -> listOf(LITE_MSGSTORE, LITE_WA_DB)
                }
            return names.sumOf { name ->
                File(context.filesDir, name).length() + File(context.filesDir, "$name-wal").length()
            }
        }

        /** The converted copy plus the temporary file used by VACUUM. */
        private fun requirePhoneSpace(sourceBytes: Long) {
            val requiredBytes = sourceBytes * 2 + PHONE_RESERVE_BYTES
            val availableBytes = StatFs(context.cacheDir.absolutePath).availableBytes
            if (availableBytes < requiredBytes) {
                throw ArchiveExportSpaceException(false, requiredBytes, availableBytes)
            }
        }

        private companion object {
            const val ROOT_MSGSTORE = "msgstore.db"
            const val ROOT_WA_DB = "wa.db"
            const val LITE_MSGSTORE = "lite_msgstore.db"
            const val LITE_WA_DB = "lite_wa.db"
            const val WORK_DIRECTORY_PREFIX = "archive-export-"
            const val LITE_SCHEMA_VERSION = 1
            const val PHONE_RESERVE_BYTES = 32L * 1024L * 1024L
            const val WARNING_MEDIA_NOT_INCLUDED = "Media files are not included in this archive"
        }
    }
