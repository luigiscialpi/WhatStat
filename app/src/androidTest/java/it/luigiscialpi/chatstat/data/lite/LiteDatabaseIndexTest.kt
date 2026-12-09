package it.luigiscialpi.chatstat.data.lite

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LiteDatabaseIndexTest {
    @Test
    fun createsAddonMediaIndexForExistingLiteChats() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val liteFilesDir = requireNotNull(targetContext.getExternalFilesDir("perf"))
        val liteContext =
            object : ContextWrapper(context) {
                override fun getFilesDir(): File = liteFilesDir
            }
        val databaseFile = File(liteFilesDir, "lite_msgstore.db")
        databaseFile.delete()

        SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { database ->
            database.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, import_key TEXT)")
            database.execSQL("INSERT INTO chat (_id, jid_row_id, import_key) VALUES (1, 1, 'test')")
        }

        val telemetryPrefsStore = TelemetryPrefsStore(targetContext)
        val telemetryRepository =
            TelemetryRepository(
                targetContext,
                telemetryPrefsStore,
                InstallationIdRepository(targetContext, telemetryPrefsStore),
            )
        val liteDatabase = LiteDatabase(liteContext, telemetryRepository)

        try {
            val database = liteDatabase.getOrCreate()
            assertTrue(hasAddonMediaIndex(database))

            liteDatabase.ensureIndexes()
            assertTrue(hasAddonMediaIndex(database))
        } finally {
            liteDatabase.close()
            databaseFile.delete()
            File(databaseFile.path + "-wal").delete()
            File(databaseFile.path + "-shm").delete()
        }
    }

    private fun hasAddonMediaIndex(database: SQLiteDatabase): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_addon_media_row'",
            null,
        ).use { it.moveToFirst() }
}
