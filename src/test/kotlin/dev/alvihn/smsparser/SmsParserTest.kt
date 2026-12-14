package dev.alvihn.smsparser

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Real message formats with names, phone numbers and card/account numbers replaced.
 * Amounts, balances and dates are kept so the balance checks still add up.
 */
object Samples {
    const val AIRTEL = "AirtelMoney"
    const val MTN = "MTNMobMoney"
    const val BANK = "PearlBank"
    const val CARD = "PrepaidCard"

    const val AIRTEL_SEND =
        "SENT UGX 16,000 to JANE DOE on 256700000001. Fee UGX 500.0 Bal UGX 105,256. TID 112655268771. Send using MyAirtel App https://bit.ly/3ZgpiNw"
    const val AIRTEL_SEND_2 =
        "SENT UGX 11,000 to PETER MUGISHA on 256700000002. Fee UGX 500.0 Bal UGX 749,866. TID 113143715364. Send using MyAirtel App https://bit.ly/3ZgpiNw"
    const val AIRTEL_SEND_EXTRA_SPACES =
        "SENT UGX 42,000 to JOHN   OKELLO on 256700000003. Fee UGX 500.0 Bal UGX 513,336. TID 113298041409. Send using MyAirtel App https://bit.ly/3ZgpiNw"
    const val AIRTEL_INTERNATIONAL =
        "SENT UGX 117,300 equiv KES 3677.36 ( FX 0.03) to +254700000009 MARY WANJIKU on 28/09/2026. Fee UGX 1,000 New bal UGX 435,216 TID 126559559374"

    // Airtel account, oldest first.
    const val AIRTEL_DEPOSIT_15K =
        "Cash deposit of UGX 15,000 from PEARL BANK UGANDA LIMITED. Balance UGX 64,516. Trans ID:126033647954. Date 21-September-2026 18:12."
    const val AIRTEL_PAID_24A =
        "PAID.TID 126267139370. UGX 1,000 to BUSINESS Charge UGX 0. Bal UGX 58,516. 24-September-2026 20:18"
    const val AIRTEL_PAID_24B =
        "PAID.TID 157275783827. UGX 1,000 to BUSINESS Charge UGX 0. Bal UGX 57,516. 24-September-2026 21:44"
    const val AIRTEL_PAID_27 =
        "PAID.TID 157444841447. UGX 2,000 to BUSINESS Charge UGX 0. Bal UGX 53,516. 27-September-2026 08:22"
    const val AIRTEL_DEPOSIT_500K =
        "Cash deposit of UGX 500,000 from PEARL BANK UGANDA LIMITED. Balance UGX 553,516. Trans ID:126545983991. Date 28-September-2026 14:34."
    const val AIRTEL_PAID_28 =
        "PAID.TID 126576005067. UGX 2,000 to BUSINESS Charge UGX 0. Bal UGX 433,216. 28-September-2026 20:14"

    const val MTN_RECEIVE =
        "You have received UGX 31000 from PEARL BANK UGANDA LIMITED . on 2026-06-20 13:50:55. fee:0. Reason: . New balance: UGX 80290. ID: 72512338829. Dial *165# or use the MoMo app to pay, borrow, invest and more."
    const val MTN_WITHDRAW =
        "You have withdrawn UGX 30,000 on 2026-06-21 13:33:43. Fee: UGX 880, Tax: UGX 150. New balance: UGX 49260.2. Download MoMo App http://bit.ly/3KGlEJJ to get 500MBs"

    const val BANK_DEBIT_105K = "UGX 105,000.00 debited from A/C 1**234 Through E-Banking. Date:28-09-2026 14:30:58"
    const val BANK_DEBIT_500K = "UGX 500,000.00 debited from A/C 1**234 Through E-Banking. Date:28-09-2026 14:31:35"
    const val BANK_TRANSFER_WALLET =
        "You have successfully transferred UGX 100,000 from 4XXXXXXXXX000 to wallet 256XXXXXXXXX000. Reference No. T250311000000000417"

    const val CARD_TOPUP =
        "SUCCESS. TID #886102. Your card *0000 has been loaded with UGX 100,000.00 on 06-07-2026 09:26. New card bal: 148,300.00."
    const val CARD_PURCHASE =
        "SUCCESS! TID #886103 USD 20.00 STREAMBOX* SUB from your  card *0000 has been approved on 06-07-2026 00:37. Charge USD 20.00 Bal: 69,711.00."

    /** sender, body, expected template id */
    val ALL = listOf(
        Triple(AIRTEL, AIRTEL_SEND, "airtel.p2p_send"),
        Triple(AIRTEL, AIRTEL_SEND_2, "airtel.p2p_send"),
        Triple(AIRTEL, AIRTEL_SEND_EXTRA_SPACES, "airtel.p2p_send"),
        Triple(AIRTEL, AIRTEL_INTERNATIONAL, "airtel.international_send"),
        Triple(AIRTEL, AIRTEL_DEPOSIT_15K, "airtel.bank_deposit"),
        Triple(AIRTEL, AIRTEL_PAID_24A, "airtel.merchant_payment"),
        Triple(AIRTEL, AIRTEL_PAID_24B, "airtel.merchant_payment"),
        Triple(AIRTEL, AIRTEL_PAID_27, "airtel.merchant_payment"),
        Triple(AIRTEL, AIRTEL_DEPOSIT_500K, "airtel.bank_deposit"),
        Triple(AIRTEL, AIRTEL_PAID_28, "airtel.merchant_payment"),
        Triple(MTN, MTN_RECEIVE, "mtn.receive"),
        Triple(MTN, MTN_WITHDRAW, "mtn.cash_withdrawal"),
        Triple(BANK, BANK_DEBIT_105K, "pearlbank.debit"),
        Triple(BANK, BANK_DEBIT_500K, "pearlbank.debit"),
        Triple(BANK, BANK_TRANSFER_WALLET, "pearlbank.transfer_wallet"),
        Triple(CARD, CARD_TOPUP, "card.topup"),
        Triple(CARD, CARD_PURCHASE, "card.purchase"),
    )
}

class SmsParserTest {
    private val parser = SmsParser.fromClasspath()

    private fun parsed(sender: String, body: String): ParsedTransaction {
        val result = parser.parse(sender, body)
        assertIs<ParseResult.Parsed>(result, "Expected a parse for: $body\nGot: $result")
        return result.transaction
    }

    private fun assertMoney(expected: String, actual: BigDecimal?) {
        assertTrue(actual != null && actual.compareTo(BigDecimal(expected)) == 0, "expected $expected but was $actual")
    }

    @Test
    fun `every sample parses with the expected template`() {
        for ((sender, body, templateId) in Samples.ALL) {
            assertEquals(templateId, parsed(sender, body).templateId, body)
        }
    }

    @Test
    fun `airtel domestic send`() {
        val t = parsed(Samples.AIRTEL, Samples.AIRTEL_SEND)
        assertEquals("AIRTEL_MONEY", t.account)
        assertEquals(Direction.DEBIT, t.direction)
        assertMoney("16000", t.amount)
        assertMoney("500", t.fee)
        assertMoney("105256", t.balanceAfter)
        assertMoney("16500", t.totalDebit)
        assertEquals("JANE DOE", t.counterparty)
        assertEquals("256700000001", t.counterpartyRef)
        assertEquals("112655268771", t.providerTxnId)
        assertNull(t.messageDate, "this format carries no date; the SMS timestamp must be used")
    }

    @Test
    fun `runs of spaces in names are collapsed`() {
        assertEquals("JOHN OKELLO", parsed(Samples.AIRTEL, Samples.AIRTEL_SEND_EXTRA_SPACES).counterparty)
    }

    @Test
    fun `airtel international send keeps both currencies`() {
        val t = parsed(Samples.AIRTEL, Samples.AIRTEL_INTERNATIONAL)
        assertEquals(TransactionKind.INTERNATIONAL_SEND, t.kind)
        assertMoney("117300", t.amount)
        assertEquals("UGX", t.currency)
        assertMoney("3677.36", t.foreignAmount)
        assertEquals("KES", t.foreignCurrency)
        assertEquals("0.03", t.extras["fxRate"])
        assertEquals("MARY WANJIKU", t.counterparty)
        assertEquals("+254700000009", t.counterpartyRef)
        assertEquals(LocalDate.of(2026, 9, 28), t.messageDate)
        assertNull(t.messageTime)
        assertMoney("118300", t.totalDebit)
    }

    @Test
    fun `airtel merchant payment`() {
        val t = parsed(Samples.AIRTEL, Samples.AIRTEL_PAID_28)
        assertEquals(TransactionKind.MERCHANT_PAYMENT, t.kind)
        assertMoney("2000", t.amount)
        assertMoney("0", t.fee)
        assertEquals("BUSINESS", t.counterparty)
        assertEquals(LocalDate.of(2026, 9, 28), t.messageDate)
        assertEquals(LocalTime.of(20, 14), t.messageTime)
    }

    @Test
    fun `airtel deposit from bank is a credit`() {
        val t = parsed(Samples.AIRTEL, Samples.AIRTEL_DEPOSIT_500K)
        assertEquals(Direction.CREDIT, t.direction)
        assertMoney("500000", t.amount)
        assertEquals("PEARL BANK UGANDA LIMITED", t.counterparty)
        assertEquals("126545983991", t.providerTxnId)
    }

    @Test
    fun `mtn withdrawal includes fee and tax`() {
        val t = parsed(Samples.MTN, Samples.MTN_WITHDRAW)
        assertEquals(TransactionKind.CASH_WITHDRAWAL, t.kind)
        assertMoney("30000", t.amount)
        assertMoney("880", t.fee)
        assertMoney("150", t.tax)
        assertMoney("49260.2", t.balanceAfter)
        assertMoney("31030", t.totalDebit)
        assertNull(t.providerTxnId)
        assertTrue(t.dedupKey.startsWith("MTN_MOMO:body:"), "no TID, so the key must come from the body")
    }

    @Test
    fun `mtn receive with an empty reason`() {
        val t = parsed(Samples.MTN, Samples.MTN_RECEIVE)
        assertMoney("31000", t.amount)
        assertEquals("PEARL BANK UGANDA LIMITED", t.counterparty)
        assertEquals("72512338829", t.providerTxnId)
        assertTrue("reason" !in t.extras, "empty groups should not appear in extras")
    }

    @Test
    fun `bank debit has channel and masked account but no balance`() {
        val t = parsed(Samples.BANK, Samples.BANK_DEBIT_105K)
        assertMoney("105000", t.amount)
        assertEquals("E-Banking", t.extras["channel"])
        assertEquals("1**234", t.extras["accountMask"])
        assertNull(t.balanceAfter)
        assertEquals(LocalTime.of(14, 30, 58), t.messageTime)
    }

    @Test
    fun `foreign card purchase has no UGX total but an implied cost`() {
        val topUp = parsed(Samples.CARD, Samples.CARD_TOPUP)
        val purchase = parsed(Samples.CARD, Samples.CARD_PURCHASE)
        assertEquals("USD", purchase.currency)
        assertMoney("20", purchase.amount)
        assertEquals("STREAMBOX* SUB", purchase.counterparty)
        assertNull(purchase.totalDebit, "a USD amount must not be subtracted from a UGX balance")
        assertMoney("78589", BalanceCheck.impliedCost(topUp.balanceAfter!!, purchase))
    }

    @Test
    fun `balance check finds the messages missing from the airtel history`() {
        val chronological = listOf(
            Samples.AIRTEL_DEPOSIT_15K,
            Samples.AIRTEL_PAID_24A,
            Samples.AIRTEL_PAID_24B,
            Samples.AIRTEL_PAID_27,
            Samples.AIRTEL_DEPOSIT_500K,
            Samples.AIRTEL_INTERNATIONAL,
            Samples.AIRTEL_PAID_28,
        ).map { parsed(Samples.AIRTEL, it) }

        val gaps = BalanceCheck.findGaps(chronological)

        assertEquals(2, gaps.size, gaps.toString())
        // 64,516 -> 58,516 after a 1,000 payment: 5,000 left with no message.
        assertEquals("126267139370", gaps[0].next.providerTxnId)
        assertMoney("5000", gaps[0].unexplained)
        // 57,516 -> 53,516 after a 2,000 payment: another 2,000 unexplained.
        assertEquals("157444841447", gaps[1].next.providerTxnId)
        assertMoney("2000", gaps[1].unexplained)
    }

    @Test
    fun `balance check tolerates mtn decimal noise`() {
        val chain = listOf(Samples.MTN_RECEIVE, Samples.MTN_WITHDRAW).map { parsed(Samples.MTN, it) }
        // 80,290 - 31,030 = 49,260, but MTN prints 49260.2.
        assertTrue(BalanceCheck.findGaps(chain).isEmpty())
    }

    @Test
    fun `dedup keys are stable and distinct`() {
        val a1 = parsed(Samples.MTN, Samples.MTN_WITHDRAW).dedupKey
        val a2 = parsed(Samples.MTN, Samples.MTN_WITHDRAW + "  ").dedupKey
        val b = parsed(Samples.BANK, Samples.BANK_DEBIT_105K).dedupKey
        val c = parsed(Samples.BANK, Samples.BANK_DEBIT_500K).dedupKey
        assertEquals(a1, a2)
        assertNotEquals(b, c)
        assertEquals("AIRTEL_MONEY:tid:112655268771", parsed(Samples.AIRTEL, Samples.AIRTEL_SEND).dedupKey)
    }

    @Test
    fun `unknown sender and unknown format are reported, never dropped`() {
        val promo = parser.parse("SafeBoda", "Get 20% off your next ride!")
        assertIs<ParseResult.Unparsed>(promo)
        assertEquals(ParseResult.Reason.UNKNOWN_SENDER, promo.reason)

        val newFormat = parser.parse(Samples.AIRTEL, "Dear customer, your 5GB bundle expires today.")
        assertIs<ParseResult.Unparsed>(newFormat)
        assertEquals(ParseResult.Reason.NO_TEMPLATE_MATCHED, newFormat.reason)
    }

    @Test
    fun `a template whose date format is wrong reports a field error`() {
        val broken = SmsParser(
            listOf(
                ParserTemplate(
                    id = "broken",
                    account = "X",
                    senderIds = listOf("X"),
                    kind = TransactionKind.BANK_DEBIT,
                    direction = Direction.DEBIT,
                    pattern = "UGX (?<amount>{NUM}) on (?<date>\\S+)",
                    dateFormat = "yyyy-MM-dd",
                ),
            ),
        )
        val result = broken.parse("X", "UGX 1,000 on 28/09/2026")
        assertIs<ParseResult.Unparsed>(result)
        assertEquals(ParseResult.Reason.FIELD_ERROR, result.reason)
    }

    @Test
    fun `templates without an amount are rejected at load time`() {
        assertFailsWith<IllegalArgumentException> {
            SmsParser(listOf(ParserTemplate("bad", "X", listOf("X"), TransactionKind.BANK_DEBIT, Direction.DEBIT, "hello")))
        }
    }

    @Test
    fun `parseIgnoringSender helps discover sender ids`() {
        val result = parser.parseIgnoringSender(Samples.MTN_WITHDRAW)
        assertIs<ParseResult.Parsed>(result)
        assertEquals("mtn.cash_withdrawal", result.transaction.templateId)
    }
}
