package it.luigiscialpi.chatstat.device

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.topjohnwu.superuser.Shell
import dagger.hilt.android.EntryPointAccessors
import it.luigiscialpi.chatstat.data.archive.ArchiveMediaType
import it.luigiscialpi.chatstat.data.archive.ArchiveSource
import it.luigiscialpi.chatstat.perf.PlanningEntryPoint
import it.luigiscialpi.chatstat.perf.diagnoseOtherBases
import it.luigiscialpi.chatstat.perf.diagnosePlanning
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DevicePlanningTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun diagnosesMissingRootMedia() =
        runBlocking {
            assumeTrue(arguments.getString("chatstatPlanning") == "true")
            assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
            val databaseFile = File(context.filesDir, "msgstore.db")
            assertTrue("Root message database missing", databaseFile.isFile)
            val entryPoint = EntryPointAccessors.fromApplication(context, PlanningEntryPoint::class.java)
            val chats = entryPoint.archiveMediaPlanner().getChats(ArchiveSource.ROOT)
            val counts =
                diagnosePlanning(
                    databaseFile = databaseFile,
                    chatIds = chats.mapTo(mutableSetOf()) { it.chatId },
                    repository = entryPoint.analyticsRepository(),
                    rootMediaInventory = entryPoint.rootMediaInventory(),
                )
            val report = DeviceReport("planning-diagnostic.txt")
            report.line("total=${counts.total}")
            report.line("empty=${counts.empty}")
            report.line("unsafe=${counts.unsafe}")
            report.line("missing=${counts.missing}")
            report.line("present=${counts.present}")
            report.line("distinct_files=${counts.distinctFiles}")
            report.line("shared_rows=${counts.sharedRows}")
            report.line("single_rows=${counts.present - counts.sharedRows}")
            report.line("class_sum=${counts.empty + counts.unsafe + counts.missing + counts.present}")
            assertTrue(counts.empty + counts.unsafe + counts.missing + counts.present == counts.total)
        }

    @Test
    fun diagnosesOtherWhatsAppBases() =
        runBlocking {
            assumeTrue(arguments.getString("chatstatPlanning") == "true")
            assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
            val databaseFile = File(context.filesDir, "msgstore.db")
            assertTrue("Root message database missing", databaseFile.isFile)
            val entryPoint = EntryPointAccessors.fromApplication(context, PlanningEntryPoint::class.java)
            val planner = entryPoint.archiveMediaPlanner()
            val chats = planner.getChats(ArchiveSource.ROOT)
            val chatIds = chats.mapTo(mutableSetOf()) { it.chatId }
            val counts =
                diagnosePlanning(
                    databaseFile = databaseFile,
                    chatIds = chatIds,
                    repository = entryPoint.analyticsRepository(),
                    rootMediaInventory = entryPoint.rootMediaInventory(),
                )
            val bases =
                diagnoseOtherBases(
                    primaryBase = counts.primaryBase,
                    missingPaths = counts.safeMissingPaths,
                    rootMediaInventory = entryPoint.rootMediaInventory(),
                )
            val report = DeviceReport("planning-other-bases.txt")
            if (bases.isEmpty()) {
                report.line("no_other_base=1")
            } else {
                report.line("other_base_count=${bases.size}")
                bases.forEach { base ->
                    report.line("base_index=${base.index}")
                    report.line("base_file_count=${base.fileCount}")
                    report.line("base_found_rows=${base.foundRows}")
                }
            }
        }

    @Test
    fun plansAllRootMediaWithoutPersistingPlan() =
        runBlocking {
            assumeTrue(arguments.getString("chatstatPlanning") == "true")
            assertTrue("Root access not granted to the debug app", Shell.getShell().isRoot)
            assertTrue("Root message database missing", File(context.filesDir, "msgstore.db").isFile)
            val planner = EntryPointAccessors.fromApplication(context, PlanningEntryPoint::class.java).archiveMediaPlanner()
            val phases = linkedMapOf<String, Long>()
            val started = SystemClock.elapsedRealtime()
            val chatQueryStarted = SystemClock.elapsedRealtime()
            val chats = planner.getChats(ArchiveSource.ROOT)
            val getChatsMs = SystemClock.elapsedRealtime() - chatQueryStarted
            val plan =
                planner.createPlan(
                    source = ArchiveSource.ROOT,
                    chatIds = chats.mapTo(mutableSetOf()) { it.chatId },
                    mediaTypes = ArchiveMediaType.values().toSet(),
                    startTimeMs = null,
                    endTimeMs = null,
                    maxVolumeBytes = MAX_VOLUME_BYTES,
                    onPhase = { phase, elapsed -> phases[phase] = elapsed },
                )
            val totalMs = SystemClock.elapsedRealtime() - started
            val report = DeviceReport("planning.txt")
            report.line("total_ms=$totalMs")
            report.line("get_chats_ms=$getChatsMs")
            phases.forEach { (phase, elapsed) -> report.line("${phase}_ms=$elapsed") }
            report.line("entries=${plan.entries.size}")
            report.line("volume_count=${plan.volumeCount}")
            report.line("total_bytes=${plan.totalBytes}")
            report.line("missing_media_count=${plan.missingMediaCount}")
        }

    private companion object {
        const val MAX_VOLUME_BYTES = 1024L * 1024L * 1024L
    }
}
