package dev.alvihn.smsparser

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

object NewSamples {
    const val BUNDLE_SENDER = "MTN"
    val BUNDLES = listOf(
        "You have successfully subscribed to 1GB_1Day and charged 1000 shs.",
        "You have successfully subscribed to Daily_2.5GB_1day and charged 2000 shs.",
        "You have successfully subscribed to Voice_ALL_net_500 and charged 500 shs.",
        "You have successfully subscribed to Daily_70MB and charged 500 shs.",
    )
    const val INTEREST =
        "You have received UGX 10 from MTN MoMo INTEREST PAYOUT on 2026-07-22 12:27:54. fee:0. Reason: . New balance: UGX 49270. ID: 73228916118. Dial *165# or use the MoMo app to pay, borrow, invest and more."
    const val REWARD =
        "You've been rewarded 300MB, valid for 3 days. Catch fresh updates, stories & more here: bit.ly/4deN0mg . DND*196#."
}

class DiscoveryTest {

    private fun assertMoney(expected: String, actual: BigDecimal?) {
        assertTrue(actual != null && actual.compareTo(BigDecimal(expected)) == 0, "expected $expected but was $actual")
    }

    private fun parsedWith(template: ParserTemplate, sender: String, body: String): ParsedTransaction {
        val r = SmsParser(listOf(template)).parse(sender, body)
        assertIs<ParseResult.Parsed>(r, "template ${template.pattern} failed on: $body")
        return r.transaction
    }

    // ---- The new samples against the bundled templates ----

    @Test
    fun `bundles parse with the bundled template`() {
        val parser = SmsParser.fromClasspath()
        val amounts = NewSamples.BUNDLES.map { body ->
            val r = parser.parse(NewSamples.BUNDLE_SENDER, body)
            assertIs<ParseResult.Parsed>(r, body)
            assertEquals(TransactionKind.BUNDLE_PURCHASE, r.transaction.kind)
            r.transaction.amount.toInt()
        }
        assertEquals(listOf(1000, 2000, 500, 500), amounts)
        val r = parser.parse(NewSamples.BUNDLE_SENDER, NewSamples.BUNDLES[3]) as ParseResult.Parsed
        assertEquals("Daily_70MB", r.transaction.counterparty)
    }

    @Test
    fun `interest payout already fits the mtn receive template`() {
        val r = SmsParser.fromClasspath().parse(Samples.MTN, NewSamples.INTEREST)
        assertIs<ParseResult.Parsed>(r)
        assertEquals("mtn.receive", r.transaction.templateId)
        assertMoney("10", r.transaction.amount)
        assertEquals("MTN MoMo INTEREST PAYOUT", r.transaction.counterparty)
        assertMoney("49270", r.transaction.balanceAfter)
    }

    // ---- Step 1: spotting money ----

    @Test
    fun `financial signal separates money messages from promos`() {
        NewSamples.BUNDLES.forEach { assertTrue(FinancialSignal.looksFinancial(it), it) }
        assertTrue(FinancialSignal.looksFinancial(NewSamples.INTEREST))
        assertTrue(FinancialSignal.looksFinancial(Samples.BANK_DEBIT_105K))
        assertFalse(FinancialSignal.looksFinancial(NewSamples.REWARD), "300MB is not money")
        assertFalse(FinancialSignal.looksFinancial("Get 20% off your next ride!"))
    }

    @Test
    fun `unparsed results carry the financial flag, even from unknown senders`() {
        val parser = SmsParser(emptyList())
        val bundle = parser.parse("MTN", NewSamples.BUNDLES[0]) as ParseResult.Unparsed
        val reward = parser.parse("MTN", NewSamples.REWARD) as ParseResult.Unparsed
        assertTrue(bundle.looksFinancial)
        assertFalse(reward.looksFinancial)
    }

    // ---- Step 2: grouping by format ----

    @Test
    fun `clusterer groups messages of the same format and drops noise`() {
        val parser = SmsParser(emptyList())
        val inbox = NewSamples.BUNDLES.map { "MTN" to it } +
            listOf("MTN" to NewSamples.REWARD, Samples.MTN to Samples.MTN_WITHDRAW, Samples.AIRTEL to Samples.AIRTEL_SEND) +
            listOf(Samples.AIRTEL_SEND_2, Samples.AIRTEL_SEND_EXTRA_SPACES).map { Samples.AIRTEL to it }
        val unparsed = inbox.map { (s, b) -> parser.parse(s, b) as ParseResult.Unparsed }

        val clusters = FormatClusterer.cluster(unparsed)

        assertEquals(listOf(4, 3, 1), clusters.map { it.messages.size })
        assertEquals("MTN", clusters[0].sender)
        assertEquals(Samples.AIRTEL, clusters[1].sender)
    }

    // ---- Steps 3 and 4: drafting, confirming, validating ----

    @Test
    fun `draft from the bundle messages finds the product and the amount`() {
        val draft = TemplateSuggester.suggest("MTN", NewSamples.BUNDLES)
        println(draft.describe())
        assertEquals(TransactionKind.BUNDLE_PURCHASE, draft.guessedKind)
        assertEquals(listOf("counterparty", "amount"), draft.slots.map { it.guessedRole })

        val template = draft.toTemplate(id = "user.mtn.bundle", account = "MTN_AIRTIME")
        assertEquals(emptyList(), draft.failures(template))
        assertEquals("user", template.origin)
        assertEquals("Voice_ALL_net_500", parsedWith(template, "MTN", NewSamples.BUNDLES[2]).counterparty)
    }

    @Test
    fun `draft from three airtel sends recovers every field`() {
        val draft = TemplateSuggester.suggest(
            Samples.AIRTEL,
            listOf(Samples.AIRTEL_SEND, Samples.AIRTEL_SEND_2, Samples.AIRTEL_SEND_EXTRA_SPACES),
        )
        println(draft.describe())
        assertEquals(TransactionKind.P2P_SEND, draft.guessedKind)
        assertEquals(
            listOf("amount", "counterparty", "counterpartyRef", "fee", "balance", "tid"),
            draft.slots.map { it.guessedRole },
        )
        val template = draft.toTemplate("user.airtel.send", "AIRTEL_MONEY")
        assertEquals(emptyList(), draft.failures(template))

        val t = parsedWith(template, Samples.AIRTEL, Samples.AIRTEL_SEND_EXTRA_SPACES)
        assertMoney("42000", t.amount)
        assertMoney("500", t.fee)
        assertEquals("JOHN OKELLO", t.counterparty)
        assertEquals("113298041409", t.providerTxnId)
    }

    @Test
    fun `draft from a single message separates the name from fixed text`() {
        val draft = TemplateSuggester.suggest(Samples.MTN, listOf(Samples.MTN_RECEIVE))
        println(draft.describe())
        assertEquals(TransactionKind.P2P_RECEIVE, draft.guessedKind)
        assertEquals(Direction.CREDIT, draft.guessedDirection)
        assertEquals(listOf("amount", "counterparty", "date", "fee", "balance", "tid"), draft.slots.map { it.guessedRole })
        val template = draft.toTemplate("user.mtn.receive", "MTN_MOMO")
        assertEquals("yyyy-MM-dd HH:mm:ss", template.dateFormat)
        assertEquals("PEARL BANK UGANDA LIMITED", parsedWith(template, Samples.MTN, Samples.MTN_RECEIVE).counterparty)
    }

    @Test
    fun `one sample is too specific, two samples generalise`() {
        // The bank receive has a stray " ." before "on"; the interest payout does not.
        val fromOne = TemplateSuggester.suggest(Samples.MTN, listOf(Samples.MTN_RECEIVE))
        val tooSpecific = fromOne.toTemplate("user.mtn.receive", "MTN_MOMO")
        assertIs<ParseResult.Unparsed>(SmsParser(listOf(tooSpecific)).parse(Samples.MTN, NewSamples.INTEREST))

        // Both land in the same review group, and drafting from the group fixes it.
        val parser = SmsParser(emptyList())
        val unparsed = listOf(Samples.MTN_RECEIVE, NewSamples.INTEREST).map { parser.parse(Samples.MTN, it) as ParseResult.Unparsed }
        val cluster = FormatClusterer.cluster(unparsed).single()
        val draft = cluster.suggest()
        println(draft.describe())
        val template = draft.toTemplate("user.mtn.receive", "MTN_MOMO")
        assertEquals(emptyList(), draft.failures(template))

        val interest = parsedWith(template, Samples.MTN, NewSamples.INTEREST)
        assertMoney("10", interest.amount)
        assertEquals("MTN MoMo INTEREST PAYOUT", interest.counterparty)
        assertMoney("49270", interest.balanceAfter)
        assertEquals("PEARL BANK UGANDA LIMITED", parsedWith(template, Samples.MTN, Samples.MTN_RECEIVE).counterparty)
    }

    @Test
    fun `draft from a withdrawal with a date, fee and tax`() {
        val draft = TemplateSuggester.suggest(Samples.MTN, listOf(Samples.MTN_WITHDRAW))
        assertEquals(listOf("amount", "date", "fee", "tax", "balance"), draft.slots.map { it.guessedRole })
        val t = parsedWith(draft.toTemplate("user.mtn.withdraw", "MTN_MOMO"), Samples.MTN, Samples.MTN_WITHDRAW)
        assertMoney("31030", t.totalDebit)
    }

    @Test
    fun `you can correct a wrong guess before saving`() {
        val draft = TemplateSuggester.suggest("MTN", NewSamples.BUNDLES)
        val productSlot = draft.slots.first { it.guessedRole == "counterparty" }.index
        val roles = draft.guessedRoles + (productSlot to "bundle")
        val t = parsedWith(draft.toTemplate("user.mtn.bundle", "MTN_AIRTIME", roles = roles), "MTN", NewSamples.BUNDLES[0])
        assertEquals("1GB_1Day", t.extras["bundle"])
    }

    // ---- The whole loop ----

    @Test
    fun `end to end - unknown format is detected, drafted, saved and the backlog re-parsed`() {
        val bundled = SmsParser.bundledTemplates().filterNot { it.id == "mtn.bundle_purchase" }
        var registry = TemplateRegistry(bundled)
        val inbox = NewSamples.BUNDLES.map { "MTN" to it } + ("MTN" to NewSamples.REWARD) + (Samples.MTN to Samples.MTN_WITHDRAW)

        val firstPass = inbox.map { (s, b) -> registry.parser().parse(s, b) }
        assertEquals(1, firstPass.count { it is ParseResult.Parsed })

        val cluster = FormatClusterer.cluster(firstPass.filterIsInstance<ParseResult.Unparsed>()).single()
        val draft = cluster.suggest()
        val template = draft.toTemplate("user.mtn.bundle", "MTN_AIRTIME")
        assertTrue(draft.failures(template).isEmpty())
        registry = registry.withUserTemplate(template)

        // Survives a save/load round trip, the way the app would store it.
        registry = TemplateRegistry(bundled, SmsParser.templatesFromJson(registry.userTemplatesJson()))

        val secondPass = inbox.map { (s, b) -> registry.parser().parse(s, b) }
        assertEquals(5, secondPass.count { it is ParseResult.Parsed })
        val leftover = secondPass.filterIsInstance<ParseResult.Unparsed>().single()
        assertFalse(leftover.looksFinancial, "only the 300MB reward is left, and it is not money")
    }

    @Test
    fun `a user template replaces a bundled one with the same id`() {
        val registry = TemplateRegistry.load()
        val original = registry.all.first { it.id == "mtn.bundle_purchase" }
        val fixed = original.copy(pattern = original.pattern.replace("shs", "UGX"))
        val updated = registry.withUserTemplate(fixed)
        assertEquals(1, updated.all.count { it.id == "mtn.bundle_purchase" })
        assertEquals("user", updated.all.first().origin)
    }

    @Test
    fun `draft from airtel airtime topup extracts counterparty and amount`() {
        val msg = "You have received Airtime Topup of UGX 1,000 from ALEX. Dial *185# for more AirtelMoney transactions."
        val draft = TemplateSuggester.suggest("AirtelMoney", listOf(msg))
        assertEquals(listOf("amount", "counterparty"), draft.slots.map { it.guessedRole })
        val template = draft.toTemplate("user.airtel.topup", "AIRTEL_AIRTIME")
        val parsed = parsedWith(template, "AirtelMoney", msg)
        assertMoney("1000", parsed.amount)
        assertEquals("ALEX", parsed.counterparty)
    }

    @Test
    fun `draft from pearlbank transfer to wallet extracts counterpartyRef and tid`() {
        val msg = "You have successfully transferred UGX 100,000 from 4XXXXXXXXX000 to wallet 256XXXXXXXXX000. Reference No. T250311000000000417"
        val draft = TemplateSuggester.suggest("PEARLBANK", listOf(msg))
        assertEquals(listOf("amount", "counterpartyRef", "tid"), draft.slots.mapNotNull { it.guessedRole })
        val template = draft.toTemplate("user.pearlbank.transfer", "PEARL_BANK")
        val parsed = parsedWith(template, "PEARLBANK", msg)
        assertMoney("100000", parsed.amount)
        assertEquals("256XXXXXXXXX000", parsed.counterpartyRef)
        assertEquals("T250311000000000417", parsed.providerTxnId)
    }

    @Test
    fun `draft from airtel withdrawal with agent id extracts agentId and all fields`() {
        val msg = "WITHDRAWN. TID 109737286816. UGX50,000 with Agent ID: 10000001.Fee UGX 1,500.Tax UGX 250.Bal UGX 204,091. 13-February-2026 17:51."
        val draft = TemplateSuggester.suggest("AirtelMoney", listOf(msg))
        assertEquals(
            listOf("tid", "amount", "agentId", "fee", "tax", "balance", "date"),
            draft.slots.map { it.guessedRole },
        )
        val template = draft.toTemplate("user.airtel.withdrawal", "AIRTEL_MONEY")
        val parsed = parsedWith(template, "AirtelMoney", msg)
        assertMoney("50000", parsed.amount)
        assertEquals("10000001", parsed.extras["agentId"])
        assertEquals("109737286816", parsed.providerTxnId)
        assertMoney("1500", parsed.fee)
        assertMoney("250", parsed.tax)
        assertMoney("204091", parsed.balanceAfter)
    }

    @Test
    fun `draft from airtel send with name and date saves and passes guard cleanly`() {
        val msg = "SENT.TID 141488181414. UGX 30,000 to JANE DOE 0700000013. Fee UGX 500. Bal UGX 119,591. Date 24-February-2026 11:49."
        val draft = TemplateSuggester.suggest("AirtelMoney", listOf(msg))
        val template = draft.toTemplate("user.airtel.send.date", "AIRTEL_MONEY")
        assertEquals(emptyList(), draft.failures(template))
        val parsed = parsedWith(template, "AirtelMoney", msg)
        assertMoney("30000", parsed.amount)
        assertEquals("JANE DOE", parsed.counterparty)
        assertEquals("0700000013", parsed.counterpartyRef)
        assertEquals("141488181414", parsed.providerTxnId)
    }
}
