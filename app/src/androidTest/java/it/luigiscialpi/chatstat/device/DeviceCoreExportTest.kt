package it.luigiscialpi.chatstat.device

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.StatFs
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.luigiscialpi.chatstat.data.archive.ArchiveCoreBuilder
import it.luigiscialpi.chatstat.data.archive.ArchiveCoreInstaller
import it.luigiscialpi.chatstat.data.archive.ArchiveExporter
import it.luigiscialpi.chatstat.data.archive.ArchiveHeader
import it.luigiscialpi.chatstat.data.archive.ArchiveSource
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeDocument
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeSource
import it.luigiscialpi.chatstat.data.archive.LiteCoreExporter
import it.luigiscialpi.chatstat.data.archive.PcArchiveTransferClient
import it.luigiscialpi.chatstat.data.archive.PcReceiverRejectedException
import it.luigiscialpi.chatstat.data.archive.PlainArchiveStreamFactory
import it.luigiscialpi.chatstat.data.archive.PreparedCoreArchive
import it.luigiscialpi.chatstat.data.archive.RootToLiteConverter
import it.luigiscialpi.chatstat.data.lite.LiteDatabase
import it.luigiscialpi.chatstat.data.preferences.BadgeUnlockStore
import it.luigiscialpi.chatstat.data.preferences.SenderColorOverrideStore
import it.luigiscialpi.chatstat.telemetry.InstallationIdRepository
import it.luigiscialpi.chatstat.telemetry.TelemetryPrefsStore
import it.luigiscialpi.chatstat.telemetry.TelemetryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Manual tests on the real Root databases already copied by the debug app.
 * Skipped unless `-e chatstatDevice true` is passed. See docs/Archive Export/archive_export_device_tests.md.
 */
@RunWith(AndroidJUnit4::class)
class DeviceCoreExportTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun requireExplicitRun() {
        assumeTrue("Pass -e chatstatDevice true", arguments.getString("chatstatDevice") == "true")
        assertTrue(
            "Root msgstore.db missing: open the debug app in Root mode first",
            File(context.filesDir, "msgstore.db").isFile,
        )
    }

    @Test
    fun convertsImportsAndMatchesRootStatistics() =
        runBlocking {
            val report = DeviceReport("parity.txt")
            val sandbox = File(context.cacheDir, "device-parity-${UUID.randomUUID()}")
            val sandboxFiles = File(sandbox, "files")
            assertTrue(sandboxFiles.mkdirs())
            val telemetry = createTelemetry()
            val badgeStore = BadgeUnlockStore(context)
            val colorStore = SenderColorOverrideStore(context)
            val rootBadges = badgeStore.read(isLiteMode = false)
            val liteBadges = badgeStore.read(isLiteMode = true)
            val colors = colorStore.snapshot()
            val sandboxContext =
                object : ContextWrapper(context) {
                    override fun getApplicationContext(): Context = this

                    override fun getFilesDir(): File = sandboxFiles
                }
            val liteDatabase = LiteDatabase(sandboxContext, telemetry)

            try {
                report.line("root_db_bytes=${File(context.filesDir, "msgstore.db").length()}")
                val exporter = createExporter(telemetry)
                val freeBefore = freeBytes()
                var lowestFree = freeBefore
                val sampler =
                    launch(Dispatchers.IO) {
                        while (isActive) {
                            lowestFree = minOf(lowestFree, freeBytes())
                            delay(SAMPLE_MILLIS)
                        }
                    }
                val core: PreparedCoreArchive =
                    try {
                        exporter.prepareCore(ArchiveSource.ROOT)
                    } finally {
                        sampler.cancelAndJoin()
                    }
                report.line("core_conversion_peak_extra_bytes=${freeBefore - lowestFree}")

                core.use {
                    report.line("warning_count=${core.manifest.warnings.size}")
                    val volume = File(sandbox, "core.chatstat")
                    volume.outputStream().use { output -> exporter.writeCore(core, output) }
                    report.line("core byte: ${volume.length()}")

                    val installer =
                        ArchiveCoreInstaller(
                            sandboxContext,
                            liteDatabase,
                            badgeStore,
                            colorStore,
                            PlainArchiveStreamFactory,
                            PcArchiveTransferClient(),
                        )
                    val header = volume.inputStream().use { input -> ArchiveHeader.readFrom(input) }
                    val importFreeBefore = freeBytes()
                    var lowestImportFree = importFreeBefore
                    val importSampler =
                        launch(Dispatchers.IO) {
                            while (isActive) {
                                lowestImportFree = minOf(lowestImportFree, freeBytes())
                                delay(SAMPLE_MILLIS)
                            }
                        }
                    val imported =
                        try {
                            installer.importCore(
                                ArchiveVolumeDocument(
                                    ArchiveVolumeSource.Saf(Uri.fromFile(volume)),
                                    volume.name,
                                    header,
                                    volume.length(),
                                ),
                                replaceExistingLite = false,
                            )
                        } finally {
                            importSampler.cancelAndJoin()
                        }
                    liteDatabase.close()
                    report.line("core_import_peak_extra_bytes=${importFreeBefore - lowestImportFree}")
                    assertEquals(core.snapshot.counts, imported.counts)

                    compare(report, core.manifest.warnings, sandboxFiles)
                }
            } finally {
                liteDatabase.close()
                badgeStore.replace(isLiteMode = false, rootBadges)
                badgeStore.replace(isLiteMode = true, liteBadges)
                colorStore.replace(colors)
                sandbox.deleteRecursively()
            }
        }

    @Test
    fun sendsRootCoreToPcReceiver() =
        runBlocking {
            val port = arguments.getString("chatstatPort")?.toIntOrNull()
            val code = arguments.getString("chatstatCode")
            assumeTrue("Pass -e chatstatPort and -e chatstatCode", port != null && code != null)
            val report = DeviceReport("send.txt")

            PcArchiveTransferClient().openSession(requireNotNull(port), requireNotNull(code)).use { session ->
                val result = createExporter(createTelemetry()).sendCoreToPc(session, ArchiveSource.ROOT)

                report.line("archive_id_present=1")
                report.line("byte inviati: ${result.transfer.bytesSent}")
                report.line("sha256: ${result.transfer.sha256}")
                report.line("duplicato: ${result.transfer.duplicate}")
                report.line("chats=${result.manifest.counts.chats}")
                report.line("messages=${result.manifest.counts.messages}")
                report.line("media_files=${result.manifest.counts.mediaFiles}")
            }
        }

    @Test
    fun wrongPairingCodeIsReportedAsHttp401() =
        runBlocking {
            val port = arguments.getString("chatstatPort")?.toIntOrNull()
            assumeTrue("Pass -e chatstatPort", port != null)
            val wrongCode = if (arguments.getString("chatstatCode") == "00000000") "11111111" else "00000000"

            val error =
                PcArchiveTransferClient().openSession(requireNotNull(port), wrongCode).use { session ->
                    runCatching {
                        createExporter(createTelemetry()).sendCoreToPc(session, ArchiveSource.ROOT)
                    }.exceptionOrNull()
                }

            assertTrue("Unexpected result: $error", error is PcReceiverRejectedException)
            assertEquals(401, (error as PcReceiverRejectedException).statusCode)
        }

    private fun compare(
        report: DeviceReport,
        warnings: List<String>,
        importedFiles: File,
    ) {
        val root = collectStatistics(File(context.filesDir, "msgstore.db"), File(context.filesDir, "wa.db"))
        val lite = collectStatistics(File(importedFiles, "lite_msgstore.db"), File(importedFiles, "lite_wa.db"))
        val mergedChats = warnings.any { it.startsWith("Chats merged") }
        val differences = mutableListOf<String>()

        var comparedMetrics = 0
        (root.metrics.keys + lite.metrics.keys).forEach { name ->
            val before = root.metrics[name]
            val after = lite.metrics[name]
            val informative = name.startsWith("info.") || (mergedChats && name in CHAT_METRICS)
            val failed = before?.startsWith("ERRORE") != false || before != after
            val outcome =
                when {
                    !failed -> "OK"
                    informative -> "INFO"
                    else -> "DIFF"
                }
            comparedMetrics++
            if (outcome == "DIFF") differences += name
        }

        val differingChats =
            (root.perChat.keys + lite.perChat.keys).count { root.perChat[it] != lite.perChat[it] }
        report.line("metriche_confrontate=$comparedMetrics")
        report.line("metriche_diverse=${differences.size}")
        report.line("chat_con_conteggi_diversi=$differingChats")
        report.line("chat_totali=${root.perChat.size}")
        if (differingChats > 0 && !mergedChats) differences += "conteggi per chat"

        assertTrue("Root and imported Lite differ: ${differences.size} metrics", differences.isEmpty())
    }

    private fun createTelemetry(): TelemetryRepository {
        val prefs = TelemetryPrefsStore(context)
        return TelemetryRepository(context, prefs, InstallationIdRepository(context, prefs))
    }

    private fun createExporter(telemetry: TelemetryRepository): ArchiveExporter =
        ArchiveExporter(
            context,
            RootToLiteConverter(),
            LiteCoreExporter(LiteDatabase(context, telemetry)),
            ArchiveCoreBuilder(context, BadgeUnlockStore(context), SenderColorOverrideStore(context)),
            PlainArchiveStreamFactory,
        )

    private fun freeBytes(): Long = StatFs(context.cacheDir.absolutePath).availableBytes

    private companion object {
        const val SAMPLE_MILLIS = 200L
        val CHAT_METRICS = setOf("dashboard.chat", "chat.con_messaggi")
    }
}
