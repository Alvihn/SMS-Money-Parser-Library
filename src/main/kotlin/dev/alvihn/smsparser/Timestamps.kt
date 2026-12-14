package dev.alvihn.smsparser

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/*
 * Upgrade 3: one rule for when a transaction happened.
 *
 * Always store the time the SMS arrived. Then:
 *   message has date and time -> use it
 *   message has only a date   -> that date, with the arrival time if it arrived the same day,
 *                                otherwise midday (and flagged if it's far off)
 *   message has no date       -> the arrival time
 * and flag anything suspicious rather than silently trusting either clock.
 */

enum class TimeSource { MESSAGE, MESSAGE_DATE_WITH_RECEIVED_TIME, MESSAGE_DATE_AT_NOON, RECEIVED }

enum class TimeFlag {
    /** Message time and arrival differ by more than a day. A delayed SMS, or a wrong date format. */
    FAR_FROM_RECEIVED,
    /** Message claims a time after the phone received it. Clock or format problem. */
    AFTER_RECEIVED,
    /** Numeric date where reading day and month the other way round lands closer to arrival. */
    POSSIBLE_DAY_MONTH_SWAP,
}

data class ResolvedTime(
    val occurredAt: LocalDateTime,
    val receivedAt: LocalDateTime,
    val source: TimeSource,
    val flags: Set<TimeFlag>,
)

data class OrderingConflict(
    val account: String,
    val earlierId: String,
    val laterId: String,
    val earlierIdTime: LocalDateTime,
    val laterIdTime: LocalDateTime,
)

object TimestampResolver {

    val KAMPALA: ZoneId = ZoneId.of("Africa/Kampala")

    private val FAR = Duration.ofDays(1)
    private val CLOCK_SKEW = Duration.ofMinutes(10)

    @JvmStatic
    @JvmOverloads
    fun resolve(t: ParsedTransaction, receivedAt: Instant, zone: ZoneId = ZoneId.systemDefault()): ResolvedTime {
        val received = LocalDateTime.ofInstant(receivedAt, zone)
        val date = t.messageDate ?: return ResolvedTime(received, received, TimeSource.RECEIVED, emptySet())

        val (occurred, source) = when {
            t.messageTime != null -> date.atTime(t.messageTime) to TimeSource.MESSAGE
            date == received.toLocalDate() -> date.atTime(received.toLocalTime()) to TimeSource.MESSAGE_DATE_WITH_RECEIVED_TIME
            else -> date.atTime(12, 0) to TimeSource.MESSAGE_DATE_AT_NOON
        }

        val flags = mutableSetOf<TimeFlag>()
        val gap = Duration.between(occurred, received)
        if (gap.abs() > FAR) flags += TimeFlag.FAR_FROM_RECEIVED
        if (gap.isNegative && gap.abs() > CLOCK_SKEW) flags += TimeFlag.AFTER_RECEIVED
        if (t.dateIsAmbiguous && TimeFlag.FAR_FROM_RECEIVED in flags) {
            val swapped = LocalDate.of(date.year, date.dayOfMonth, date.monthValue).atTime(occurred.toLocalTime())
            if (Duration.between(swapped, received).abs() < gap.abs()) flags += TimeFlag.POSSIBLE_DAY_MONTH_SWAP
        }
        return ResolvedTime(occurred, received, source, flags)
    }

    /**
     * Providers hand out transaction IDs in increasing order, so within one account a higher ID
     * should not carry an earlier time. When it does, one of the two timestamps is wrong. Your
     * card messages do this: #886102 at 09:26, then #886103 at 00:37 the same day.
     */
    fun orderingConflicts(items: List<Pair<ParsedTransaction, ResolvedTime>>): List<OrderingConflict> =
        items
            .filter { (t, _) -> t.providerTxnId?.all(Char::isDigit) == true }
            .groupBy { (t, _) -> t.account }
            .flatMap { (account, group) ->
                group.sortedBy { (t, _) -> t.providerTxnId!!.toBigInteger() }
                    .zipWithNext()
                    .filter { (a, b) -> Duration.between(b.second.occurredAt, a.second.occurredAt) > CLOCK_SKEW }
                    .map { (a, b) ->
                        OrderingConflict(account, a.first.providerTxnId!!, b.first.providerTxnId!!, a.second.occurredAt, b.second.occurredAt)
                    }
            }
}
