package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArchiveCoreBuilder
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val badgeUnlockStore: BadgeUnlockStore,
        private val senderColorOverrideStore: SenderColorOverrideStore,
    ) {
        suspend fun write(
            output: OutputStream,
            header: ArchiveHeader,
            manifest: ArchiveManifest,
            snapshot: ArchiveCoreSnapshot,
            passphrase: CharArray? = null,
            streamFactory: ArchiveStreamFactory = PlainArchiveStreamFactory,
            filterAvatars: Boolean = false,
        ) = withContext(Dispatchers.IO) {
            requireCoreHeader(header)
            if (manifest.archiveId != header.archiveId.toString()) {
                throw IOException("Archive manifest ID does not match its header")
            }
            requireDatabaseFile(snapshot.msgstoreDb)
            requireDatabaseFile(snapshot.waDb)
            if (streamFactory === PlainArchiveStreamFactory && (header.encrypted || passphrase != null)) {
                throw ArchiveEncryptionUnavailableException()
            }

            val rootBadges = badgeUnlockStore.read(isLiteMode = false)
            val liteBadges = badgeUnlockStore.read(isLiteMode = true)
            val badges =
                ArchivedBadgeUnlocks(
                    root = rootBadges.toArchiveState(),
                    lite = liteBadges.toArchiveState(),
                )
            // In un archivio parziale non devono finire avatar ne' colori di chat escluse.
            val partial = manifest.scope == ArchiveScope.CHATS
            val allColors = senderColorOverrideStore.snapshot()
            val colors =
                ArchivedSenderColorOverrides(
                    if (partial) {
                        val chatIds = chatIdsForSnapshot(snapshot.msgstoreDb)
                        allColors.filterKeys { it.substringBefore('|').toLongOrNull() in chatIds }
                    } else {
                        allColors
                    },
                )
            val archiveManifest =
                manifest.copy(
                    counts = snapshot.counts,
                    warnings = (manifest.warnings + snapshot.warnings).distinct(),
                )
            val avatarNames = if (filterAvatars || partial) avatarNamesForSnapshot(snapshot.msgstoreDb) else null

            header.writeTo(output)
            val payload = streamFactory.wrapOutput(output, header, passphrase)
            ZipOutputStream(payload, Charsets.UTF_8).use { zip ->
                zip.writeEntry("manifest.json", archiveManifestJson.encodeToString(archiveManifest).toByteArray(Charsets.UTF_8))
                zip.writeFileEntry("lite_msgstore.db", snapshot.msgstoreDb)
                zip.writeFileEntry("lite_wa.db", snapshot.waDb)
                zip.writeAvatars(avatarNames)
                zip.writeEntry(
                    "prefs/badge_unlocks.json",
                    archiveManifestJson.encodeToString(badges).toByteArray(Charsets.UTF_8),
                )
                zip.writeEntry(
                    "prefs/sender_colors.json",
                    archiveManifestJson.encodeToString(colors).toByteArray(Charsets.UTF_8),
                )
            }
        }

        private fun requireCoreHeader(header: ArchiveHeader) {
            if (header.role != ArchiveVolumeRole.CORE || header.volumeIndex != 0) {
                throw IOException("Core archive requires a core header with index 0")
            }
        }

        private fun requireDatabaseFile(file: File) {
            if (!file.isFile || file.length() == 0L) {
                throw IOException("Archive core database is missing or empty")
            }
        }

        private fun BadgeUnlockStore.Snapshot.toArchiveState() =
            ArchivedBadgeUnlockState(
                initialized = initialized,
                unlockedIds = unlockedIds,
            )

        private fun chatIdsForSnapshot(msgstore: File): Set<Long> =
            SQLiteDatabase.openDatabase(
                msgstore.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                database.rawQuery("SELECT _id FROM chat", null).use { cursor ->
                    buildSet {
                        while (cursor.moveToNext()) add(cursor.getLong(0))
                    }
                }
            }

        private fun avatarNamesForSnapshot(msgstore: File): Set<String> =
            SQLiteDatabase.openDatabase(
                msgstore.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { database ->
                database.rawQuery("SELECT raw_string FROM jid", null).use { cursor ->
                    buildSet {
                        add("me.jpg")
                        while (cursor.moveToNext()) {
                            val jid = cursor.getString(0)
                            if (!jid.isNullOrBlank() && '/' !in jid && '\\' !in jid) {
                                add("$jid.jpg")
                            }
                        }
                    }
                }
            }

        private suspend fun ZipOutputStream.writeAvatars(allowedNames: Set<String>?) {
            val avatarDirectory = File(context.filesDir, "avatars")
            if (!avatarDirectory.exists()) return
            if (!avatarDirectory.isDirectory) {
                throw IOException("Avatar path is not a directory")
            }

            val canonicalRoot = avatarDirectory.canonicalFile
            if (canonicalRoot.parentFile != context.filesDir.canonicalFile) {
                throw IOException("Avatar directory is outside app files")
            }

            for (file in avatarDirectory.walkTopDown()) {
                currentCoroutineContext().ensureActive()
                if (file == avatarDirectory || !file.isFile) continue
                val canonicalFile = file.canonicalFile
                if (!canonicalFile.path.startsWith(canonicalRoot.path + File.separator)) {
                    throw IOException("Avatar file is outside avatar directory")
                }
                val relativePath = file.relativeTo(avatarDirectory).invariantSeparatorsPath
                if (allowedNames != null && relativePath !in allowedNames) continue
                writeFileEntry("avatars/$relativePath", file)
            }
        }

        private suspend fun ZipOutputStream.writeFileEntry(
            entryName: String,
            file: File,
        ) {
            val coroutineContext = currentCoroutineContext()
            putNextEntry(ZipEntry(entryName))
            val buffer = ByteArray(BUFFER_SIZE)
            file.inputStream().use { input ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    write(buffer, 0, read)
                }
            }
            closeEntry()
        }

        private fun ZipOutputStream.writeEntry(
            entryName: String,
            bytes: ByteArray,
        ) {
            putNextEntry(ZipEntry(entryName))
            write(bytes)
            closeEntry()
        }

        private companion object {
            const val BUFFER_SIZE = 256 * 1024
        }
    }
