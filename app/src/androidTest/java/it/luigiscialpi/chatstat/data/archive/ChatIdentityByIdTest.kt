package it.luigiscialpi.chatstat.data.archive

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.db.ActiveDatabaseProvider
import it.luigiscialpi.chatstat.data.db.WhatsAppDatabase
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Due chat con lo stesso JID (account distinti) non devono essere fuse ne' scambiate. */
@RunWith(AndroidJUnit4::class)
class ChatIdentityByIdTest {
    @Test
    fun chatsSharingAJidStayDistinctInStatsAndJidOnlyLookupsAreRefused() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val workDirectory = File(baseContext.cacheDir, "chat_identity_${UUID.randomUUID()}")
        assertTrue(workDirectory.mkdirs())
        val preferencesPrefix = "chat_identity_${UUID.randomUUID()}"
        val filesDirectory = File(workDirectory, "files").also { assertTrue(it.mkdirs()) }
        val cacheDirectory = File(workDirectory, "cache").also { assertTrue(it.mkdirs()) }
        val context =
            object : ContextWrapper(baseContext) {
                override fun getApplicationContext(): Context = this

                override fun getFilesDir(): File = filesDirectory

                override fun getCacheDir(): File = cacheDirectory

                override fun getFileStreamPath(name: String): File = File(filesDirectory, name)

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ) = baseContext.getSharedPreferences("${preferencesPrefix}_$name", mode)
            }
        val preferences = TelemetryPrefsStore(context)
        val telemetry = TelemetryRepository(context, preferences, InstallationIdRepository(context, preferences))
        val liteDatabase = LiteDatabase(context, telemetry)
        try {
            val activeDatabase = ActiveDatabaseProvider(WhatsAppDatabase(context, telemetry), liteDatabase, context)
            activeDatabase.isLiteMode = true
            val dao = MessageDao(activeDatabase)

            liteDatabase.getOrCreate().let { db ->
                ArchiveMergeSchema.migrate(db)
                db.execSQL("INSERT INTO jid (_id, raw_string) VALUES (1, 'shared@s.whatsapp.net'), (2, 'solo@s.whatsapp.net')")
                db.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (10, 1, 'a:1'), (11, 1, 'b:1'), (12, 2, 'solo')")
                db.execSQL(
                    "INSERT INTO message (_id, chat_row_id, timestamp, message_type, text_data) VALUES " +
                        "(1, 10, 1, 0, 'https://a.example/x'), " +
                        "(2, 10, 2, 0, 'https://a.example/y'), " +
                        "(3, 11, 3, 0, 'https://b.example/z'), " +
                        "(4, 12, 4, 0, 'https://c.example/w')",
                )
            }

            assertNull(dao.getChatIdByJid("shared@s.whatsapp.net"))
            assertEquals(12L, dao.getChatIdByJid("solo@s.whatsapp.net"))

            val stats = dao.getLinkStats().filter { it.jid == "shared@s.whatsapp.net" }.associate { it.chatId to it.totalLinks }
            assertEquals(mapOf<Long?, Int>(10L to 2, 11L to 1), stats)

            assertTrue(dao.getLinkTexts(jid = "shared@s.whatsapp.net").isEmpty())
            assertEquals(2, dao.getLinkTexts(chatId = 10).size)
            assertEquals(1, dao.getLinkTexts(jid = "solo@s.whatsapp.net").size)

            assertTrue(dao.getMediaFiles(jid = "shared@s.whatsapp.net", includeAllMediaTypes = true).isEmpty())
        } finally {
            liteDatabase.close()
            baseContext.deleteSharedPreferences("${preferencesPrefix}_${ActiveDatabaseProvider.PREFS_NAME}")
            workDirectory.deleteRecursively()
        }
    }
}
