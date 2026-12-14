package dev.alvihn.smsparser

import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UpgradesTest {

    private fun eat(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0): Instant =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(TimestampResolver.KAMPALA).toInstant()

    private fun parse(sender: String, body: String): ParsedTransaction =
        (SmsParser.fromClasspath().parse(sender, body) as ParseResult.Parsed).transaction

    // ---------------- 1. Re-parsing keeps your edits ----------------

    private val withoutBundles = SmsParser.bundledTemplates().filterNot { it.id == "mtn.bundle_purchase" }

    private val inbox = listOf(
        StoredMessage(1, Samples.AIRTEL, Samples.AIRTEL_SEND, eat(2026, 9, 20, 10, 0)),
        StoredMessage(2, Samples.AIRTEL, Samples.AIRTEL_SEND_2, eat(2026, 9, 21, 10, 0)),
        StoredMessage(3, Samples.MTN, Samples.MTN_WITHDRAW, eat(2026, 6, 21, 13, 34)),
        StoredMessage(4, "MTN", NewSamples.BUNDLES[0], eat(2026, 9, 22, 9, 0)),
        StoredMessage(5, "MTN", NewSamples.REWARD, eat(2026, 9, 22, 9, 5)),
    )

    /** First import: what the database looks like before any template changes. */
    private fun firstImport(registry: TemplateRegistry): Map<Long, ParsedTransaction> {
        val parser = registry.parser()
        return inbox.mapNotNull { m -> (parser.parse(m.sender, m.body) as? ParseResult.Parsed)?.let { m.id to it.transaction } }.toMap()
    }

    @Test
    fun `replacing a template bumps its version`() {
        var registry = TemplateRegistry(withoutBundles)
        val send = registry.all.first { it.id == "airtel.p2p_send" }
        assertEquals(1, registry.version("airtel.p2p_send"))
        registry = registry.withUserTemplate(send.copy(notes = "tweaked"))
        assertEquals(2, registry.version("airtel.p2p_send"))
        registry = registry.withUserTemplate(send.copy(notes = "tweaked again"))
        assertEquals(3, registry.version("airtel.p2p_send"))
    }

    @Test
    fun `only rows from a changed template are re-parsed, and the review inbox is retried`() {
        val before = TemplateRegistry(withoutBundles)
        val existing = firstImport(before)
        assertEquals(setOf(1L, 2L, 3L), existing.keys)

        // You fix the Airtel send template and add the bundle template from the review inbox.
        val send = before.all.first { it.id == "airtel.p2p_send" }
        val bundle = SmsParser.bundledTemplates().first { it.id == "mtn.bundle_purchase" }
        val after = before.withUserTemplate(send.copy(notes = "fixed")).withUserTemplate(bundle)

        val outcomes = Reparser.plan(inbox, existing, after).associateBy { it.messageId }

        assertIs<Reparser.Outcome.Updated>(outcomes[1L])
        assertIs<Reparser.Outcome.Updated>(outcomes[2L])
        assertIs<Reparser.Outcome.Unchanged>(outcomes[3L], "MTN template untouched, so no work")
        assertIs<Reparser.Outcome.NewlyParsed>(outcomes[4L])
        val reward = outcomes[5L]
        assertIs<Reparser.Outcome.StillUnparsed>(reward)
        assertFalse(reward.result.looksFinancial)

        val updated = outcomes[1L] as Reparser.Outcome.Updated
        assertEquals(2, updated.parsed.templateVersion)
        assertEquals(emptyList(), updated.changedFields, "a notes-only change alters no values")
        assertEquals(updated.previous.dedupKey, updated.parsed.dedupKey, "same row is updated, not duplicated")
    }

    @Test
    fun `a template that stops matching never deletes transactions`() {
        val before = TemplateRegistry(withoutBundles)
        val existing = firstImport(before)
        val withdraw = before.all.first { it.id == "mtn.cash_withdrawal" }
        val broken = before.withUserTemplate(withdraw.copy(pattern = "You withdrew UGX (?<amount>{NUM})"))

        val outcome = Reparser.plan(inbox, existing, broken).first { it.messageId == 3L }

        assertIs<Reparser.Outcome.Lost>(outcome)
        assertEquals(existing.getValue(3L), outcome.previous, "the old row is handed back to keep")
    }

    @Test
    fun `your edits win over parsed values and survive a re-parse`() {
        val before = TemplateRegistry(withoutBundles)
        val existing = firstImport(before)
        val overrides = mapOf(1L to UserOverrides(categoryId = "family", counterpartyLabel = "Sister", classification = Classification.EXPENSE))

        val send = before.all.first { it.id == "airtel.p2p_send" }
        val after = before.withUserTemplate(send.copy(notes = "fixed"))
        val updated = Reparser.plan(inbox, existing, after).first { it.messageId == 1L } as Reparser.Outcome.Updated

        // The app writes updated.parsed and leaves the overrides table alone.
        val shown = EffectiveTransaction(1L, updated.parsed, overrides.getValue(1L), suggestedClassification = null)
        assertEquals("Sister", shown.counterparty)
        assertEquals("family", shown.categoryId)
        assertEquals(Classification.EXPENSE, shown.classification)
        assertEquals("JANE DOE", shown.parsed.counterparty, "the original stays available underneath")
    }

    // ---------------- 2. Templates can't break each other ----------------

    private val stored = TemplateGuard.bundledSamples()

    @Test
    fun `every bundled sample goes to its own template and nowhere else`() {
        val parser = SmsParser.fromClasspath()
        for (s in stored) {
            val r = parser.parseSample(s)
            assertIs<ParseResult.Parsed>(r, s.body)
            assertEquals(s.templateId, r.transaction.templateId, s.body)
            s.expected?.let { e -> assertEquals(emptyList(), e.mismatches(r.transaction), s.body) }
            assertEquals(listOf(s.templateId), parser.matchingTemplateIds(s.sender, s.body), "overlap on: ${s.body}")
        }
        assertTrue(stored.map { it.templateId }.toSet().containsAll(SmsParser.bundledTemplates().map { it.id }), "every template has samples")
    }

    @Test
    fun `a loose template that would steal messages is blocked`() {
        val registry = TemplateRegistry.load()
        val loose = ParserTemplate(
            id = "user.airtel.anything",
            account = "AIRTEL_MONEY",
            senderIds = listOf(Samples.AIRTEL),
            kind = TransactionKind.P2P_SEND,
            direction = Direction.DEBIT,
            pattern = "SENT UGX (?<amount>{NUM}) .+",
        )
        val report = TemplateGuard.check(registry, loose, stored, candidateSamples = emptyList())
        println(report.describe())

        assertFalse(report.ok)
        val victims = report.stolen.map { it.sample.templateId }.toSet()
        assertEquals(setOf("airtel.p2p_send", "airtel.international_send"), victims)
        assertTrue(report.stolen.all { it.nowParsedBy == "user.airtel.anything" })
        assertTrue(report.overlaps.isNotEmpty(), "the overlap is shown too")
    }

    @Test
    fun `the drafted bundle template passes the guard cleanly`() {
        val registry = TemplateRegistry(withoutBundles)
        val storedWithoutBundles = stored.filterNot { it.templateId == "mtn.bundle_purchase" }
        val draft = TemplateSuggester.suggest("MTN", NewSamples.BUNDLES)
        val candidate = draft.toTemplate("user.mtn.bundle", "MTN_AIRTIME")

        val report = TemplateGuard.check(registry, candidate, storedWithoutBundles, NewSamples.BUNDLES.map { TemplateSample(candidate.id, "MTN", it) })

        println(report.describe())
        assertTrue(report.ok)
        assertTrue(report.overlaps.isEmpty())
    }

    @Test
    fun `editing a template so it drops its own stored samples is blocked`() {
        val registry = TemplateRegistry.load()
        // Re-drafting mtn.receive from the bank message alone: too specific for the interest payout.
        val narrow = TemplateSuggester.suggest(Samples.MTN, listOf(Samples.MTN_RECEIVE))
            .toTemplate(id = "mtn.receive", account = "MTN_MOMO")

        val report = TemplateGuard.check(registry, narrow, stored, candidateSamples = emptyList())

        println(report.describe())
        assertFalse(report.ok)
        assertEquals(listOf(NewSamples.INTEREST), report.ownFailures)
    }

    // ---------------- 3. One timestamp rule ----------------

    @Test
    fun `no date in the message - use arrival`() {
        val t = parse(Samples.AIRTEL, Samples.AIRTEL_SEND)
        val r = resolveInKampala(t, eat(2026, 9, 20, 10, 15))
        assertEquals(TimeSource.RECEIVED, r.source)
        assertEquals(LocalDateTime.of(2026, 9, 20, 10, 15), r.occurredAt)
    }

    @Test
    fun `date only - borrow the arrival time when it arrived the same day`() {
        val t = parse(Samples.AIRTEL, Samples.AIRTEL_INTERNATIONAL)
        val r = resolveInKampala(t, eat(2026, 9, 28, 17, 5))
        assertEquals(TimeSource.MESSAGE_DATE_WITH_RECEIVED_TIME, r.source)
        assertEquals(LocalDateTime.of(2026, 9, 28, 17, 5), r.occurredAt)
        assertTrue(r.flags.isEmpty())
    }

    @Test
    fun `full timestamp - trust the message, flag it when arrival disagrees`() {
        val paid = parse(Samples.AIRTEL, Samples.AIRTEL_PAID_28)
        val normal = resolveInKampala(paid, eat(2026, 9, 28, 20, 14, 30))
        assertEquals(TimeSource.MESSAGE, normal.source)
        assertTrue(normal.flags.isEmpty())

        val delayed = resolveInKampala(parse(Samples.BANK, Samples.BANK_DEBIT_105K), eat(2026, 10, 1, 9, 0))
        assertEquals(setOf(TimeFlag.FAR_FROM_RECEIVED), delayed.flags)

        val future = resolveInKampala(paid, eat(2026, 9, 28, 19, 0))
        assertTrue(TimeFlag.AFTER_RECEIVED in future.flags)
    }

    @Test
    fun `ambiguous card date is checked against arrival`() {
        val topUp = parse(Samples.CARD, Samples.CARD_TOPUP)
        assertTrue(topUp.dateIsAmbiguous)
        assertFalse(parse(Samples.BANK, Samples.BANK_DEBIT_105K).dateIsAmbiguous, "28-09 can only be 28 September")

        // Arrived 6 July: day-month reading is right.
        assertTrue(resolveInKampala(topUp, eat(2026, 7, 6, 9, 27)).flags.isEmpty())
        // Arrived 7 June: the template has day and month the wrong way round.
        val swapped = resolveInKampala(topUp, eat(2026, 6, 7, 9, 27))
        assertTrue(TimeFlag.POSSIBLE_DAY_MONTH_SWAP in swapped.flags)
    }

    @Test
    fun `transaction ids out of time order are reported`() {
        val topUp = parse(Samples.CARD, Samples.CARD_TOPUP)
        val purchase = parse(Samples.CARD, Samples.CARD_PURCHASE)
        val items = listOf(
            topUp to resolveInKampala(topUp, eat(2026, 7, 6, 9, 27)),
            purchase to resolveInKampala(purchase, eat(2026, 7, 6, 9, 40)),
        )
        val conflicts = TimestampResolver.orderingConflicts(items)
        assertEquals(1, conflicts.size)
        assertEquals("886102", conflicts[0].earlierId)
        assertEquals("886103", conflicts[0].laterId)
    }
}
