package dev.alvihn.smsparser

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LedgerTest {

    private val parser = SmsParser.fromClasspath()

    private fun eat(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0): Instant =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(TimestampResolver.KAMPALA).toInstant()

    private var nextId = 1L

    /** Parse, resolve the time with the one timestamp rule, and wrap as ledger input. */
    private fun input(sender: String, body: String, received: Instant, overrides: UserOverrides = UserOverrides.NONE): LedgerInput {
        val parsed = (parser.parse(sender, body) as ParseResult.Parsed).transaction
        return LedgerInput(nextId++, parsed, resolveInKampala(parsed, received).occurredAt, overrides)
    }

    private fun assertMoney(expected: String, actual: BigDecimal?) =
        assertTrue(actual != null && actual.compareTo(BigDecimal(expected)) == 0, "expected $expected but was $actual")

    /** Your September messages: Pearl Bank, Airtel and bundles. */
    private fun september(): List<LedgerInput> = listOf(
        input(Samples.BANK, Samples.BANK_DEBIT_105K, eat(2026, 9, 28, 14, 31)),
        input(Samples.BANK, Samples.BANK_DEBIT_500K, eat(2026, 9, 28, 14, 31, 40)),
        input(Samples.AIRTEL, Samples.AIRTEL_DEPOSIT_500K, eat(2026, 9, 28, 14, 34, 10)),
        input(Samples.AIRTEL, Samples.AIRTEL_DEPOSIT_15K, eat(2026, 9, 21, 18, 12, 20)),
        input(Samples.AIRTEL, Samples.AIRTEL_PAID_24A, eat(2026, 9, 24, 20, 18, 30)),
        input(Samples.AIRTEL, Samples.AIRTEL_PAID_24B, eat(2026, 9, 24, 21, 44, 30)),
        input(Samples.AIRTEL, Samples.AIRTEL_PAID_27, eat(2026, 9, 27, 8, 22, 30)),
        input(Samples.AIRTEL, Samples.AIRTEL_PAID_28, eat(2026, 9, 28, 20, 14, 30)),
        input(Samples.AIRTEL, Samples.AIRTEL_INTERNATIONAL, eat(2026, 9, 28, 17, 5)),
        input(Samples.AIRTEL, Samples.AIRTEL_SEND, eat(2026, 9, 20, 10, 0)),
        input(Samples.AIRTEL, Samples.AIRTEL_SEND_2, eat(2026, 9, 21, 10, 0)),
        input(Samples.AIRTEL, Samples.AIRTEL_SEND_EXTRA_SPACES, eat(2026, 9, 22, 10, 0)),
    ) + NewSamples.BUNDLES.mapIndexed { i, b -> input("MTN", b, eat(2026, 9, 22 + i, 9, 0)) }

    @Test
    fun `bank to airtel 500,000 is matched as one transfer`() {
        val items = september()
        val matches = TransferMatcher.match(items)

        val m = matches.single()
        assertEquals("PEARL_BANK", m.fromAccount)
        assertEquals("AIRTEL_MONEY", m.toAccount)
        assertEquals(Confidence.HIGH, m.confidence)
        assertEquals(2L, m.minutesApart)
        println("Match: ${m.reason}")
    }

    @Test
    fun `september totals, naive versus correct`() {
        val items = september()
        val lines = Ledger.build(items, TransferMatcher.match(items))
        val totals = Ledger.totals(lines)

        val naiveOut = items.filter { it.parsed.direction == Direction.DEBIT }.fold(BigDecimal.ZERO) { a, i -> a + i.parsed.amount + i.parsed.fee + i.parsed.tax }
        val naiveIn = items.filter { it.parsed.direction == Direction.CREDIT }.fold(BigDecimal.ZERO) { a, i -> a + i.parsed.amount }
        println("Naive:   out ${naiveOut.toPlainString()}, in ${naiveIn.toPlainString()}")
        println("Correct: spent ${totals.spent.toPlainString()} + fees ${totals.fees.toPlainString()} = ${totals.totalOut.toPlainString()}, " +
            "received ${totals.received.toPlainString()}, moved between your accounts ${totals.movedBetweenAccounts.toPlainString()}, to review ${totals.needsReview}")

        assertMoney("803800", naiveOut)
        assertMoney("515000", naiveIn)
        // 105,000 bank debit + 6,000 merchant + 117,300 Kenya + 69,000 sends + 4,000 bundles
        assertMoney("301300", totals.spent)
        assertMoney("2500", totals.fees)
        assertMoney("0", totals.received)
        assertMoney("515000", totals.movedBetweenAccounts)
        assertEquals(1, totals.needsReview, "only the unexplained 105,000 bank debit")

        val review = lines.single { it.needsReview }
        assertEquals(TransactionKind.BANK_DEBIT, items.first { it.id == review.id }.parsed.kind)
        println("Review: ${review.reason}")
    }

    @Test
    fun `a deposit that names your bank is a transfer even without the debit SMS`() {
        val lines = Ledger.build(september(), emptyList())
        val deposit = lines.first { it.amount?.compareTo(BigDecimal(15000)) == 0 }
        assertEquals(Classification.TRANSFER, deposit.classification)
        assertEquals(DecisionSource.OWN_ACCOUNT_NAMED, deposit.source)
        assertEquals("PEARL_BANK", deposit.otherAccount)
    }

    @Test
    fun `mtn withdrawal is a transfer to cash but its fee is spending, interest is income`() {
        val items = listOf(
            input(Samples.MTN, Samples.MTN_RECEIVE, eat(2026, 6, 20, 13, 51)),
            input(Samples.MTN, Samples.MTN_WITHDRAW, eat(2026, 6, 21, 13, 34)),
            input(Samples.MTN, NewSamples.INTEREST, eat(2026, 7, 22, 12, 28)),
        )
        val lines = Ledger.build(items, TransferMatcher.match(items))
        val totals = Ledger.totals(lines)

        assertEquals(listOf(DecisionSource.OWN_ACCOUNT_NAMED, DecisionSource.CASH_WITHDRAWAL, DecisionSource.INTEREST_RULE), lines.map { it.source })
        assertMoney("0", totals.spent)
        assertMoney("1030", totals.fees + totals.tax)
        assertMoney("10", totals.received)
        assertMoney("61000", totals.movedBetweenAccounts)
    }

    @Test
    fun `a withdrawal approval request is shown but never counted`() {
        val request = "Y'ello. You have requested a withdrawal of UGX 30,000 from AGENT DOE . Dial *165# and select My Approvals " +
            "to authorize the transaction.The total fee is UGX 1,030 inclusive of 0.5 percent tax.Transaction ID 41137025463."
        val items = listOf(
            input(Samples.MTN, request, eat(2026, 6, 21, 13, 32)),
            input(Samples.MTN, Samples.MTN_WITHDRAW, eat(2026, 6, 21, 13, 34)),
        )
        val lines = Ledger.build(items, TransferMatcher.match(items))
        val totals = Ledger.totals(lines)

        val prompt = lines[0]
        assertEquals(TransactionKind.WITHDRAWAL_REQUEST, items[0].parsed.kind)
        assertEquals(DecisionSource.NOTICE_ONLY, prompt.source)
        assertTrue(prompt.excluded)
        assertFalse(prompt.needsReview, "nothing to decide: the real withdrawal follows")
        assertMoney("30000", totals.movedBetweenAccounts)
        assertMoney("1030", totals.fees + totals.tax)
        assertEquals(0, totals.needsReview)
    }

    private val uedclToken =
        "UEDCL has received UGX 100,000 for Ref: 10000000001 .Light Token: 11112222333344445555, APC : APCUG000000000000001 for JOHN DOE. 2026-05-05 21:08:27"
    private val momoPayUedcl =
        "You have paid UGX 100,000 to UEDCL. Fee: UGX 0, Tax: UGX 0. New balance: UGX 50,000. ID: 12345679."

    @Test
    fun `electricity bought through MTN is spending on the MTN account`() {
        val items = listOf(input(Samples.MTN, uedclToken, eat(2026, 5, 5, 21, 9)))
        val line = Ledger.build(items, TransferMatcher.match(items)).single()

        assertEquals(TransactionKind.BILL_PAYMENT, items[0].parsed.kind)
        assertEquals("MTN_MOMO", line.account)
        assertEquals(Classification.EXPENSE, line.classification)
    }

    @Test
    fun `the UEDCL receipt and the wallet's payment message count the token once`() {
        val items = listOf(
            input("UEDCL", uedclToken, eat(2026, 5, 5, 21, 9)),
            input(Samples.MTN, momoPayUedcl, eat(2026, 5, 5, 21, 8)),
        )
        val lines = Ledger.build(items, TransferMatcher.match(items))

        assertEquals(DecisionSource.NOTICE_ONLY, lines[0].source)
        assertTrue(lines[0].excluded)
        assertFalse(lines[1].excluded, "a receipt never cancels the real payment")
        assertMoney("100000", Ledger.totals(lines).spent)
    }

    @Test
    fun `the token message from the wallet and its payment message count once`() {
        val items = listOf(
            input(Samples.MTN, uedclToken, eat(2026, 5, 5, 21, 9)),
            input(Samples.MTN, momoPayUedcl, eat(2026, 5, 5, 21, 8)),
        )
        assertMoney("100000", Ledger.totals(Ledger.build(items, TransferMatcher.match(items))).spent)
    }

    @Test
    fun `usd card charge costs its balance change, the top-up needs a source`() {
        val items = listOf(
            input(Samples.CARD, Samples.CARD_TOPUP, eat(2026, 7, 6, 9, 27)),
            input(Samples.CARD, Samples.CARD_PURCHASE, eat(2026, 7, 6, 9, 40)),
        )
        val lines = Ledger.build(items, TransferMatcher.match(items))

        val charge = lines[1]
        assertEquals(Classification.EXPENSE, charge.classification)
        assertMoney("78589", charge.amount)
        val topUp = lines[0]
        assertNull(topUp.classification)
        assertTrue(topUp.needsReview)
        assertMoney("78589", Ledger.totals(lines).spent)
    }

    @Test
    fun `sending to your own number on another network is recognised`() {
        val mtnWithAlias = DefaultAccounts.MTN.copy(aliases = listOf("256700000001"))
        val accounts = DefaultAccounts.ALL.map { if (it.id == mtnWithAlias.id) mtnWithAlias else it }
        val selfReceive = "You have received UGX 16,000 from ALVIHN T 256700000001 on 2026-09-20 10:01:00. fee:0. Reason: . New balance: UGX 20,000. ID: 42999000001. Dial *165# or use the MoMo app."
        val items = listOf(
            input(Samples.AIRTEL, Samples.AIRTEL_SEND, eat(2026, 9, 20, 10, 0)),
            input(Samples.MTN, selfReceive, eat(2026, 9, 20, 10, 1, 5)),
        )

        val m = TransferMatcher.match(items, accounts).single()
        assertEquals(Confidence.HIGH, m.confidence)
        assertTrue("names your other account" in m.reason)
        val totals = Ledger.totals(Ledger.build(items, listOf(m), accounts))
        assertMoney("0", totals.spent)
        assertMoney("500", totals.fees)
    }

    @Test
    fun `a debit after the deposit can't be its source`() {
        val late = input(Samples.BANK, "UGX 500,000.00 debited from A/C 1**234 Through E-Banking. Date:28-09-2026 14:40:02", eat(2026, 9, 28, 14, 40, 30))
        val m = TransferMatcher.match(september() + late).single()
        assertTrue(m.outId != late.id, "money can't arrive before it leaves")
        assertEquals(Confidence.HIGH, m.confidence)
    }

    @Test
    fun `two possible partners make the match a suggestion, not automatic`() {
        val items = september() + input(Samples.BANK, "UGX 500,000.00 debited from A/C 1**234 Through E-Banking. Date:28-09-2026 14:25:02", eat(2026, 9, 28, 14, 25, 30))
        val m = TransferMatcher.match(items).single()
        assertEquals(Confidence.MEDIUM, m.confidence)
        assertTrue("other transactions could also match" in m.reason)
    }

    @Test
    fun `a rejected pair is never proposed again, and your own call wins`() {
        val items = september()
        val m = TransferMatcher.match(items).single()
        assertTrue(TransferMatcher.match(items, rejected = setOf(m.outId to m.inId)).isEmpty())

        // You mark the 105,000 as a transfer yourself (say, to a savings account the app doesn't know).
        val edited = items.map { if (it.parsed.amount.compareTo(BigDecimal(105000)) == 0) it.copy(overrides = UserOverrides(classification = Classification.TRANSFER)) else it }
        val lines = Ledger.build(edited, TransferMatcher.match(edited))
        val bank = lines.first { it.amount?.compareTo(BigDecimal(105000)) == 0 }
        assertEquals(DecisionSource.YOU, bank.source)
        assertEquals(false, bank.needsReview)
        assertEquals(0, Ledger.totals(lines).needsReview)
    }
}
