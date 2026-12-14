package dev.alvihn.smsparser

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

/** Which way money moved relative to the account that sent the SMS. */
enum class Direction { DEBIT, CREDIT }

/**
 * What the message says happened, in the provider's own terms.
 *
 * The parser deliberately stops here. Whether something is an EXPENSE, INCOME or a TRANSFER
 * between your own accounts is decided later by the classification layer, because it often
 * needs a second message (a bank debit and a wallet deposit are the same 500,000).
 */
enum class TransactionKind {
    P2P_SEND,
    P2P_RECEIVE,
    AIRTEL_MONEY,
    MTN_MOMO,
    SALARY,
    MTN_DEPOSIT,
    AIRTEL_DEPOSIT,
    INTERNATIONAL_SEND,
    INTERNATIONAL_RECEIVE,
    MERCHANT_PAYMENT,
    CASH_WITHDRAWAL,
    WALLET_DEPOSIT,
    BANK_DEBIT,
    BANK_CREDIT,
    CARD_TOPUP,
    CARD_PURCHASE,
    CARD_WITHDRAWAL,
    CASH_DEPOSIT,
    NSSF_DEPOSIT,
    NSSF_WITHDRAWAL,
    /** Data, voice or SMS bundle charged to airtime. */
    BUNDLE_PURCHASE,
    /** Airtime bought from a wallet or bank account, for yourself or someone else. */
    AIRTIME_PURCHASE,
    /**
     * "You have requested a withdrawal ... approve it": an approval prompt, not a withdrawal.
     * No money has moved yet; the "You have withdrawn" message that follows is the real one.
     */
    WITHDRAWAL_REQUEST,
    /** A bill (electricity, water, TV) paid from a wallet, confirmed in that wallet's own SMS. */
    BILL_PAYMENT,
    /**
     * The biller's own receipt, sent from the biller's sender ID (UEDCL). It doesn't say which
     * wallet paid, and that wallet sends its own payment message, so the receipt is never counted.
     */
    BILL_RECEIPT,
    /** Draft templates start here when the wording gives no clue; you pick the real kind when saving. */
    UNCLASSIFIED;

    /** Kinds that record something you may want to see but move no money of their own, so they never count in totals. */
    val isNoticeOnly: Boolean get() = this in NOTICE_ONLY

    private companion object {
        val NOTICE_ONLY by lazy { setOf(WITHDRAWAL_REQUEST, BILL_RECEIPT) }
    }
}

/**
 * One message format, described as data.
 *
 * [pattern] is a regex with named groups. Recognised group names become fields on
 * [ParsedTransaction]; any other named group lands in [ParsedTransaction.extras].
 * The placeholder `{NUM}` expands to a money amount such as `16,000`, `500.0` or `49260.2`.
 */
@Serializable
data class ParserTemplate(
    val id: String,
    val account: String,
    val senderIds: List<String>,
    val kind: TransactionKind,
    val direction: Direction,
    val pattern: String,
    /** java.time pattern for the `date` group. Omit when the message carries no date. */
    val dateFormat: String? = null,
    /** Currency of `amount` unless the message has a `currency` group. */
    val currency: String = "UGX",
    /**
     * Currency the account itself is kept in, when it differs from [currency]: a card topped up
     * in UGX that pays in USD. Defaults to [currency].
     */
    val accountCurrency: String? = null,
    /** Other java.time patterns to try when the `date` group doesn't fit [dateFormat]. */
    val extraDateFormats: List<String> = emptyList(),
    /** ISO 3166 country code of the provider, such as "UG" or "KE". */
    val country: String? = null,
    /** Display name of the provider, such as "Safaricom M-PESA". Used in the coverage table. */
    val provider: String? = null,
    /** Where the wording comes from: "user sample", or the public source it was checked against. */
    val source: String? = null,
    val notes: String? = null,
    /** "bundled" ships with the app; "user" was created from the review inbox and is stored on the phone. */
    val origin: String = "bundled",
    /** Bumped every time the template changes, so only rows it produced need re-parsing. */
    val version: Int = 1,
)

data class ParsedTransaction(
    val templateId: String,
    val templateVersion: Int,
    val account: String,
    val sender: String,
    val kind: TransactionKind,
    val direction: Direction,
    val amount: BigDecimal,
    val currency: String,
    val fee: BigDecimal,
    val tax: BigDecimal,
    val counterparty: String?,
    /** Phone number, masked card or account number: whatever identifies the other side. */
    val counterpartyRef: String?,
    val providerTxnId: String?,
    /** Balance after the transaction, in the account's own currency. */
    val balanceAfter: BigDecimal?,
    /** Date printed in the message. Some formats (Airtel domestic send) have none, so use the SMS timestamp. */
    val messageDate: LocalDate?,
    val messageTime: LocalTime?,
    /** Numeric date where day and month could be swapped (06-07-2026), see [TimestampResolver]. */
    val dateIsAmbiguous: Boolean,
    val foreignAmount: BigDecimal?,
    val foreignCurrency: String?,
    val extras: Map<String, String>,
    /** Stable key for de-duplication across repeated inbox imports. */
    val dedupKey: String,
    val rawBody: String,
    /** Currency the account is kept in. Differs from [currency] only for a foreign-currency charge. */
    val accountCurrency: String = currency,
    /** ISO country code of the template that matched, when it has one. */
    val country: String? = null,
) {
    /**
     * Everything that left the account on a debit (amount + fee + tax).
     * Null when the amount is in a foreign currency: for a USD charge on a UGX card the real
     * cost is only knowable from the balance change, see [BalanceCheck.impliedCost].
     */
    val totalDebit: BigDecimal?
        get() = if (direction == Direction.DEBIT && isInAccountCurrency) amount + fee + tax else null

    /** False for a charge in another currency, whose real cost shows only in the balance change. */
    val isInAccountCurrency: Boolean get() = currency.equals(accountCurrency, ignoreCase = true)
}

sealed interface ParseResult {
    data class Parsed(val transaction: ParsedTransaction) : ParseResult

    data class Unparsed(
        val sender: String,
        val rawBody: String,
        val reason: Reason,
        val detail: String? = null,
        /**
         * True when the text mentions an amount of money. These go to the review inbox, whatever
         * the sender, because a new format often arrives from a sender ID you haven't seen yet.
         */
        val looksFinancial: Boolean = false,
        /**
         * Set with [Reason.UNVERIFIED_SENDER]: the bundled or user template whose wording the
         * message matches, even though the sender is not one of that template's sender IDs.
         */
        val matchedTemplateId: String? = null,
        /**
         * The sender is an ordinary phone number. Mobile money providers and banks send from
         * names, not personal numbers, so a money message from one is very likely a scam.
         */
        val senderIsPhoneNumber: Boolean = false,
    ) : ParseResult

    enum class Reason {
        /** No template is registered for this sender ID. Usually a non-financial SMS. */
        UNKNOWN_SENDER,
        /**
         * The wording matches a template, but the sender is not one of its sender IDs. Never
         * counted automatically: a fake "You have received UGX ..." SMS from a stranger looks
         * exactly like this. Either a real sender ID you haven't registered yet (add it with
         * [TemplateRegistry.withSenderAdded]) or a scam. See [matchedTemplateId].
         */
        UNVERIFIED_SENDER,
        /** Known financial sender, but no template matched. This is the one to look at: a new or changed format. */
        NO_TEMPLATE_MATCHED,
        /** A template matched but a field would not parse (bad number or date). Treat as a template bug. */
        FIELD_ERROR,
    }
}
