package it.luigiscialpi.chatstat.perf

import android.database.sqlite.SQLiteDatabase
import com.topjohnwu.superuser.Shell
import it.luigiscialpi.chatstat.data.db.DatabaseProvider
import it.luigiscialpi.chatstat.data.db.dao.MessageDao
import it.luigiscialpi.chatstat.data.repository.AnalyticsRepository
import it.luigiscialpi.chatstat.data.root.RootMediaInventory
import it.luigiscialpi.chatstat.data.root.isSafeWhatsAppMediaPath
import it.luigiscialpi.chatstat.data.root.resolveFromInventory
import java.io.File

data class PlanningDiagnosticCounts(
    val total: Int,
    val empty: Int,
    val unsafe: Int,
    val missing: Int,
    val present: Int,
    val distinctFiles: Int,
    val sharedRows: Int,
    val primaryBase: String,
    val safeMissingPaths: List<String>,
)

data class PlanningBaseCount(
    val index: Int,
    val fileCount: Int,
    val foundRows: Int,
)

fun diagnosePlanning(
    databaseFile: File,
    chatIds: Set<Long>,
    repository: AnalyticsRepository,
    rootMediaInventory: RootMediaInventory,
): PlanningDiagnosticCounts {
    val database =
        SQLiteDatabase.openDatabase(
            databaseFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        )
    val rows =
        try {
            val provider =
                object : DatabaseProvider {
                    override fun getMsgDb() = database

                    override fun getWaDb(): SQLiteDatabase? = null

                    override fun isOpen() = database.isOpen
                }
            MessageDao(provider)
                .getMediaFiles(includeStickers = true, includeAllMediaTypes = true)
                .filter { it.chatRowId in chatIds }
        } finally {
            database.close()
        }
    val base = repository.detectWhatsAppBase()
    val inventory = rootMediaInventory.scan(base)
    var empty = 0
    var unsafe = 0
    var missing = 0
    val references = mutableMapOf<String, Int>()
    val safeMissingPaths = mutableListOf<String>()
    rows.forEach { row ->
        when {
            row.filePath.isEmpty() -> empty++
            !row.filePath.isSafeWhatsAppMediaPath() -> unsafe++
            else -> {
                val resolved = resolveFromInventory(row.filePath, base, inventory)
                if (resolved == null) {
                    missing++
                    safeMissingPaths += row.filePath
                } else {
                    references[resolved.first] = (references[resolved.first] ?: 0) + 1
                }
            }
        }
    }
    return PlanningDiagnosticCounts(
        total = rows.size,
        empty = empty,
        unsafe = unsafe,
        missing = missing,
        present = references.values.sum(),
        distinctFiles = references.size,
        sharedRows = references.values.filter { it > 1 }.sum(),
        primaryBase = base,
        safeMissingPaths = safeMissingPaths,
    )
}

fun diagnoseOtherBases(
    primaryBase: String,
    missingPaths: List<String>,
    rootMediaInventory: RootMediaInventory,
): List<PlanningBaseCount> =
    WHATSAPP_BASE_CANDIDATES
        .mapIndexed { index, base -> index + 1 to base }
        .filter { (index, base) ->
            base != primaryBase &&
                index > 0 &&
                Shell.cmd("[ -d ${quote(base + "/Media")} ]").exec().isSuccess
        }
        .map { (index, base) ->
            val inventory = rootMediaInventory.scan(base)
            PlanningBaseCount(
                index = index,
                fileCount = inventory.size,
                foundRows = missingPaths.count { path -> resolveFromInventory(path, base, inventory) != null },
            )
        }

private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

private val WHATSAPP_BASE_CANDIDATES =
    listOf(
        "/data/media/0/Android/media/com.whatsapp/WhatsApp",
        "/sdcard/Android/media/com.whatsapp/WhatsApp",
        "/data/media/0/WhatsApp",
        "/sdcard/WhatsApp",
    )
