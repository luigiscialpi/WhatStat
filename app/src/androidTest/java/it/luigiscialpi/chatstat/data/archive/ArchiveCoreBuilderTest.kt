package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class ArchiveCoreBuilderTest {
    @Test
    fun includesOnlySnapshotAvatarsWhenFiltering() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_core_filtered_${UUID.randomUUID()}")
            val appFilesDir = File(workDirectory, "app-files")
            assertTrue(appFilesDir.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = appFilesDir

                    override fun getFileStreamPath(name: String): File = File(filesDir, name)
                }
            try {
                val avatars = File(appFilesDir, "avatars")
                assertTrue(avatars.mkdirs())
                listOf("alice@s.whatsapp.net.jpg", "bob@s.whatsapp.net.jpg", "me.jpg").forEach {
                    File(avatars, it).writeText(it)
                }
                val msgstore = File(workDirectory, "msgstore.db")
                SQLiteDatabase.openOrCreateDatabase(msgstore, null).use { database ->
                    database.execSQL("CREATE TABLE jid (raw_string TEXT)")
                    database.execSQL("INSERT INTO jid VALUES ('alice@s.whatsapp.net')")
                }
                val contacts = File(workDirectory, "contacts.db").apply { writeText("contacts") }
                val archiveId = UUID.randomUUID()
                val counts = ArchiveCounts(1, 1, 0)
                val manifest =
                    ArchiveManifest(
                        formatVersion = 1,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1,
                        appVersionName = "test",
                        appVersionCode = 1,
                        source = ArchiveSource.ROOT,
                        liteSchemaVersion = 1,
                        counts = counts,
                        volumes = listOf(ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, "core.chatstat", 0)),
                    )
                val output = ByteArrayOutputStream()
                ArchiveCoreBuilder(context, BadgeUnlockStore(context), SenderColorOverrideStore(context)).write(
                    output = output,
                    header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, archiveId),
                    manifest = manifest,
                    snapshot = ArchiveCoreSnapshot(msgstore, contacts, counts),
                    filterAvatars = true,
                )
                val input = ByteArrayInputStream(output.toByteArray())
                ArchiveHeader.readFrom(input)
                val entries =
                    ZipInputStream(input).use { zip ->
                        buildSet {
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                add(entry.name)
                            }
                        }
                    }
                assertTrue("avatars/alice@s.whatsapp.net.jpg" in entries)
                assertTrue("avatars/me.jpg" in entries)
                assertFalse("avatars/bob@s.whatsapp.net.jpg" in entries)
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun partialScopeLeavesOutAvatarsAndColorsOfExcludedChats() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_core_partial_${UUID.randomUUID()}")
            val appFilesDir = File(workDirectory, "app-files")
            assertTrue(appFilesDir.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = appFilesDir

                    override fun getFileStreamPath(name: String): File = File(filesDir, name)
                }
            val colorStore = SenderColorOverrideStore(context)
            try {
                val avatars = File(appFilesDir, "avatars")
                assertTrue(avatars.mkdirs())
                listOf("alice@s.whatsapp.net.jpg", "bob@s.whatsapp.net.jpg", "me.jpg").forEach {
                    File(avatars, it).writeText(it)
                }
                val msgstore = File(workDirectory, "msgstore.db")
                SQLiteDatabase.openOrCreateDatabase(msgstore, null).use { database ->
                    database.execSQL("CREATE TABLE jid (raw_string TEXT)")
                    database.execSQL("INSERT INTO jid VALUES ('alice@s.whatsapp.net')")
                    database.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY)")
                    database.execSQL("INSERT INTO chat VALUES (5)")
                }
                val contacts = File(workDirectory, "contacts.db").apply { writeText("contacts") }
                colorStore.setOverride("5|alice@s.whatsapp.net", 0xFF111111.toInt())
                colorStore.setOverride("6|bob@s.whatsapp.net", 0xFF222222.toInt())
                val archiveId = UUID.randomUUID()
                val counts = ArchiveCounts(1, 1, 0)
                val manifest =
                    ArchiveManifest(
                        formatVersion = ArchiveHeader.CURRENT_FORMAT_VERSION,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1,
                        appVersionName = "test",
                        appVersionCode = 1,
                        source = ArchiveSource.LITE,
                        liteSchemaVersion = 1,
                        counts = counts,
                        volumes = listOf(ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, "core.chatstat", 0)),
                        scope = ArchiveScope.CHATS,
                        importKeys = listOf("rootjid:alice"),
                    )
                val output = ByteArrayOutputStream()
                ArchiveCoreBuilder(context, BadgeUnlockStore(context), colorStore).write(
                    output = output,
                    header = ArchiveHeader(ArchiveVolumeRole.CORE, 0, archiveId),
                    manifest = manifest,
                    snapshot = ArchiveCoreSnapshot(msgstore, contacts, counts),
                )
                val input = ByteArrayInputStream(output.toByteArray())
                ArchiveHeader.readFrom(input)
                val entries =
                    ZipInputStream(input).use { zip ->
                        buildMap {
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                put(entry.name, zip.readBytes())
                            }
                        }
                    }
                assertTrue("avatars/alice@s.whatsapp.net.jpg" in entries)
                assertTrue("avatars/me.jpg" in entries)
                assertFalse("avatars/bob@s.whatsapp.net.jpg" in entries)
                val colors =
                    archiveManifestJson.decodeFromString<ArchivedSenderColorOverrides>(
                        requireNotNull(entries["prefs/sender_colors.json"]).toString(Charsets.UTF_8),
                    )
                assertEquals(setOf("5|alice@s.whatsapp.net"), colors.overrides.keys)
            } finally {
                workDirectory.deleteRecursively()
            }
        }

    @Test
    fun writesManifestDatabasesAvatarsAndPreferences() =
        runBlocking {
            val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
            val workDirectory = File(baseContext.cacheDir, "archive_core_${UUID.randomUUID()}")
            val appFilesDir = File(workDirectory, "app-files")
            assertTrue(appFilesDir.mkdirs())
            val context =
                object : ContextWrapper(baseContext) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = appFilesDir

                    override fun getFileStreamPath(name: String): File = File(filesDir, name)
                }

            try {
                val avatar = File(appFilesDir, "avatars/contact.jpg")
                avatar.parentFile?.mkdirs()
                avatar.writeBytes(byteArrayOf(1, 2, 3))
                val msgstoreDb = File(workDirectory, "lite_msgstore.db").apply { writeBytes(byteArrayOf(4, 5)) }
                val waDb = File(workDirectory, "lite_wa.db").apply { writeBytes(byteArrayOf(6, 7)) }
                val counts = ArchiveCounts(chats = 1, messages = 2, mediaFiles = 3)
                val snapshot = ArchiveCoreSnapshot(msgstoreDb, waDb, counts, listOf("conversion warning"))
                val archiveId = UUID.randomUUID()
                val badgeUnlockStore = BadgeUnlockStore(context)
                val senderColorOverrideStore = SenderColorOverrideStore(context)
                badgeUnlockStore.markUnlocked(isLiteMode = false, ids = setOf("root-badge"))
                badgeUnlockStore.markUnlocked(isLiteMode = true, ids = setOf("lite-badge"))
                senderColorOverrideStore.setOverride("chat:alice", 0xFF123456.toInt())
                val manifest =
                    ArchiveManifest(
                        formatVersion = 1,
                        archiveId = archiveId.toString(),
                        createdAtMs = 1,
                        appVersionName = "2.0.0",
                        appVersionCode = 42,
                        source = ArchiveSource.ROOT,
                        liteSchemaVersion = 1,
                        counts = ArchiveCounts(chats = 0, messages = 0, mediaFiles = 0),
                        volumes = listOf(ArchiveVolumeInfo(ArchiveVolumeRole.CORE, 0, "core.chatstat", 0)),
                    )
                val output = ByteArrayOutputStream()

                ArchiveCoreBuilder(
                    context = context,
                    badgeUnlockStore = badgeUnlockStore,
                    senderColorOverrideStore = senderColorOverrideStore,
                ).write(
                    output = output,
                    header =
                        ArchiveHeader(
                            role = ArchiveVolumeRole.CORE,
                            volumeIndex = 0,
                            archiveId = archiveId,
                        ),
                    manifest = manifest,
                    snapshot = snapshot,
                )

                val input = ByteArrayInputStream(output.toByteArray())
                ArchiveHeader.readFrom(input)
                val entries =
                    ZipInputStream(input).use { zip ->
                        buildMap {
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                put(entry.name, zip.readBytes())
                            }
                        }
                    }
                val restoredManifest =
                    archiveManifestJson.decodeFromString<ArchiveManifest>(
                        requireNotNull(entries["manifest.json"]).toString(Charsets.UTF_8),
                    )

                assertEquals(counts, restoredManifest.counts)
                assertEquals(listOf("conversion warning"), restoredManifest.warnings)
                assertEquals(listOf(4, 5), entries["lite_msgstore.db"]?.map { it.toInt() })
                assertEquals(listOf(6, 7), entries["lite_wa.db"]?.map { it.toInt() })
                assertEquals(listOf(1, 2, 3), entries["avatars/contact.jpg"]?.map { it.toInt() })

                val badgeUnlocks =
                    archiveManifestJson.decodeFromString<ArchivedBadgeUnlocks>(
                        requireNotNull(entries["prefs/badge_unlocks.json"]).toString(Charsets.UTF_8),
                    )
                val senderColors =
                    archiveManifestJson.decodeFromString<ArchivedSenderColorOverrides>(
                        requireNotNull(entries["prefs/sender_colors.json"]).toString(Charsets.UTF_8),
                    )
                assertEquals(setOf("root-badge"), badgeUnlocks.root.unlockedIds)
                assertEquals(setOf("lite-badge"), badgeUnlocks.lite.unlockedIds)
                assertEquals(0xFF123456.toInt(), senderColors.overrides["chat:alice"])
            } finally {
                workDirectory.deleteRecursively()
            }
        }
}
