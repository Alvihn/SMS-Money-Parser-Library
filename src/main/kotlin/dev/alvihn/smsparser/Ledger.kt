package dev.alvihn.smsparser

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.LocalDateTime

enum class AccountType { MOBILE_MONEY, BANK, AIRTIME, CASH, INVESTMENT }

data class Account(val id: String, val name: String, val type: AccountType, val aliases: List<String> = emptyList()) {
    fun isNamedIn(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val t = text.uppercase()
        return (aliases + name).any { it.isNotBlank() && t.contains(it.uppercase()) }
    }
}

object DefaultAccounts {
    val AIRTEL = Account("AIRTEL_MONEY", "Airtel Money", AccountType.MOBILE_MONEY, aliases = listOf("AirtelMoney"))
    val MTN = Account("MTN_MOMO", "MTN MoMo", AccountType.MOBILE_MONEY, aliases = listOf("MTNMobMoney"))
    val PEARL = Account("PEARL_BANK", "Pearl Bank", AccountType.BANK, aliases = listOf("PEARL BANK"))
    val MTN_AIRTIME = Account("MTN_AIRTIME", "MTN airtime", AccountType.AIRTIME)
    val AIRTEL_AIRTIME = Account("AIRTEL_AIRTIME", "Airtel airtime", AccountType.AIRTIME)
    val CASH = Account("CASH", "Cash", AccountType.CASH)
    val NSSF = Account("NSSF", "NSSF", AccountType.INVESTMENT, aliases = listOf("NSSF"))

    val ALL = listOf(AIRTEL, MTN, PEARL, MTN_AIRTIME, AIRTEL_AIRTIME, NSSF)
}

data class LedgerInput(
    val id: Long,
    val parsed: ParsedTransaction,
    val occurredAt: LocalDateTime,
    val overrides: UserOverrides = UserOverrides.NONE,
)

enum class Confidence { HIGH, MEDIUM }

data class TransferMatch(
    val outId: Long,
    val inId: Long,
    val fromAccount: String,
    val toAccount: String,
    val confidence: Confidence,
    val minutesApart: Long,
    val reason: String,
)

object TransferMatcher {
    private val OUT_KINDS = setOf(TransactionKind.BANK_DEBIT, TransactionKind.P2P_SEND)
    private val IN_KINDS = setOf(TransactionKind.WALLET_DEPOSIT, TransactionKind.P2P_RECEIVE, TransactionKind.BANK_CREDIT, TransactionKind.MTN_DEPOSIT, TransactionKind.AIRTEL_DEPOSIT)
    val WINDOW: Duration = Duration.ofMinutes(30)
    
    fun match(
        items: List<LedgerInput>,
        accounts: List<Account> = DefaultAccounts.ALL,
        confirmed: Set<Pair<Long, Long>> = emptySet(),
        rejected: Set<Pair<Long, Long>> = emptySet(),
    ): List<TransferMatch> {
        val byId = items.associateBy { it.id }
        val accountById = accounts.associateBy { it.id }
        fun eligible(i: LedgerInput) = i.overrides.classification in setOf(null, Classification.TRANSFER) && !i.overrides.excluded
        val outs = items.filter { it.parsed.direction == Direction.DEBIT && it.parsed.kind in OUT_KINDS && eligible(it) }
        val ins = items.filter { it.parsed.direction == Direction.CREDIT && it.parsed.kind in IN_KINDS && eligible(it) }

        data class Candidate(val out: LedgerInput, val inn: LedgerInput, val minutes: Long, val named: Boolean)
        val candidates = outs.flatMap { o ->
            ins.mapNotNull { i ->
                if (o.parsed.account == i.parsed.account) return@mapNotNull null
                if (o.parsed.amount.compareTo(i.parsed.amount) != 0) return@mapNotNull null
                if ((o.id to i.id) in rejected) return@mapNotNull null
                val gap = Duration.between(o.occurredAt, i.occurredAt)
                if (gap < Duration.ofMinutes(5).negated() || gap > WINDOW) return@mapNotNull null
                val named = accountById[o.parsed.account]?.isNamedIn(i.parsed.counterparty) == true ||
                    accountById[i.parsed.account]?.let { it.isNamedIn(o.parsed.counterparty) || it.isNamedIn(o.parsed.counterpartyRef) } == true
                Candidate(o, i, gap.abs().toMinutes(), named)
            }
        }
        val outCount = candidates.groupingBy { it.out.id }.eachCount()
        val inCount = candidates.groupingBy { it.inn.id }.eachCount()
        val used = mutableSetOf<Long>()
        val result = mutableListOf<TransferMatch>()

        for ((outId, inId) in confirmed) {
            val o = byId[outId] ?: continue
            val i = byId[inId] ?: continue
            used += outId; used += inId
            result += TransferMatch(outId, inId, o.parsed.account, i.parsed.account, Confidence.HIGH, Duration.between(o.occurredAt, i.occurredAt).abs().toMinutes(), "Confirmed")
        }

        for (c in candidates.sortedWith(compareBy({ !it.named }, { it.minutes }))) {
            if (c.out.id in used || c.inn.id in used) continue
            used += c.out.id; used += c.inn.id
            val confidence = if (outCount[c.out.id] == 1 && inCount[c.inn.id] == 1 && (c.named || c.minutes <= 10)) Confidence.HIGH else Confidence.MEDIUM
            val reason = when {
                outCount[c.out.id]!! > 1 || inCount[c.inn.id]!! > 1 -> "Matched - other transactions could also match"
                c.named -> "Matched - names your other account"
                else -> "Matched by amount and time"
            }
            result += TransferMatch(c.out.id, c.inn.id, c.out.parsed.account, c.inn.parsed.account, confidence, c.minutes, reason)
        }
        return result
    }
}

enum class DecisionSource { YOU, NOTICE_ONLY, TRANSFER_MATCH, OWN_ACCOUNT_NAMED, CASH_WITHDRAWAL, INTEREST_RULE, KIND_DEFAULT, UNDECIDED }

data class LedgerLine(
    val id: Long,
    val account: String,
    val direction: Direction,
    val occurredAt: LocalDateTime,
    val classification: Classification?,
    /** In the account's own currency; null for a foreign charge whose cost the balance can't show yet. */
    val amount: BigDecimal?,
    val fees: BigDecimal,
    val tax: BigDecimal,
    val balanceAfter: BigDecimal?,
    val counterparty: String?,
    val counterpartyRef: String? = null,
    val providerTxnId: String? = null,
    val note: String? = null,
    val categoryId: String?,
    val otherAccount: String?,
    val transferPair: Pair<Long, Long>?,
    val source: DecisionSource,
    val reason: String,
    val needsReview: Boolean,
    val excluded: Boolean,
    /** Currency of [amount], [fees], [tax] and [balanceAfter]: the account's own currency. */
    val currency: String = "UGX",
)

data class Totals(
    val spent: BigDecimal,
    val fees: BigDecimal,
    val tax: BigDecimal,
    val received: BigDecimal,
    val movedBetweenAccounts: BigDecimal,
    val needsReview: Int,
) {
    val totalOut: BigDecimal get() = spent + fees + tax
    val savings: BigDecimal get() = received.subtract(totalOut)
    val savingsRate: Int get() = if (received.signum() <= 0) 0 else savings.multiply(BigDecimal(100)).divide(received, 0, RoundingMode.HALF_UP).toInt()
}

object Ledger {

    fun build(
        items: List<LedgerInput>,
        matches: List<TransferMatch>,
        accounts: List<Account> = DefaultAccounts.ALL,
    ): List<LedgerLine> {
        val matchByTxn = matches.flatMap { listOf(it.outId to it, it.inId to it) }.toMap()
        val lastBalanceByAccount = mutableMapOf<String, BigDecimal>()
        
        return items.map { item ->
            val p = item.parsed
            val o = item.overrides
            val sameCurrency = p.isInAccountCurrency
            val prevBalance = lastBalanceByAccount[p.account]
            val amount = if (sameCurrency) p.amount else prevBalance?.let { BalanceCheck.impliedCost(it, p) }
            val fees = if (sameCurrency) p.fee else BigDecimal.ZERO
            val tax = if (sameCurrency) p.tax else BigDecimal.ZERO
            val match = matchByTxn[item.id]
            val ownAccount = accounts.firstOrNull { it.id != p.account && it.isNamedIn(p.counterparty) }

            p.balanceAfter?.let { lastBalanceByAccount[p.account] = it }

            val isDuplicatePayment = (p.kind == TransactionKind.MERCHANT_PAYMENT || (p.counterparty != null && p.counterparty.equals("BUSINESS", ignoreCase = true)) || p.rawBody.uppercase().startsWith("PAID.")) &&
                items.any { other ->
                    other.id != item.id &&
                    !other.parsed.kind.isNoticeOnly &&
                    other.parsed.direction == Direction.DEBIT &&
                    other.parsed.amount.compareTo(p.amount) == 0 &&
                    Duration.between(item.occurredAt, other.occurredAt).abs().toMinutes() <= 10 &&
                    (other.parsed.kind == TransactionKind.BUNDLE_PURCHASE || (other.parsed.counterparty != null && !other.parsed.counterparty.equals("BUSINESS", ignoreCase = true)))
                }

            val auto: Decision = when {
                p.kind.isNoticeOnly -> Decision(null, DecisionSource.NOTICE_ONLY, noticeReason(p))
                match != null -> Decision(Classification.TRANSFER, DecisionSource.TRANSFER_MATCH, "Matched transfer", review = match.confidence != Confidence.HIGH, other = if (match.outId == item.id) match.toAccount else match.fromAccount)
                p.kind == TransactionKind.CASH_WITHDRAWAL -> Decision(Classification.TRANSFER, DecisionSource.CASH_WITHDRAWAL, "Cash withdrawal moves money to your cash", other = DefaultAccounts.CASH.id)
                p.kind in setOf(TransactionKind.CASH_DEPOSIT, TransactionKind.MTN_DEPOSIT, TransactionKind.AIRTEL_DEPOSIT) && ownAccount == null ->
                    Decision(Classification.TRANSFER, DecisionSource.CASH_WITHDRAWAL, "Cash deposit moves money from cash", other = DefaultAccounts.CASH.id)
                p.kind == TransactionKind.NSSF_DEPOSIT -> Decision(Classification.TRANSFER, DecisionSource.KIND_DEFAULT, "NSSF Deposit", other = DefaultAccounts.NSSF.id)
                p.kind == TransactionKind.NSSF_WITHDRAWAL -> Decision(Classification.TRANSFER, DecisionSource.KIND_DEFAULT, "NSSF Payout", other = DefaultAccounts.NSSF.id)
                ownAccount != null -> Decision(Classification.TRANSFER, DecisionSource.OWN_ACCOUNT_NAMED, "${if(p.direction == Direction.DEBIT) "To" else "From"} your account ${ownAccount.name}", other = ownAccount.id)
                p.direction == Direction.CREDIT && p.counterparty?.contains("INTEREST", ignoreCase = true) == true -> Decision(Classification.INCOME, DecisionSource.INTEREST_RULE, "Interest paid to you")
                else -> byKind(p)
            }
            val decided = if (o.classification != null) Decision(o.classification, DecisionSource.YOU, "Manual override", other = auto.other.takeIf { o.classification == Classification.TRANSFER }) else auto

            LedgerLine(
                id = item.id, account = p.account, direction = p.direction, occurredAt = item.occurredAt,
                classification = decided.c, amount = amount, fees = fees, tax = tax, balanceAfter = if (sameCurrency) p.balanceAfter else null,
                currency = p.accountCurrency,
                counterparty = o.counterpartyLabel ?: p.counterparty, counterpartyRef = p.counterpartyRef, providerTxnId = p.providerTxnId, note = o.note, categoryId = o.categoryId, otherAccount = decided.other,
                transferPair = match?.let { it.outId to it.inId }, source = decided.src, reason = decided.why,
                needsReview = decided.src !in setOf(DecisionSource.YOU, DecisionSource.NOTICE_ONLY) && (decided.review || decided.c == null || amount == null),
                excluded = o.excluded || decided.src == DecisionSource.NOTICE_ONLY || isDuplicatePayment || p.kind == TransactionKind.NSSF_DEPOSIT || p.kind == TransactionKind.NSSF_WITHDRAWAL || p.account == DefaultAccounts.NSSF.id,
            )
        }
    }

    private fun noticeReason(p: ParsedTransaction): String = when (p.kind) {
        TransactionKind.WITHDRAWAL_REQUEST -> "Withdrawal approval request only; the withdrawal message counts the money"
        TransactionKind.BILL_RECEIPT -> "Biller's receipt only; the payment is counted from your wallet's message"
        else -> "Notice only; no money moved in this message"
    }

    private fun byKind(p: ParsedTransaction): Decision = when (p.kind) {
        TransactionKind.P2P_SEND, TransactionKind.INTERNATIONAL_SEND, TransactionKind.MERCHANT_PAYMENT, TransactionKind.BUNDLE_PURCHASE, TransactionKind.CARD_PURCHASE, TransactionKind.BILL_PAYMENT, TransactionKind.AIRTIME_PURCHASE ->
            Decision(Classification.EXPENSE, DecisionSource.KIND_DEFAULT, "Typical expense")
        TransactionKind.BANK_DEBIT ->
            Decision(Classification.EXPENSE, DecisionSource.KIND_DEFAULT, "Unmatched bank debit", review = true)
        TransactionKind.P2P_RECEIVE, TransactionKind.INTERNATIONAL_RECEIVE, TransactionKind.SALARY, TransactionKind.MTN_DEPOSIT, TransactionKind.AIRTEL_DEPOSIT, TransactionKind.WALLET_DEPOSIT, TransactionKind.BANK_CREDIT ->
            Decision(Classification.INCOME, DecisionSource.KIND_DEFAULT, "Typical income")
        else -> Decision(null, DecisionSource.UNDECIDED, "Unsure how to classify")
    }

    /**
     * Totals for lines in [from, to). Amounts in different currencies never add up, so pass
     * [currency] when your lines hold more than one, or use [totalsByCurrency].
     */
    fun totals(
        lines: List<LedgerLine>,
        from: LocalDateTime = LocalDateTime.MIN,
        to: LocalDateTime = LocalDateTime.MAX,
        currency: String? = null,
    ): Totals {
        val inRange = lines.filter {
            !it.excluded && it.occurredAt >= from && it.occurredAt < to &&
                (currency == null || it.currency.equals(currency, ignoreCase = true))
        }
        if (currency == null) {
            val currencies = inRange.map { it.currency.uppercase() }.toSet()
            require(currencies.size <= 1) { "Lines hold ${currencies.sorted()}: pass a currency or use totalsByCurrency" }
        }
        fun sum(c: Classification) = inRange.filter { it.classification == c }.mapNotNull { it.amount }.fold(BigDecimal.ZERO, BigDecimal::add)
        return Totals(
            spent = sum(Classification.EXPENSE),
            fees = inRange.fold(BigDecimal.ZERO) { acc, l -> acc + l.fees },
            tax = inRange.fold(BigDecimal.ZERO) { acc, l -> acc + l.tax },
            received = sum(Classification.INCOME),
            movedBetweenAccounts = inRange.filter { it.classification == Classification.TRANSFER && (it.transferPair == null || it.direction == Direction.DEBIT) }
                .mapNotNull { it.amount }.fold(BigDecimal.ZERO, BigDecimal::add),
            needsReview = inRange.count { it.needsReview },
        )
    }

    /** One [Totals] for each currency the lines are kept in. */
    fun totalsByCurrency(
        lines: List<LedgerLine>,
        from: LocalDateTime = LocalDateTime.MIN,
        to: LocalDateTime = LocalDateTime.MAX,
    ): Map<String, Totals> =
        lines.map { it.currency.uppercase() }.toSortedSet().associateWith { totals(lines, from, to, it) }
}

private data class Decision(val c: Classification?, val src: DecisionSource, val why: String, val review: Boolean = false, val other: String? = null)
