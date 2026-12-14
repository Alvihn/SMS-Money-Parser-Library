package com.example.expenses.sms

import android.content.Context
import dev.alvihn.smsparser.ParseResult
import dev.alvihn.smsparser.ParsedTransaction
import dev.alvihn.smsparser.ReplayCheck
import dev.alvihn.smsparser.TemplateRegistry
import dev.alvihn.smsparser.TimestampResolver
import java.time.Instant

/**
 * Where every SMS goes. Three outcomes:
 *  - a trusted transaction, saved straight away;
 *  - something to show the person in a review inbox (a money message from a sender the app
 *    doesn't trust, a new format, or a replay warning);
 *  - nothing, for ordinary messages.
 */
class TransactionIntake private constructor(private val store: Store) {

    /** Your own persistence. Room works well; these are the only calls the intake needs. */
    interface Store {
        fun userTemplatesJson(): String?
        fun saveUserTemplatesJson(json: String)
        fun recentlySeen(account: String): List<ReplayCheck.Seen>
        fun save(transaction: ParsedTransaction, occurredAt: java.time.LocalDateTime, seen: ReplayCheck.Seen)
        fun addToReview(sender: String, body: String, receivedAt: Instant, why: String, templateId: String?)
    }

    // Bundled templates plus any the person confirmed on the phone.
    private var registry = TemplateRegistry.load(store.userTemplatesJson())
    private var parser = registry.parser()
    private val replayCheck = ReplayCheck()

    fun accept(sender: String, body: String, receivedAt: Instant) {
        when (val result = parser.parse(sender, body)) {
            is ParseResult.Parsed -> {
                val t = result.transaction
                val findings = replayCheck.check(t, receivedAt, store.recentlySeen(t.account))
                when {
                    findings.isEmpty() -> {
                        val time = TimestampResolver.resolve(t, receivedAt)
                        store.save(t, time.occurredAt, ReplayCheck.Seen.of(t, receivedAt))
                    }
                    // The inbox was imported twice: drop it quietly.
                    findings.all { it.signal == ReplayCheck.Signal.EXACT_DUPLICATE } -> Unit
                    // Anything else is worth a look: never hide it, never count it silently.
                    else -> store.addToReview(sender, body, receivedAt, findings.joinToString { it.detail }, t.templateId)
                }
            }
            is ParseResult.Unparsed -> when {
                result.reason == ParseResult.Reason.UNVERIFIED_SENDER && result.senderIsPhoneNumber ->
                    store.addToReview(sender, body, receivedAt, "Looks like a payment but came from a phone number: probably a scam", result.matchedTemplateId)
                result.reason == ParseResult.Reason.UNVERIFIED_SENDER ->
                    store.addToReview(sender, body, receivedAt, "Known wording from a sender the app doesn't trust yet", result.matchedTemplateId)
                result.looksFinancial ->
                    store.addToReview(sender, body, receivedAt, "Mentions money but no format matched", null)
                else -> Unit // ordinary SMS
            }
        }
    }

    /**
     * Called from the review inbox when the person confirms that a flagged message really came
     * from their bank or wallet. Phone numbers are refused by the library.
     */
    fun trustSender(templateId: String, sender: String) {
        registry = registry.withSenderAdded(templateId, sender)
        parser = registry.parser()
        store.saveUserTemplatesJson(registry.userTemplatesJson())
    }

    companion object {
        @Volatile private var instance: TransactionIntake? = null
        fun get(context: Context): TransactionIntake =
            instance ?: synchronized(this) {
                instance ?: TransactionIntake(TODO("Provide your Store implementation")).also { instance = it }
            }
    }
}
