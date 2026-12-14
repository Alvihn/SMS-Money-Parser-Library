package dev.alvihn.smsparser

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/*
 * Catches the fake-alert tricks that a trusted sender ID alone doesn't stop.
 *
 * Fraud studies of mobile money (for example the USENIX Security 2026 paper on MTN MoMo in
 * Rwanda) describe people forwarding or re-sending an old genuine confirmation, editing the
 * amount in a copy, or replaying one from a different number. The sender check in
 * [SmsParser.parse] stops copies from personal numbers. This check looks at the message
 * against what the phone has already seen:
 *
 *   - the same transaction ID came before with a different amount or wording: edited copy
 *   - the message's own date is days older than when it arrived: forwarded old confirmation
 *   - the message claims a time after it arrived: clock trouble or a made-up date
 *   - the balance doesn't follow from the last known balance on that account: something's missing
 *
 * The same message arriving twice (a re-import of the inbox) is reported as [Signal.EXACT_DUPLICATE]
 * so the app can drop it quietly; everything else should be shown to the person, not hidden.
 */
class ReplayCheck @JvmOverloads constructor(
    /** How old a message may be when it arrives before it counts as forwarded or replayed. */
    private val maxAge: Duration = Duration.ofHours(48),
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    enum class Signal {
        /** Same account, same transaction ID, same text: the inbox was imported twice. Safe to drop. */
        EXACT_DUPLICATE,
        /** Same account and transaction ID as an earlier message, but the amount or wording differs. */
        REUSED_TRANSACTION_ID,
        /** The message's own date is older than [maxAge] when it arrives. */
        OLD_MESSAGE,
        /** The message's own date is after it arrived, beyond clock skew. */
        FUTURE_DATED,
        /** The balance printed in the message doesn't follow from the last balance seen on the account. */
        BALANCE_DOES_NOT_FOLLOW,
    }

    data class Finding(val signal: Signal, val detail: String)

    /** What the app keeps about each message it has already accepted, per account. */
    data class Seen(
        val account: String,
        val providerTxnId: String?,
        val amount: BigDecimal,
        val bodyHash: String,
        val balanceAfter: BigDecimal?,
        val receivedAt: Instant,
    ) {
        companion object {
            @JvmStatic
            fun of(t: ParsedTransaction, receivedAt: Instant) = Seen(
                t.account, t.providerTxnId, t.amount, bodyHash(t.rawBody), t.balanceAfter, receivedAt,
            )
        }
    }

    /**
     * @param seen earlier accepted messages; order doesn't matter
     * @return empty when nothing looks off
     */
    fun check(candidate: ParsedTransaction, receivedAt: Instant, seen: Collection<Seen>): List<Finding> {
        val out = mutableListOf<Finding>()
        val hash = bodyHash(candidate.rawBody)
        val sameAccount = seen.filter { it.account == candidate.account }

        candidate.providerTxnId?.let { tid ->
            val earlier = sameAccount.filter { it.providerTxnId == tid }
            if (earlier.any { it.bodyHash == hash }) {
                out += Finding(Signal.EXACT_DUPLICATE, "Transaction $tid was already imported")
            } else if (earlier.isNotEmpty()) {
                val before = earlier.first()
                val what = if (before.amount.compareTo(candidate.amount) != 0) "amount ${before.amount}, now ${candidate.amount}" else "different wording"
                out += Finding(Signal.REUSED_TRANSACTION_ID, "Transaction $tid was seen before with $what")
            }
        }

        val time = TimestampResolver.resolve(candidate, receivedAt, zone)
        if (time.source == TimeSource.MESSAGE || time.source == TimeSource.MESSAGE_DATE_AT_NOON) {
            val age = Duration.between(time.occurredAt, time.receivedAt)
            if (age > maxAge) out += Finding(Signal.OLD_MESSAGE, "Dated ${time.occurredAt}, but arrived ${time.receivedAt}: ${age.toHours()} hours later")
        }
        if (TimeFlag.AFTER_RECEIVED in time.flags) {
            out += Finding(Signal.FUTURE_DATED, "Dated ${time.occurredAt}, after it arrived at ${time.receivedAt}")
        }

        val previous = sameAccount
            .filter { it.balanceAfter != null && it.receivedAt <= receivedAt && it.bodyHash != hash }
            .maxByOrNull { it.receivedAt }
        val printed = candidate.balanceAfter
        if (previous != null && printed != null && out.none { it.signal == Signal.EXACT_DUPLICATE }) {
            val expected = BalanceCheck.expectedAfter(previous.balanceAfter!!, candidate)
            if (expected != null && (expected - printed).abs() > BigDecimal.ONE) {
                out += Finding(Signal.BALANCE_DOES_NOT_FOLLOW, "Expected a balance of $expected after this, the message says $printed")
            }
        }
        return out
    }

    companion object {
        internal fun bodyHash(body: String): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(SmsParser.normalize(body).toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}
