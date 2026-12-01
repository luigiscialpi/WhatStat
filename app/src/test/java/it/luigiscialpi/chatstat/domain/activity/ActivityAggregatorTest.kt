package it.luigiscialpi.chatstat.domain.activity

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.LinkedHashMap

class ActivityAggregatorTest {
    @Test
    fun matchesSqliteLocalTimeOracleAcrossSupportedZones() {
        val rows =
            requireNotNull(javaClass.getResourceAsStream("/golden/activity_timezones.csv"))
                .bufferedReader()
                .useLines { lines -> lines.drop(1).map { it.split(',') }.toList() }

        rows.groupBy { it[0] }.forEach { (zoneName, zoneRows) ->
            val aggregator =
                ActivityAggregator(
                    zoneId = ZoneId.of(zoneName),
                    chatJidRowIds = mapOf(1L to 1L),
                )
            zoneRows.forEach { row ->
                aggregator.add(
                    ActivityRow(
                        timestamp = row[1].toLongOrNull(),
                        fromMe = true,
                        senderJidRowId = 0L,
                        chatRowId = 1L,
                    ),
                )
            }
            val result = aggregator.aggregates(mapOf(1L to "me@s.whatsapp.net"))

            assertEquals(zoneName, expectedCounts(zoneRows, 2), result.hourly.associate { it.bucket to it.count })
            assertEquals(zoneName, expectedCounts(zoneRows, 3), result.weekly.associate { it.bucket to it.count })
            assertEquals(zoneName, expectedCounts(zoneRows, 4), result.dayOfMonth.associate { it.bucket to it.count })
            assertEquals(zoneName, expectedCounts(zoneRows, 5), result.monthOfYear.associate { it.bucket to it.count })
            assertEquals(zoneName, expectedCounts(zoneRows, 6), result.yearTrend.associate { it.bucket to it.count })
            assertEquals(zoneName, expectedMonthCounts(zoneRows), result.monthlyTrend.associate { it.month to it.count })
            result.hourly.forEach { bucket ->
                assertEquals(zoneName, expectedSenderBreakdown(zoneRows, 2, bucket.bucket), bucket.senderBreakdown)
            }
        }
    }

    @Test
    fun preservesSenderFallbackOrphanFilteringAndCodePointTieOrder() {
        val aggregator =
            ActivityAggregator(
                zoneId = ZoneId.of("UTC"),
                chatJidRowIds = mapOf(1L to 10L, 2L to 20L),
            )
        val jidByRowId =
            mapOf(
                10L to "chat-a@s.whatsapp.net",
                20L to "chat-b@s.whatsapp.net",
                30L to "\uE000@s.whatsapp.net",
                40L to "\uD83D\uDE00@s.whatsapp.net",
                50L to "unknown",
                60L to null,
            )

        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 0L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 30L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 40L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 999L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 50L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 60L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = true, senderJidRowId = 999L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 0L, chatRowId = 999L))
        aggregator.add(ActivityRow(0L, fromMe = false, senderJidRowId = 0L, chatRowId = null))

        val result = aggregator.aggregates(jidByRowId)
        val senders = result.hourly.single().senderBreakdown

        assertEquals(7, result.hourly.single().count)
        assertEquals(
            listOf(
                ActivitySenderCount("unknown", 2),
                ActivitySenderCount("chat-a@s.whatsapp.net", 1),
                ActivitySenderCount("me@s.whatsapp.net", 1),
                ActivitySenderCount("unknown", 1),
                ActivitySenderCount("\uE000@s.whatsapp.net", 1),
                ActivitySenderCount("\uD83D\uDE00@s.whatsapp.net", 1),
            ),
            senders,
        )
        assertEquals(listOf(4), result.weekly.map { it.bucket })
        assertEquals(listOf("1970-01"), result.monthlyTrend.map { it.month })
    }

    @Test
    fun preservesNullTimestampGroupsWhenParsedBucketMapsToZero() {
        val aggregator =
            ActivityAggregator(
                zoneId = ZoneId.of("UTC"),
                chatJidRowIds = mapOf(1L to 1L),
            )
        aggregator.add(ActivityRow(null, fromMe = true, senderJidRowId = 0L, chatRowId = 1L))
        aggregator.add(ActivityRow(0L, fromMe = true, senderJidRowId = 0L, chatRowId = 1L))
        aggregator.add(ActivityRow(1_000L, fromMe = true, senderJidRowId = 0L, chatRowId = 1L))

        val bucket = aggregator.aggregates(mapOf(1L to "me@s.whatsapp.net")).hourly.single()

        assertEquals(0, bucket.bucket)
        assertEquals(3, bucket.count)
        assertEquals(
            listOf(
                ActivitySenderCount("me@s.whatsapp.net", 2),
                ActivitySenderCount("me@s.whatsapp.net", 1),
            ),
            bucket.senderBreakdown,
        )
    }

    private fun expectedSenderBreakdown(
        rows: List<List<String>>,
        bucketColumn: Int,
        bucket: Int,
    ): List<ActivitySenderCount> {
        val countsBySqlBucket = LinkedHashMap<String, Int>()
        for (row in rows) {
            if ((row[bucketColumn].toIntOrNull() ?: 0) == bucket) {
                val sqlBucket = row[bucketColumn]
                countsBySqlBucket[sqlBucket] = (countsBySqlBucket[sqlBucket] ?: 0) + 1
            }
        }
        return countsBySqlBucket.values
            .sortedDescending()
            .map { ActivitySenderCount("me@s.whatsapp.net", it) }
    }

    private fun expectedCounts(
        rows: List<List<String>>,
        column: Int,
    ): Map<Int, Int> = rows.groupingBy { row -> row[column].toIntOrNull() ?: 0 }.eachCount()

    private fun expectedMonthCounts(rows: List<List<String>>): Map<String, Int> =
        rows.groupingBy { row -> row[7].ifEmpty { "" } }.eachCount()

    @Test
    fun emptyInputProducesZeroedHourlyWeeklyAndEmptySeries() {
        val result = ActivityAggregator(ZoneId.of("UTC"), emptyMap()).aggregates(emptyMap())

        assertEquals(emptyList<Any>(), result.hourly)
        assertEquals(emptyList<Any>(), result.weekly)
        assertEquals(emptyList<Any>(), result.dayOfMonth)
        assertEquals(emptyList<Any>(), result.monthOfYear)
        assertEquals(emptyList<Any>(), result.yearTrend)
        assertEquals(emptyList<Any>(), result.monthlyTrend)
    }

    @Test
    fun nonTextMediaOnlyMessagesAreCountedWithConsistentBreakdowns() {
        val chatJidRowIds = mapOf(1L to 10L)
        val jidByRowId = mapOf(10L to "other@s.whatsapp.net")
        val aggregator = ActivityAggregator(ZoneId.of("UTC"), chatJidRowIds)
        val ts1 = 1_718_013_600_000L // 2024-06-10T10:00:00Z
        val ts2 = 1_718_014_500_000L // 2024-06-10T10:15:00Z

        aggregator.add(ActivityRow(ts1, fromMe = true, senderJidRowId = 0L, chatRowId = 1L))
        aggregator.add(ActivityRow(ts2, fromMe = false, senderJidRowId = 0L, chatRowId = 1L))
        aggregator.add(ActivityRow(ts2, fromMe = false, senderJidRowId = 0L, chatRowId = 1L))

        val result = aggregator.aggregates(jidByRowId)
        val hour10 = result.hourly.single()
        assertEquals(3, hour10.count)
        assertEquals(
            listOf(
                ActivitySenderCount("other@s.whatsapp.net", 2),
                ActivitySenderCount("me@s.whatsapp.net", 1),
            ),
            hour10.senderBreakdown,
        )
        assertEquals(3, result.monthlyTrend.single().count)
    }
}
