package dev.alvihn.smsparser

import java.math.BigDecimal

/**
 * Uses the balance printed in each SMS as a free integrity check.
 *
 * If you know the balance after one transaction, you can predict the balance after the next.
 * When the prediction is off, a message is missing (deleted SMS, a transaction on another
 * channel) or a template extracted a wrong number. Either way you want to know.
 */
object BalanceCheck {

    /** Rounding noise to ignore. MTN balances carry decimals like 49260.2 that fees don't explain. */
    private val TOLERANCE = BigDecimal.ONE

    data class Gap(
        val previous: ParsedTransaction,
        val next: ParsedTransaction,
        val expectedBalance: BigDecimal,
        val actualBalance: BigDecimal,
    ) {
        /** Positive: money left the account that no message explains. Negative: unexplained money arrived. */
        val unexplained: BigDecimal get() = expectedBalance - actualBalance
    }

    /** Balance you'd expect after [txn], or null if that can't be computed (foreign-currency amount). */
    fun expectedAfter(balanceBefore: BigDecimal, txn: ParsedTransaction): BigDecimal? = when (txn.direction) {
        Direction.DEBIT -> txn.totalDebit?.let { balanceBefore - it }
        Direction.CREDIT -> if (txn.isInAccountCurrency) balanceBefore + txn.amount - txn.fee - txn.tax else null
    }

    /**
     * What a transaction actually cost in the account currency, read off the balance change.
     * This is the honest number for a USD card charge because it includes the FX markup.
     */
    fun impliedCost(balanceBefore: BigDecimal, txn: ParsedTransaction): BigDecimal? =
        txn.balanceAfter?.let { balanceBefore - it }

    /**
     * Walks transactions for a single account, in chronological order, and reports every
     * place where the printed balance disagrees with the predicted one.
     */
    fun findGaps(chronological: List<ParsedTransaction>): List<Gap> {
        require(chronological.map { it.account }.distinct().size <= 1) { "findGaps expects one account at a time" }
        return chronological.zipWithNext().mapNotNull { (prev, next) ->
            val before = prev.balanceAfter ?: return@mapNotNull null
            val actual = next.balanceAfter ?: return@mapNotNull null
            val expected = expectedAfter(before, next) ?: return@mapNotNull null
            if ((expected - actual).abs() > TOLERANCE) Gap(prev, next, expected, actual) else null
        }
    }
}
