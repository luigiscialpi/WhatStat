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
import it.luigiscialpi.chatstat.data.archive.PlainArchiveStreamFactory
import it.luigiscialpi.chatstat.data.root.RootMediaNioProvider
import it.luigiscialpi.chatstat.perf.PlanningEntryPoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DevicePackProbeTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun measuresFirstAndLastMediaVolumes() =
        runBlocking {
            assumeTrue(arguments.getString("chatstatPack") == "true")
            assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
            val report = DeviceReport("pack-probe.txt")
            report.line("planning=1")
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
            report.line("volume_count=${plan.volumeCount}")
            assertTrue("Volume 14 missing from plan", plan.volumeCount == 14)
            val packer = MediaPacker(ArchiveMediaSourceOpener(context, RootMediaNioProvider(context)), PlainArchiveStreamFactory)
            for (index in listOf(1, 14)) {
                val entries = plan.entries.filter { it.volumeIndex == index }
                assertTrue("Volume contains no media", entries.isNotEmpty())
                val sink = CountingSink(report, index)
                val digest = DigestOutputStream(sink, MessageDigest.getInstance("SHA-256"))
                report.line("volume_start=$index")
                val started = SystemClock.elapsedRealtime()
                val result =
                    packer.writeVolume(
                        output = digest,
                        header = ArchiveHeader(ArchiveVolumeRole.MEDIA, index, UUID.randomUUID()),
                        source = ArchiveSource.ROOT,
                        entries = entries,
                    )
                val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                val mbPerSecond = sink.bytes / elapsed.toDouble() / 1000.0
                val filesPerSecond = result.packedEntries.size * 1000.0 / elapsed
                report.line("volume=$index")
                report.line("elapsed_ms=$elapsed")
                report.line("bytes=${sink.bytes}")
                report.line("mb_per_second=${"%.3f".format(Locale.US, mbPerSecond)}")
                report.line("packed=${result.packedEntries.size}")
                report.line("skipped=${result.skippedEntries.size}")
                report.line("files_per_second=${"%.3f".format(Locale.US, filesPerSecond)}")
                assertTrue("More than 1 percent skipped", result.skippedEntries.size * 100 <= entries.size)
                assertTrue("Packing throughput below 15 MB/s", mbPerSecond >= 15.0)
            }
        }

    private class CountingSink(
        private val report: DeviceReport,
        private val volume: Int,
    ) : OutputStream() {
        var bytes = 0L
            private set
        private var lastReportMs = SystemClock.elapsedRealtime()

        override fun write(value: Int) {
            count(1)
        }

        override fun write(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ) {
            count(length)
        }

        private fun count(length: Int) {
            bytes += length
            val now = SystemClock.elapsedRealtime()
            if (now - lastReportMs >= REPORT_INTERVAL_MS) {
                report.line("progress_volume=$volume progress_bytes=$bytes")
                lastReportMs = now
            }
        }
    }

    private companion object {
        const val MAX_VOLUME_BYTES = 1024L * 1024L * 1024L
        const val REPORT_INTERVAL_MS = 10_000L
    }
}
