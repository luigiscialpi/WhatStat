package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.ChatDao
import it.luigiscialpi.chatstat.data.db.dao.ContactDao
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.db.model.ChatListItem
import it.luigiscialpi.chatstat.data.db.model.MediaStat
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.root.RootFileInfo
import it.luigiscialpi.chatstat.data.root.RootMediaInventory
import it.luigiscialpi.chatstat.data.root.isSafeWhatsAppMediaPath
import it.luigiscialpi.chatstat.data.root.resolveFromInventory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
        private val rootMediaInventory: RootMediaInventory,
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
            onPhase: (String, Long) -> Unit = { _, _ -> },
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
                var phaseStarted = SystemClock.elapsedRealtime()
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
                currentCoroutineContext().ensureActive()
                onPhase("db_query", SystemClock.elapsedRealtime() - phaseStarted)
                onProgress(0.70f)

                phaseStarted = SystemClock.elapsedRealtime()
                val baseAndInventory =
                    if (source == ArchiveSource.ROOT && rawMedia.isNotEmpty()) {
                        val base = analyticsRepository.detectWhatsAppBase()
                        base to rootMediaInventory.scan(base)
                    } else {
                        null
                    }
                currentCoroutineContext().ensureActive()
                onPhase("inventory", SystemClock.elapsedRealtime() - phaseStarted)

                phaseStarted = SystemClock.elapsedRealtime()
                var missingCount = 0
                val resolvedMedia =
                    if (source == ArchiveSource.ROOT) {
                        val (base, inventory) = baseAndInventory ?: ("" to emptyMap())
                        rawMedia.mapNotNull { media ->
                            currentCoroutineContext().ensureActive()
                            if (!media.filePath.isSafeWhatsAppMediaPath()) {
                                missingCount++
                                return@mapNotNull null
                            }
                            val (path, _) =
                                resolveFromInventory(media.filePath, base, inventory) ?: run {
                                    missingCount++
                                    return@mapNotNull null
                                }
                            media.copy(filePath = path)
                        }
                    } else {
                        analyticsRepository.resolveArchiveMediaFiles(
                            rawList = rawMedia,
                            isLiteMode = true,
                        ).also { resolved ->
                            val resolvedKeys = resolved.mapTo(mutableSetOf()) { it.archiveKey() }
                            missingCount = rawMedia.count { it.archiveKey() !in resolvedKeys }
                        }
                    }
                currentCoroutineContext().ensureActive()
                onPhase("resolve", SystemClock.elapsedRealtime() - phaseStarted)
                onProgress(0.80f)
                val mediaRoot = File(liteDatabase.filesDir, LITE_MEDIA_DIRECTORY).canonicalFile
                val inventory = baseAndInventory?.second.orEmpty()
                phaseStarted = SystemClock.elapsedRealtime()
                val candidates =
                    resolvedMedia.mapNotNull { media ->
                        currentCoroutineContext().ensureActive()
                        val sourceInfo =
                            if (source == ArchiveSource.ROOT) {
                                inventory[media.filePath]?.toMediaSourceInfo()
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
                onProgress(0.95f)

                currentCoroutineContext().ensureActive()
                val plan =
                    ArchiveMediaPlanBuilder.build(
                        candidates = candidates,
                        maxVolumeBytes = maxVolumeBytes,
                        missingMediaCount = missingCount,
                    )
                onPhase("build", SystemClock.elapsedRealtime() - phaseStarted)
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

        private fun MediaStat.archiveKey() = "$mediaTable:$mediaRowId:$messageRowId"

        private fun RootFileInfo.toMediaSourceInfo() =
            MediaSourceInfo(
                mediaSizeBytes = sizeBytes,
                sourceSizeBytes = sizeBytes,
                sourceModifiedAtMs = modifiedAtMs,
            )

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
        }
    }
