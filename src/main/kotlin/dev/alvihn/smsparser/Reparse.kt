package dev.alvihn.smsparser

import java.math.BigDecimal
import java.time.Instant

/*
 * Upgrade 1: re-parsing never touches your edits.
 *
 * A stored transaction has two halves that never mix:
 *   - ParsedTransaction: facts a template pulled out of the SMS. Disposable; the Reparser
 *     regenerates it whenever the template changes.
 *   - UserOverrides: what you changed by hand. Only you write it; the Reparser never sees it.
 * The screen shows EffectiveTransaction: your override when you set one, the parsed value otherwise.
 *
 * In Room this is two tables keyed by message id, or one table with override_* columns that the
 * re-parse update statement leaves out.
 */

/** How a transaction counts in your totals. Decided later from the kind, transfer matching, or you. */
enum class Classification { EXPENSE, INCOME, TRANSFER }

data class UserOverrides(
    val categoryId: String? = null,
    val classification: Classification? = null,
    val counterpartyLabel: String? = null,
    val note: String? = null,
    /** Hide from totals without deleting (a duplicate you spotted, a reversal). */
    val excluded: Boolean = false,
) {
    val isEmpty: Boolean get() = this == NONE

    companion object {
        val NONE = UserOverrides()
    }
}

/** An SMS as stored, before or after parsing. Raw messages are never deleted. */
data class StoredMessage(val id: Long, val sender: String, val body: String, val receivedAt: Instant)

/** What the UI shows. Built on read, never stored. */
data class EffectiveTransaction(
    val messageId: Long,
    val parsed: ParsedTransaction,
    val overrides: UserOverrides,
    val suggestedClassification: Classification?,
) {
    val counterparty: String? get() = overrides.counterpartyLabel ?: parsed.counterparty
    val classification: Classification? get() = overrides.classification ?: suggestedClassification
    val categoryId: String? get() = overrides.categoryId
    val amount: BigDecimal get() = parsed.amount
    val excluded: Boolean get() = overrides.excluded
}

object Reparser {

    sealed interface Outcome {
        val messageId: Long

        /** Its template hasn't changed; nothing parsed, nothing written. */
        data class Unchanged(override val messageId: Long) : Outcome

        /** Re-parsed with a newer template. Write these parsed fields; leave overrides alone. */
        data class Updated(override val messageId: Long, val previous: ParsedTransaction, val parsed: ParsedTransaction) : Outcome {
            /** Fields whose value changed, for a "what did this fix change" note. */
            val changedFields: List<String>
                get() = FIELDS.filter { (_, get) -> get(previous) != get(parsed) }.map { it.first }
        }

        /** Was in the review inbox; a template now covers it. */
        data class NewlyParsed(override val messageId: Long, val parsed: ParsedTransaction) : Outcome

        /** Still no template. Stays in the review inbox if it looks financial. */
        data class StillUnparsed(override val messageId: Long, val result: ParseResult.Unparsed) : Outcome

        /**
         * Used to parse and no longer does (template removed or broken). Keep the old parsed row
         * and flag it; never delete a transaction because a template regressed.
         */
        data class Lost(override val messageId: Long, val previous: ParsedTransaction, val result: ParseResult.Unparsed) : Outcome
    }

    /**
     * Decides what to do with every stored message after templates change.
     *
     * Deliberately takes no overrides: it cannot overwrite your edits because it never sees them.
     * Rows whose template id and version are unchanged are skipped without parsing, so after a
     * one-template fix only that template's rows (plus the review inbox) are touched.
     */
    fun plan(
        messages: List<StoredMessage>,
        existing: Map<Long, ParsedTransaction>,
        registry: TemplateRegistry,
    ): List<Outcome> {
        val parser = registry.parser()
        return messages.map { m ->
            val previous = existing[m.id]
            if (previous != null && registry.version(previous.templateId) == previous.templateVersion) {
                return@map Outcome.Unchanged(m.id)
            }
            when (val result = parser.parse(m.sender, m.body)) {
                is ParseResult.Parsed ->
                    if (previous == null) Outcome.NewlyParsed(m.id, result.transaction)
                    else Outcome.Updated(m.id, previous, result.transaction)
                is ParseResult.Unparsed ->
                    if (previous == null) Outcome.StillUnparsed(m.id, result)
                    else Outcome.Lost(m.id, previous, result)
            }
        }
    }

    private val FIELDS: List<Pair<String, (ParsedTransaction) -> Any?>> = listOf(
        "amount" to { t -> t.amount.stripTrailingZeros() },
        "fee" to { t -> t.fee.stripTrailingZeros() },
        "tax" to { t -> t.tax.stripTrailingZeros() },
        "balance" to { t -> t.balanceAfter?.stripTrailingZeros() },
        "counterparty" to { t -> t.counterparty },
        "counterpartyRef" to { t -> t.counterpartyRef },
        "kind" to { t -> t.kind },
        "direction" to { t -> t.direction },
        "date" to { t -> t.messageDate },
        "time" to { t -> t.messageTime },
        "transactionId" to { t -> t.providerTxnId },
    )
}
