package it.luigiscialpi.chatstat.device

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.topjohnwu.superuser.Shell
import dagger.hilt.android.EntryPointAccessors
import it.luigiscialpi.chatstat.data.archive.ArchiveHeader
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaSourceOpener
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import it.luigiscialpi.chatstat.data.archive.ArchiveSource
import it.luigiscialpi.chatstat.data.archive.ArchiveVolumeRole
import it.luigiscialpi.chatstat.data.archive.MediaPacker
import it.luigiscialpi.chatstat.data.archive.PcArchiveTransferClient
import it.luigiscialpi.chatstat.data.archive.PcReceiverRejectedException
import it.luigiscialpi.chatstat.data.archive.PlainArchiveStreamFactory
import it.luigiscialpi.chatstat.data.root.RootMediaNioProvider
import it.luigiscialpi.chatstat.perf.PlanningEntryPoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DevicePackSendTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sendsAndResendsMediaVolume() =
        runBlocking {
            assumeTrue(arguments.getString("chatstatPackSend") == "true")
            assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
            val port = requireNotNull(arguments.getString("chatstatPort")?.toIntOrNull())
            val code = requireNotNull(arguments.getString("chatstatCode"))
            val volumeIndex = arguments.getString("chatstatVolume")?.toIntOrNull() ?: 1
            require(volumeIndex > 0)
            val report = DeviceReport("pack-send.txt")
            PcArchiveTransferClient().openSession(port, code).use { session ->
                session.checkReady()
                report.line("planning=1")
                report.line("volume=$volumeIndex")
                val planner = EntryPointAccessors.fromApplication(context, PlanningEntryPoint::class.java).archiveMediaPlanner()
                val chats = planner.getChats(ArchiveSource.ROOT)
                val plan =
                    planner.createPlan(
                        source = ArchiveSource.ROOT,
                        chatIds = chats.mapTo(mutableSetOf()) { it.chatId },
                        mediaTypes = ArchiveMediaType.values().toSet(),
                        startTimeMs = null,
                        endTimeMs = null,
                        maxVolumeBytes = MAX_VOLUME_BYTES,
                    )
                val entries = plan.entries.filter { it.volumeIndex == volumeIndex }
                assertTrue("Selected volume contains no media", entries.isNotEmpty())
                val packer = MediaPacker(ArchiveMediaSourceOpener(context, RootMediaNioProvider(context)), PlainArchiveStreamFactory)
                val header = ArchiveHeader(ArchiveVolumeRole.MEDIA, volumeIndex, UUID.randomUUID())
                var packed = 0
                var skipped = 0
                var lastProgress = 0L
                report.line("send=1")
                val started = SystemClock.elapsedRealtime()
                val first =
                    session.sendVolume(
                        header,
                        onProgress = { bytes ->
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastProgress >= REPORT_INTERVAL_MS) {
                                report.line("send=1 progress_bytes=$bytes")
                                lastProgress = now
                            }
                        },
                    ) { output ->
                        val result = packer.writeVolume(output, header, ArchiveSource.ROOT, entries)
                        packed = result.packedEntries.size
                        skipped = result.skippedEntries.size
                    }
                val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                report.line("elapsed_ms=$elapsed")
                report.line("bytes=${first.bytesSent}")
                report.line("mb_per_second=${"%.3f".format(Locale.US, first.bytesSent / elapsed.toDouble() / 1000.0)}")
                report.line("sha256=${first.sha256}")
                report.line("duplicate_first=${if (first.duplicate) 1 else 0}")
                report.line("packed=$packed")
                report.line("skipped=$skipped")
                report.line("send=2")
                lastProgress = 0L
                val second =
                    try {
                        session.sendVolume(
                            header,
                            onProgress = { bytes ->
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastProgress >= REPORT_INTERVAL_MS) {
                                    report.line("send=2 progress_bytes=$bytes")
                                    lastProgress = now
                                }
                            },
                        ) { output ->
                            packer.writeVolume(output, header, ArchiveSource.ROOT, entries)
                        }
                    } catch (error: PcReceiverRejectedException) {
                        report.line("http_code=${error.statusCode}")
                        throw error
                    }
                report.line("duplicate_second=${if (second.duplicate) 1 else 0}")
                report.line("sha256_second=${second.sha256}")
                assertTrue("First transfer was unexpectedly duplicate", !first.duplicate)
                assertTrue("Second transfer was not a duplicate", second.duplicate)
                assertEquals(first.sha256, second.sha256)
                assertEquals(first.bytesSent, second.bytesSent)
            }
        }

    private companion object {
        const val MAX_VOLUME_BYTES = 1024L * 1024L * 1024L
        const val REPORT_INTERVAL_MS = 10_000L
    }
}
