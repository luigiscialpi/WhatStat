package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.topjohnwu.superuser.Shell
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.ChatDao
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.db.model.ChatListItem
import it.luigiscialpi.chatstat.data.db.model.MediaStat
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArchiveMediaPlanner
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val liteDatabase: LiteDatabase,
        private val analyticsRepository: AnalyticsRepository,
    ) {
        suspend fun availableSources(): List<ArchiveSource> =
            withContext(Dispatchers.IO) {
                buildList {
                    if (File(context.filesDir, ROOT_MSGSTORE).isFile) add(ArchiveSource.ROOT)
                    if (liteDatabase.hasChatData()) add(ArchiveSource.LITE)
                }
            }

        suspend fun getChats(source: ArchiveSource): List<ChatListItem> =
            withContext(Dispatchers.IO) {
                withSourceDatabase(source) { database ->
                    val chats = ChatDao(database).getChatList()
                    val names = ContactDao(database).resolveContactNames(chats.map { it.jid }.distinct())
                    chats.map { chat ->
                        chat.copy(displayName = names[chat.jid] ?: chat.displayName)
                    }
                }
            }

        suspend fun createPlan(
            source: ArchiveSource,
            chatIds: Set<Long>,
            mediaTypes: Set<ArchiveMediaType>,
            startTimeMs: Long?,
            endTimeMs: Long?,
            maxVolumeBytes: Long,
            onProgress: (Float) -> Unit = {},
        ): ArchiveMediaPlan =
            withContext(Dispatchers.IO) {
                require(startTimeMs == null || endTimeMs == null || startTimeMs <= endTimeMs) {
                    "Media start time must not be after end time"
                }

                if (chatIds.isEmpty() || mediaTypes.isEmpty()) {
                    onProgress(1f)
                    return@withContext ArchiveMediaPlan(emptyList(), 0)
                }

                onProgress(0.05f)
                val sortedChatIds = chatIds.sorted()
                val rawMedia =
                    withSourceDatabase(source) { database ->
                        val messageDao = MessageDao(database)
                        val allMedia =
                            messageDao.getMediaFiles(
                                chatId = null,
                                startTime = startTimeMs,
                                endTime = endTimeMs,
                                includeStickers = true,
                                includeAllMediaTypes = true,
                            )
                        val selectedChatIds = sortedChatIds.toSet()
                        allMedia.filter { it.chatRowId in selectedChatIds }
                    }.filter { ArchiveMediaPlanBuilder.mediaType(it) in mediaTypes }
                onProgress(0.70f)

                if (rawMedia.isEmpty()) {
                    onProgress(1f)
                    return@withContext ArchiveMediaPlan(emptyList(), 0)
                }

                val resolvedMedia =
                    analyticsRepository.resolveArchiveMediaFiles(
                        rawList = rawMedia,
                        isLiteMode = source == ArchiveSource.LITE,
                    )
                onProgress(0.80f)
                val resolvedKeys = resolvedMedia.mapTo(mutableSetOf()) { it.archiveKey() }
                var missingCount = rawMedia.count { it.archiveKey() !in resolvedKeys }
                val mediaRoot = File(liteDatabase.filesDir, LITE_MEDIA_DIRECTORY).canonicalFile
                val metadata =
                    if (source == ArchiveSource.ROOT) {
                        rootMetadata(resolvedMedia, onProgress)
                    } else {
                        emptyMap()
                    }
                onProgress(0.95f)
                val candidates =
                    resolvedMedia.mapNotNull { media ->
                        val sourceInfo =
                            if (source == ArchiveSource.ROOT) {
                                metadata[media.filePath]
                            } else {
                                liteSourceInfo(media.filePath, mediaRoot)
                            }
                        if (sourceInfo == null) {
                            missingCount++
                            return@mapNotNull null
                        }

                        val entryName =
                            try {
                                archiveEntryName(media, source, mediaRoot)
                            } catch (_: IllegalArgumentException) {
                                missingCount++
                                return@mapNotNull null
                            }
                        ArchiveMediaCandidate(
                            media = media,
                            entryName = entryName,
                            sourceSizeBytes = sourceInfo.sourceSizeBytes,
                            sourceModifiedAtMs = sourceInfo.sourceModifiedAtMs,
                            sizeBytes = sourceInfo.mediaSizeBytes,
                        )
                    }

                val plan =
                    ArchiveMediaPlanBuilder.build(
                        candidates = candidates,
                        maxVolumeBytes = maxVolumeBytes,
                        missingMediaCount = missingCount,
                    )
                onProgress(1f)
                plan
            }

        private inline fun <T> withSourceDatabase(
            source: ArchiveSource,
            block: (DatabaseProvider) -> T,
        ): T =
            when (source) {
                ArchiveSource.ROOT -> {
                    val msgstore = File(context.filesDir, ROOT_MSGSTORE)
                    if (!msgstore.isFile) throw IOException("Root message database is missing")
                    val msgDb =
                        SQLiteDatabase.openDatabase(
                            msgstore.absolutePath,
                            null,
                            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                        )
                    val waFile = File(context.filesDir, ROOT_WA_DB)
                    val waDb =
                        if (waFile.isFile) {
                            SQLiteDatabase.openDatabase(
                                waFile.absolutePath,
                                null,
                                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                            )
                        } else {
                            null
                        }
                    try {
                        block(
                            object : DatabaseProvider {
                                override fun getMsgDb() = msgDb

                                override fun getWaDb() = waDb

                                override fun isOpen() = msgDb.isOpen
                            },
                        )
                    } finally {
                        msgDb.close()
                        waDb?.close()
                    }
                }
                ArchiveSource.LITE -> {
                    val msgDb = liteDatabase.getOrCreate()
                    val waDb = liteDatabase.getWaDb()
                    block(
                        object : DatabaseProvider {
                            override fun getMsgDb() = msgDb

                            override fun getWaDb() = waDb

                            override fun isOpen() = msgDb.isOpen
                        },
                    )
                }
            }

        private fun rootMetadata(
            media: List<MediaStat>,
            onProgress: (Float) -> Unit,
        ): Map<String, MediaSourceInfo> {
            val paths = media.map { it.filePath }.distinct()
            val result = mutableMapOf<String, MediaSourceInfo>()
            val batches = paths.chunked(ROOT_STAT_BATCH_SIZE)
            batches.forEachIndexed { batchIndex, batch ->
                val command =
                    batch.joinToString("; ") { path ->
                        "if [ -f ${shellQuote(path)} ]; then stat -c '%s %Y' ${shellQuote(path)}; else printf 'missing\\n'; fi"
                    }
                val shellResult = Shell.cmd(command).exec()
                if (!shellResult.isSuccess && shellResult.out.isEmpty()) {
                    throw IOException("Unable to inspect Root media files")
                }
                if (shellResult.out.size != batch.size) {
                    throw IOException("Root media metadata response was incomplete")
                }
                batch.zip(shellResult.out).forEach { (path, line) ->
                    val values = line.trim().split(WHITESPACE, limit = 2)
                    val size = values.firstOrNull()?.toLongOrNull() ?: return@forEach
                    val modifiedSeconds = values.getOrNull(1)?.toLongOrNull() ?: return@forEach
                    result[path] =
                        MediaSourceInfo(
                            mediaSizeBytes = size,
                            sourceSizeBytes = size,
                            sourceModifiedAtMs = modifiedSeconds * MILLIS_PER_SECOND,
                        )
                }
                onProgress(
                    0.80f +
                        0.15f *
                        ((batchIndex + 1).toFloat() / batches.size.coerceAtLeast(1).toFloat()),
                )
            }
            return result
        }

        private fun liteSourceInfo(
            sourcePath: String,
            mediaRoot: File,
        ): MediaSourceInfo? {
            if (sourcePath.startsWith(ZIP_SCHEME)) {
                val zipUri = decodeLiteZipMediaUri(sourcePath) ?: return null
                val zipFile = resolveLiteZipFile(mediaRoot, zipUri.archivePath) ?: return null
                if (!zipFile.isFile) return null
                return ZipFile(zipFile).use { zip ->
                    val entry = zip.getEntry(zipUri.entryName) ?: return@use null
                    if (entry.isDirectory || entry.size < 0L) return@use null
                    MediaSourceInfo(
                        mediaSizeBytes = entry.size,
                        sourceSizeBytes = zipFile.length(),
                        sourceModifiedAtMs = zipFile.lastModified(),
                    )
                }
            }

            val file =
                if (sourcePath.startsWith("/")) {
                    File(sourcePath).canonicalFile
                } else {
                    File(mediaRoot, sourcePath).canonicalFile
                }
            if (!file.isFile || !file.isWithin(mediaRoot)) return null
            return MediaSourceInfo(
                mediaSizeBytes = file.length(),
                sourceSizeBytes = file.length(),
                sourceModifiedAtMs = file.lastModified(),
            )
        }

        private fun archiveEntryName(
            media: MediaStat,
            source: ArchiveSource,
            mediaRoot: File,
        ): String =
            when (source) {
                ArchiveSource.ROOT -> {
                    val path = media.originalFilePath.replace('\\', '/')
                    val mediaIndex = path.indexOf(MEDIA_PATH_COMPONENT)
                    if (mediaIndex < 0) throw IllegalArgumentException("Media path is outside WhatsApp Media")
                    path.substring(mediaIndex)
                }
                ArchiveSource.LITE -> {
                    if (media.originalFilePath.startsWith(ZIP_SCHEME)) {
                        decodeLiteZipMediaUri(media.originalFilePath)?.entryName
                            ?: throw IllegalArgumentException("Lite ZIP media path is invalid")
                    } else {
                        val file = File(media.filePath).canonicalFile
                        if (!file.isWithin(mediaRoot)) {
                            throw IllegalArgumentException("Lite media path is outside Lite storage")
                        }
                        file.relativeTo(mediaRoot).invariantSeparatorsPath
                    }
                }
            }

        private fun File.isWithin(root: File): Boolean {
            val rootPath = root.canonicalPath
            return path.startsWith(rootPath + File.separator)
        }

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        private fun MediaStat.archiveKey() = "$mediaTable:$mediaRowId:$messageRowId"

        private data class MediaSourceInfo(
            val mediaSizeBytes: Long,
            val sourceSizeBytes: Long,
            val sourceModifiedAtMs: Long,
        )

        private companion object {
            const val ROOT_MSGSTORE = "msgstore.db"
            const val ROOT_WA_DB = "wa.db"
            const val LITE_MEDIA_DIRECTORY = "lite_media"
            const val ZIP_SCHEME = "zip://"
            const val MEDIA_PATH_COMPONENT = "Media/"
            const val ROOT_STAT_BATCH_SIZE = 200
            const val MILLIS_PER_SECOND = 1000L
            val WHITESPACE = Regex("\\s+")
        }
    }
