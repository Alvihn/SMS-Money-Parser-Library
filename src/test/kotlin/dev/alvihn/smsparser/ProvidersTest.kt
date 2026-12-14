package dev.alvihn.smsparser

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Kenya, Ghana, Nigeria and India, plus the multi-country plumbing. All values are made up. */
class ProvidersTest {

    private val parser = SmsParser.default()
    private val nairobi: ZoneId = ZoneId.of("Africa/Nairobi")

    private fun parsed(sender: String, body: String): ParsedTransaction {
        val r = parser.parse(sender, body)
        assertIs<ParseResult.Parsed>(r, "$sender: $body -> $r")
        return r.transaction
    }

    private val mpesaReceived =
        "TLA1B2C3D4 Confirmed.You have received Ksh1,500.00 from JOHN KAMAU 0722***712 on 14/3/26 at 9:41 AM New M-PESA balance is Ksh3,250.50."

    @Test
    fun `masked M-PESA numbers stay out of the name`() {
        val t = parsed("MPESA", mpesaReceived)
        assertEquals("JOHN KAMAU", t.counterparty)
        assertEquals("0722***712", t.counterpartyRef)
        assertEquals("KES", t.currency)
        assertEquals("KE", t.country)
        assertEquals(LocalDateTime.of(2026, 3, 14, 9, 41), t.messageDate!!.atTime(t.messageTime))
    }

    @Test
    fun `a copied M-PESA receipt from a phone number is never counted`() {
        val r = parser.parse("+254700000009", mpesaReceived)
        assertIs<ParseResult.Unparsed>(r)
        assertEquals(ParseResult.Reason.UNVERIFIED_SENDER, r.reason)
        assertEquals("ke.mpesa.received", r.matchedTemplateId)
        assertTrue(r.senderIsPhoneNumber)
    }

    @Test
    fun `paybill is not mistaken for a plain send`() {
        val t = parsed("MPESA", "TLC3D4E5F6 Confirmed. Ksh2,000.00 sent to KPLC PREPAID for account 54000000001 on 16/3/26 at 8:12 AM New M-PESA balance is Ksh724.50. Transaction cost, Ksh13.00.")
        assertEquals("ke.mpesa.paybill", t.templateId)
        assertEquals("54000000001", t.extras["billAccount"])
        assertEquals(0, BigDecimal("2013.00").compareTo(t.totalDebit))
    }

    @Test
    fun `Telecel records the E-levy as tax`() {
        val t = parsed("T-CASH", "0000010000000001 Confirmed. GHS100.00 sent to 0240000001 - KWAME BOATENG on 2026-01-15 at 14:22:08. Your Telecel Cash balance is GHS180.45. You were charged GHS0.75. Your E-levy charge is GHS1.00.")
        assertEquals(0, BigDecimal("0.75").compareTo(t.fee))
        assertEquals(0, BigDecimal("1.00").compareTo(t.tax))
        assertEquals("GHS", t.accountCurrency)
    }

    @Test
    fun `an unconfirmed bank sender asks first, then parses once you trust it`() {
        val body = "Acct: 046****887 Amt: NGN500.00 DR Desc: Airtime Purchase Avail Bal: NGN21.68 Date: 17/Jan/2026 18:20"
        val first = parser.parse("GTBank", body)
        assertIs<ParseResult.Unparsed>(first)
        assertEquals(ParseResult.Reason.UNVERIFIED_SENDER, first.reason)
        assertFalse(first.senderIsPhoneNumber)

        val trusted = TemplateRegistry.load().withSenderAdded(first.matchedTemplateId!!, "GTBank").parser()
        val t = (trusted.parse("GTBank", body) as ParseResult.Parsed).transaction
        assertEquals("NGN", t.currency)
        assertEquals("046****887", t.extras["accountRef"])
    }

    @Test
    fun `negative balances keep their sign and masked accounts keep their X's`() {
        val r = parser.parseIgnoringSender("INR 1,499.00 debited from A/c no. XX9081 on 11-03-26 22:10:45 IST at NETFLIX COM. Avl Bal- INR -320.50.")
        val t = (r as ParseResult.Parsed).transaction
        assertEquals(0, BigDecimal("-320.50").compareTo(t.balanceAfter))
        assertEquals("XX9081", t.extras["accountRef"])
        assertEquals(0, BigDecimal("1499.00").compareTo(t.amount), "the debited amount, not the balance")
    }

    @Test
    fun `forCountries keeps only the countries you ask for`() {
        val kenya = SmsParser.forCountries("ke")
        assertTrue(kenya.templates.isNotEmpty())
        assertTrue(kenya.templates.all { it.country == "KE" })
        assertIs<ParseResult.Parsed>(kenya.parse("MPESA", mpesaReceived))
        val r = kenya.parse("AirtelMoney", "SENT UGX 16,000 to JANE DOE on 256700000001. Fee UGX 500.0 Bal UGX 105,256. TID 112655268771.")
        assertIs<ParseResult.Unparsed>(r)
    }

    @Test
    fun `every bundled template names its country, provider and source of wording`() {
        for (t in SmsParser.bundledTemplates()) {
            assertTrue(t.country?.length == 2, "${t.id} needs an ISO country")
            assertTrue(!t.provider.isNullOrBlank(), "${t.id} needs a provider")
        }
        assertTrue(SmsParser.bundledTemplates().filter { it.country != "UG" }.all { !it.source.isNullOrBlank() })
    }

    @Test
    fun `money is spotted in many currencies`() {
        listOf(
            "You paid Ksh.1,200 to Shop", "GH₵ 50.00 received", "NGN2,500.00 debited", "₦5,000 credited",
            "Rs.499 spent on card", "INR 2000 debited", "TZS 10,000 imetumwa", "RWF 5,000 yoherejwe", "ZMW 150.00 sent",
            "MK1,500 withdrawn", "XOF 25 000 reçu", "\$12.50 charged",
        ).forEach { assertTrue(FinancialSignal.looksFinancial(it), it) }
        assertFalse(FinancialSignal.looksFinancial("See you at 5 tomorrow"))
    }

    @Test
    fun `totals never add two currencies together`() {
        val ug = (parser.parse("AirtelMoney", "SENT UGX 16,000 to JANE DOE on 256700000001. Fee UGX 500.0 Bal UGX 105,256. TID 112655268771.") as ParseResult.Parsed).transaction
        val ke = parsed("MPESA", "TLB2C3D4E5 Confirmed. Ksh500.00 sent to MARY WANJIKU 0722***845 on 15/3/26 at 6:05 PM. New M-PESA balance is Ksh2,737.50. Transaction cost, Ksh13.00.")
        val at = LocalDateTime.of(2026, 3, 15, 18, 5)
        val lines = Ledger.build(listOf(LedgerInput(1, ug, at), LedgerInput(2, ke, at)), emptyList())
        val totals = Ledger.totalsByCurrency(lines)
        assertEquals(setOf("KES", "UGX"), totals.keys)
        assertEquals(0, BigDecimal("500.00").compareTo(totals.getValue("KES").spent))
        assertEquals(0, BigDecimal("16000").compareTo(totals.getValue("UGX").spent))
        assertTrue(runCatching { Ledger.totals(lines) }.isFailure)
    }

    // ---------------- Replays and forwarded old confirmations ----------------

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Instant = LocalDateTime.of(y, mo, d, h, mi).atZone(nairobi).toInstant()
    private val replay = ReplayCheck(zone = nairobi)

    @Test
    fun `a fresh message raises nothing`() {
        assertTrue(replay.check(parsed("MPESA", mpesaReceived), at(2026, 3, 14, 9, 42), emptyList()).isEmpty())
    }

    @Test
    fun `an old confirmation forwarded days later is flagged`() {
        val f = replay.check(parsed("MPESA", mpesaReceived), at(2026, 3, 20, 9, 0), emptyList())
        assertEquals(listOf(ReplayCheck.Signal.OLD_MESSAGE), f.map { it.signal })
    }

    @Test
    fun `the same message twice is a harmless duplicate`() {
        val t = parsed("MPESA", mpesaReceived)
        val seen = listOf(ReplayCheck.Seen.of(t, at(2026, 3, 14, 9, 42)))
        assertEquals(listOf(ReplayCheck.Signal.EXACT_DUPLICATE), replay.check(t, at(2026, 3, 14, 9, 50), seen).map { it.signal })
    }

    @Test
    fun `an edited copy that reuses the transaction ID is flagged`() {
        val original = parsed("MPESA", mpesaReceived)
        val edited = parsed("MPESA", mpesaReceived.replace("Ksh1,500.00", "Ksh15,000.00").replace("Ksh3,250.50", "Ksh16,750.50"))
        val seen = listOf(ReplayCheck.Seen.of(original, at(2026, 3, 14, 9, 42)))
        val signals = replay.check(edited, at(2026, 3, 14, 9, 45), seen).map { it.signal }
        assertTrue(ReplayCheck.Signal.REUSED_TRANSACTION_ID in signals, signals.toString())
    }

    @Test
    fun `a balance that doesn't follow the last one is flagged`() {
        val before = parsed("MPESA", "TLB2C3D4E6 Confirmed. Ksh80.00 sent to OTIENO ODHIAMBO 0700000001 on 14/3/26 at 7:45 AM. New M-PESA balance is Ksh1,750.50. Transaction cost, Ksh0.00.")
        val seen = listOf(ReplayCheck.Seen.of(before, at(2026, 3, 14, 7, 45)))
        assertTrue(replay.check(parsed("MPESA", mpesaReceived), at(2026, 3, 14, 9, 42), seen).isEmpty(), "1,750.50 + 1,500 = 3,250.50")
        val fake = parsed("MPESA", mpesaReceived.replace("TLA1B2C3D4", "TLZ9Y8X7W6").replace("Ksh3,250.50", "Ksh9,250.50"))
        assertEquals(listOf(ReplayCheck.Signal.BALANCE_DOES_NOT_FOLLOW), replay.check(fake, at(2026, 3, 14, 9, 44), seen).map { it.signal })
    }

    @Test
    fun `a message with no date can't be called old`() {
        val t = parsed("MobileMoney", "Payment received for GHS 36.00 from KWESI ANNAN Current Balance: GHS 36.00 . Available Balance: GHS 36.00. Reference: Rent. Transaction ID: 51200000001. TRANSACTION FEE: 0.00")
        assertNull(t.messageDate)
        assertTrue(replay.check(t, Instant.parse("2027-01-01T00:00:00Z"), emptyList()).isEmpty())
    }
}
