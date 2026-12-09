package it.luigiscialpi.chatstat.perf

import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import it.luigiscialpi.chatstat.data.db.model.TimeRange
import it.luigiscialpi.chatstat.ui.screen.wordsearch.WordSearchViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class WordSearchC9PerfTest {
    @Test
    fun recordsDaoAndViewModelSearchTimesOnInstalledRootDatabase() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val entryPoint = EntryPointAccessors.fromApplication(context, C7RepositoryEntryPoint::class.java)
            val activeDatabase = entryPoint.activeDatabaseProvider()
            assertFalse("C-9 expects Root mode", activeDatabase.isLiteMode)

            val whatsAppDatabase = entryPoint.whatsAppDatabase()
            whatsAppDatabase.open(File(context.filesDir, "msgstore.db"), File(context.filesDir, "wa.db"))
            try {
                val dao = entryPoint.messageDao()
                val totalMessages =
                    activeDatabase.getMsgDb().rawQuery("SELECT COUNT(*) FROM message", null).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        cursor.getInt(0)
                    }
                println("ChatStatPerf: C9 dataset=redmi-root-real messages=$totalMessages build=debug")

                for (exactMatch in listOf(false, true)) {
                    dao.searchWordFrequency("ciao", isExactMatch = exactMatch)
                    repeat(3) { run ->
                        val startNanos = SystemClock.elapsedRealtimeNanos()
                        val results = dao.searchWordFrequency("ciao", isExactMatch = exactMatch)
                        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - startNanos)
                        assertTrue("Expected hits for exactMatch=$exactMatch run=${run + 1}", results.isNotEmpty())
                        println(
                            "ChatStatPerf: C9 searchWordFrequency exact=$exactMatch run=${run + 1} " +
                                "elapsedMs=$elapsedMs senders=${results.size}",
                        )
                    }

                    val store = ViewModelStore()
                    val viewModel =
                        WordSearchViewModel(
                            entryPoint.analyticsRepository(),
                            entryPoint.contactDao(),
                            entryPoint.filterStateHolder(),
                            context,
                        )
                    store.put("c9", viewModel)
                    try {
                        viewModel.initialize(chatId = null, force = true)
                        viewModel.setTimeRange(TimeRange.ALL_TIME)
                        if (exactMatch) viewModel.toggleExactMatch()
                        runViewModelSearch(viewModel, exactMatch, run = 0, record = false)
                        repeat(3) { run ->
                            runViewModelSearch(viewModel, exactMatch, run + 1, record = true)
                        }
                    } finally {
                        store.clear()
                    }
                }
            } finally {
                whatsAppDatabase.close()
            }
        }

    private suspend fun runViewModelSearch(
        viewModel: WordSearchViewModel,
        exactMatch: Boolean,
        run: Int,
        record: Boolean,
    ) {
        viewModel.onSearchQueryChange("ciao")
        val startNanos = SystemClock.elapsedRealtimeNanos()
        viewModel.startSearch()
        withTimeout(180_000) { viewModel.hasSearched.first { it } }
        if (record) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - startNanos)
            assertTrue("Expected ViewModel hits for exactMatch=$exactMatch run=$run", viewModel.results.value.isNotEmpty())
            println(
                "ChatStatPerf: C9 WordSearchViewModel.search exact=$exactMatch run=$run " +
                    "elapsedMs=$elapsedMs senders=${viewModel.results.value.size}",
            )
        }
    }
}
