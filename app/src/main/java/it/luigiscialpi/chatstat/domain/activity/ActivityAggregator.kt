package it.luigiscialpi.chatstat.domain.activity

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.zone.ZoneOffsetTransition
import java.util.LinkedHashMap

data class ActivityRow(
    val timestamp: Long?,
    val fromMe: Boolean,
    val senderJidRowId: Long,
    val chatRowId: Long?,
)

sealed interface ActivitySenderKey {
    data object Me : ActivitySenderKey

    data object Unknown : ActivitySenderKey

    data class JidRow(
        val rowId: Long,
    ) : ActivitySenderKey
}

data class ActivitySenderCount(
    val jid: String,
    val count: Int,
)

data class ActivityBucket(
    val bucket: Int,
    val count: Int,
    val senderBreakdown: List<ActivitySenderCount>,
)

data class ActivityMonthBucket(
    val month: String,
    val count: Int,
    val senderBreakdown: List<ActivitySenderCount>,
)

data class ActivityAggregates(
    val hourly: List<ActivityBucket>,
    val weekly: List<ActivityBucket>,
    val dayOfMonth: List<ActivityBucket>,
    val monthOfYear: List<ActivityBucket>,
    val yearTrend: List<ActivityBucket>,
    val monthlyTrend: List<ActivityMonthBucket>,
)

class ActivityAggregator(
    zoneId: ZoneId = ZoneId.systemDefault(),
    private val chatJidRowIds: Map<Long, Long>,
) {
    private val zoneRules = zoneId.rules
    private val hourly = mutableMapOf<Int?, MutableMap<ActivitySenderKey, Int>>()
    private val weekly = mutableMapOf<Int?, MutableMap<ActivitySenderKey, Int>>()
    private val dayOfMonth = mutableMapOf<Int?, MutableMap<ActivitySenderKey, Int>>()
    private val monthOfYear = mutableMapOf<Int?, MutableMap<ActivitySenderKey, Int>>()
    private val yearTrend = mutableMapOf<Int?, MutableMap<ActivitySenderKey, Int>>()
    private val monthlyTrend = mutableMapOf<String?, MutableMap<ActivitySenderKey, Int>>()

    private var lastEpochSecond: Long? = null
    private var currentOffset: ZoneOffset? = null
    private var nextTransition: ZoneOffsetTransition? = null

    fun add(row: ActivityRow) {
        val chatId = row.chatRowId ?: return
        val chatJidRowId = chatJidRowIds[chatId] ?: return
        val sender =
            when {
                row.fromMe -> ActivitySenderKey.Me
                row.senderJidRowId > 0L -> ActivitySenderKey.JidRow(row.senderJidRowId)
                else -> ActivitySenderKey.JidRow(chatJidRowId)
            }

        val localDateTime = row.timestamp?.let(::toLocalDateTime)
        increment(hourly, localDateTime?.hour, sender)
        increment(weekly, localDateTime?.dayOfWeek?.value?.rem(7), sender)
        increment(dayOfMonth, localDateTime?.dayOfMonth, sender)
        increment(monthOfYear, localDateTime?.monthValue, sender)
        increment(yearTrend, localDateTime?.year, sender)

        val utcMonth = row.timestamp?.let(::toUtcMonth) ?: ""
        increment(monthlyTrend, utcMonth, sender)
    }

    fun aggregates(jidByRowId: Map<Long, String?>): ActivityAggregates {
        return ActivityAggregates(
            hourly = toBuckets(hourly, jidByRowId),
            weekly = toBuckets(weekly, jidByRowId),
            dayOfMonth = toBuckets(dayOfMonth, jidByRowId),
            monthOfYear = toBuckets(monthOfYear, jidByRowId),
            yearTrend = toBuckets(yearTrend, jidByRowId),
            monthlyTrend = toMonthBuckets(monthlyTrend, jidByRowId),
        )
    }

    private fun toLocalDateTime(timestampMillis: Long): LocalDateTime {
        val epochSecond = timestampMillis / 1_000L
        val instant = Instant.ofEpochSecond(epochSecond)
        var offset = currentOffset

        if (offset == null || lastEpochSecond?.let { epochSecond < it } == true) {
            offset = zoneRules.getOffset(instant)
            nextTransition = zoneRules.nextTransition(instant)
        } else {
            var transition = nextTransition
            while (transition != null && epochSecond >= transition.instant.epochSecond) {
                offset = transition.offsetAfter
                transition = zoneRules.nextTransition(transition.instant)
            }
            nextTransition = transition
        }

        currentOffset = offset
        lastEpochSecond = epochSecond
        return LocalDateTime.ofEpochSecond(epochSecond, 0, offset)
    }

    private fun toUtcMonth(timestampMillis: Long): String {
        val utcDateTime = LocalDateTime.ofEpochSecond(timestampMillis / 1_000L, 0, ZoneOffset.UTC)
        val year = utcDateTime.year.toString()
        return buildString(7) {
            repeat((4 - year.length).coerceAtLeast(0)) { append('0') }
            append(year)
            append('-')
            if (utcDateTime.monthValue < 10) append('0')
            append(utcDateTime.monthValue)
        }
    }

    private fun <K> increment(
        counts: MutableMap<K, MutableMap<ActivitySenderKey, Int>>,
        bucket: K,
        sender: ActivitySenderKey,
    ) {
        val bySender = counts.getOrPut(bucket) { mutableMapOf() }
        bySender[sender] = (bySender[sender] ?: 0) + 1
    }

    private fun toBuckets(
        counts: Map<Int?, Map<ActivitySenderKey, Int>>,
        jidByRowId: Map<Long, String?>,
    ): List<ActivityBucket> {
        val bucketCounts = mutableMapOf<Int, Int>()
        val bucketSenders = mutableMapOf<Int, MutableList<ActivitySenderCount>>()
        val orderedGroups = counts.entries.sortedWith { left, right -> compareNullableInts(left.key, right.key) }

        for ((sqlBucket, bySender) in orderedGroups) {
            val bucket = sqlBucket ?: 0
            val senders = resolveSenders(bySender, jidByRowId)
            bucketCounts[bucket] = (bucketCounts[bucket] ?: 0) + senders.sumOf { it.count }
            bucketSenders.getOrPut(bucket) { mutableListOf() }.addAll(senders)
        }

        return bucketCounts.keys.sorted().map { bucket ->
            ActivityBucket(
                bucket = bucket,
                count = bucketCounts.getValue(bucket),
                senderBreakdown = bucketSenders.getValue(bucket).sortedByDescending { it.count },
            )
        }
    }

    private fun toMonthBuckets(
        counts: Map<String?, Map<ActivitySenderKey, Int>>,
        jidByRowId: Map<Long, String?>,
    ): List<ActivityMonthBucket> {
        val monthCounts = mutableMapOf<String, Int>()
        val monthSenders = mutableMapOf<String, MutableList<ActivitySenderCount>>()
        val orderedGroups = counts.entries.sortedWith { left, right -> compareNullableStrings(left.key, right.key) }

        for ((sqlMonth, bySender) in orderedGroups) {
            val month = sqlMonth ?: ""
            val senders = resolveSenders(bySender, jidByRowId)
            monthCounts[month] = (monthCounts[month] ?: 0) + senders.sumOf { it.count }
            monthSenders.getOrPut(month) { mutableListOf() }.addAll(senders)
        }

        return monthCounts.keys.sorted().map { month ->
            ActivityMonthBucket(
                month = month,
                count = monthCounts.getValue(month),
                senderBreakdown = monthSenders.getValue(month).sortedByDescending { it.count },
            )
        }
    }

    private fun resolveSenders(
        counts: Map<ActivitySenderKey, Int>,
        jidByRowId: Map<Long, String?>,
    ): List<ActivitySenderCount> {
        val resolved = LinkedHashMap<String?, Int>()
        counts.forEach { (sender, count) ->
            val jid =
                when (sender) {
                    ActivitySenderKey.Me -> CURRENT_USER_JID
                    ActivitySenderKey.Unknown -> null
                    is ActivitySenderKey.JidRow -> jidByRowId[sender.rowId]
                }
            resolved[jid] = (resolved[jid] ?: 0) + count
        }

        return resolved.entries
            .sortedWith { left, right ->
                val countOrder = right.value.compareTo(left.value)
                if (countOrder != 0) countOrder else compareNullableStrings(left.key, right.key)
            }
            .map { ActivitySenderCount(it.key ?: UNKNOWN_JID, it.value) }
    }

    private fun compareNullableInts(
        left: Int?,
        right: Int?,
    ): Int =
        when {
            left == null && right == null -> 0
            left == null -> -1
            right == null -> 1
            else -> left.compareTo(right)
        }

    private fun compareNullableStrings(
        left: String?,
        right: String?,
    ): Int =
        when {
            left == null && right == null -> 0
            left == null -> -1
            right == null -> 1
            else -> compareCodePoints(left, right)
        }

    private fun compareCodePoints(
        left: String,
        right: String,
    ): Int {
        var leftIndex = 0
        var rightIndex = 0
        while (leftIndex < left.length && rightIndex < right.length) {
            val leftCodePoint = left.codePointAt(leftIndex)
            val rightCodePoint = right.codePointAt(rightIndex)
            if (leftCodePoint != rightCodePoint) return leftCodePoint.compareTo(rightCodePoint)
            leftIndex += Character.charCount(leftCodePoint)
            rightIndex += Character.charCount(rightCodePoint)
        }
        return (left.length - leftIndex).compareTo(right.length - rightIndex)
    }

    companion object {
        const val CURRENT_USER_JID = "me@s.whatsapp.net"
        const val UNKNOWN_JID = "unknown"
    }
}
