package it.luigiscialpi.chatstat.domain.engagement

import it.luigiscialpi.chatstat.domain.model.Highlight
import it.luigiscialpi.chatstat.domain.model.NamedReplyStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightEngineTest {
    @Test
    fun noDataGivesNoCards() = assertTrue(HighlightEngine.build(globalStats()).isEmpty())

    @Test
    fun belowMinimumMessagesGivesNoCards() {
        assertTrue(HighlightEngine.build(globalStats(mapOf(10 to 99), longestStreak = 5)).isEmpty())
    }

    @Test
    fun countsOnlyMyMessages() {
        assertEquals(Highlight.MessagesSent(100), HighlightEngine.build(globalStats(mapOf(9 to 60, 21 to 40))).first())
    }

    @Test
    fun peakHourTiePicksEarliestHour() {
        assertTrue(Highlight.PeakHour(8) in HighlightEngine.build(globalStats(mapOf(8 to 50, 20 to 50))))
    }

    @Test
    fun topWeekdayUsesZeroForSunday() {
        assertTrue(
            Highlight.TopWeekday(0) in
                HighlightEngine.build(globalStats(mapOf(12 to 100), mapOf(0 to 70, 3 to 30))),
        )
    }

    @Test
    fun nightShareNeedsAtLeastFivePercent() {
        assertTrue(HighlightEngine.build(globalStats(mapOf(2 to 4, 12 to 96))).none { it is Highlight.NightShare })
        assertTrue(Highlight.NightShare(5) in HighlightEngine.build(globalStats(mapOf(2 to 5, 12 to 95))))
    }

    @Test
    fun extraHighlightsUseMyActivity() {
        val stats =
            globalStats(
                myByHour = mapOf(2 to 10, 8 to 20, 19 to 70),
                myByWeekday = mapOf(0 to 30, 2 to 10, 4 to 20, 6 to 40),
            )
        val result = HighlightEngine.build(stats)
        assertTrue(Highlight.PeakTimeBlock(18, 24) in result)
        assertTrue(Highlight.IntenseDay(6, 40) in result)
        assertTrue(Highlight.WeekendShare(70) in result)
        assertTrue(Highlight.ActivityPeriod(isEvening = true, percent = 80) in result)
    }

    @Test
    fun personCardsRespectThresholdsAndMode() {
        val anna =
            NamedReplyStats(
                "Anna",
                replyStats(chatId = 1, theirReplyCount = 20, theirReplySumMs = 20 * 60_000L),
                totalMessages = 200,
            )
        val bruno =
            NamedReplyStats(
                "Bruno",
                replyStats(chatId = 2, theirReplyCount = 19, theirReplySumMs = 19 * 1_000L),
                totalMessages = 200,
            )
        val result = HighlightEngine.buildPersonHighlights(listOf(anna, bruno), includeReplyTimes = true)
        assertEquals(listOf(Highlight.FastestReplier("Anna", 60_000L)), result)
        assertTrue(HighlightEngine.buildPersonHighlights(listOf(anna, bruno), includeReplyTimes = false).isEmpty())
    }

    @Test
    fun replySpeedHighlightsIgnoreChatsWithLessThan200Messages() {
        val lowMsgChat =
            NamedReplyStats(
                name = "LowMsg",
                stats =
                    replyStats(
                        chatId = 1,
                        theirReplyCount = 25,
                        theirReplySumMs = 25 * 1_000L,
                        myReplyCount = 25,
                        myReplySumMs = 25 * 1_000L,
                    ),
                totalMessages = 199,
            )
        val normalChat =
            NamedReplyStats(
                name = "Normal",
                stats =
                    replyStats(
                        chatId = 2,
                        theirReplyCount = 20,
                        theirReplySumMs = 20 * 60_000L,
                        myReplyCount = 20,
                        myReplySumMs = 20 * 60_000L,
                    ),
                totalMessages = 200,
            )
        val result = HighlightEngine.buildPersonHighlights(listOf(lowMsgChat, normalChat), includeReplyTimes = true)
        assertEquals(
            listOf(
                Highlight.FastestReplier("Normal", 60_000L),
                Highlight.YouReplyFastest("Normal", 60_000L),
            ),
            result,
        )
    }

    @Test
    fun youStartMostNeedsHalfOfConversations() {
        val carla = NamedReplyStats("Carla", replyStats(chatId = 1, iStarted = 10, theyStarted = 10))
        assertEquals(
            listOf(Highlight.YouStartMost("Carla", 50)),
            HighlightEngine.buildPersonHighlights(listOf(carla), includeReplyTimes = false),
        )
        val luigi = NamedReplyStats("Luigi", replyStats(chatId = 2, iStarted = 9, theyStarted = 11))
        assertTrue(HighlightEngine.buildPersonHighlights(listOf(luigi), includeReplyTimes = false).isEmpty())
    }
}
