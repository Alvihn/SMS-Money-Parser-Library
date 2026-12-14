package dev.alvihn.smsparser

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A provider rewording a known message is caught as a change, not mistaken for a new format. */
class FormatDriftTest {

    private val parser = SmsParser.fromClasspath()
    private val finder = NearMissFinder.bundled()

    /** MTN receive with the balance line reworded. */
    private val reworded = Samples.MTN_RECEIVE.replace("New balance: UGX 80290", "Your new balance is UGX 80290")

    @Test
    fun `capitalisation changes still parse with the existing template`() {
        val shouted = Samples.MTN_RECEIVE.replace("You have received", "You have Received").replace("New balance", "New Balance")
        val r = parser.parse(Samples.MTN, shouted)
        assertIs<ParseResult.Parsed>(r)
        assertEquals("mtn.receive", r.transaction.templateId)
    }

    @Test
    fun `a reworded message is matched to the template it used to fit`() {
        assertIs<ParseResult.Unparsed>(parser.parse(Samples.MTN, reworded))

        val miss = finder.closest(Samples.MTN, reworded)

        assertEquals("mtn.receive", miss?.templateId)
        assertTrue(miss!!.addedWords.containsAll(listOf("your", "is")), miss.describe())
        println(miss.describe())
    }

    @Test
    fun `a message with a missing fee line is still recognised`() {
        val noFee = Samples.AIRTEL_SEND.replace("Fee UGX 500.0 ", "")
        assertIs<ParseResult.Unparsed>(parser.parse(Samples.AIRTEL, noFee))

        val miss = finder.closest(Samples.AIRTEL, noFee)

        assertEquals("airtel.p2p_send", miss?.templateId)
        assertTrue(miss!!.removedWords.contains("fee"), miss.describe())
    }

    @Test
    fun `a genuinely new format is not forced onto an old template`() {
        assertNull(finder.closest(Samples.MTN, "Your MoMo loan of UGX 50,000 is due on 2026-07-01. Repay to avoid penalties."))
    }

    @Test
    fun `the review inbox labels a drifted group with the template to fix`() {
        val unparsed = listOf(parser.parse(Samples.MTN, reworded)).filterIsInstance<ParseResult.Unparsed>()
        val cluster = FormatClusterer.cluster(unparsed, finder).single()
        assertEquals("mtn.receive", cluster.nearMiss?.templateId)
    }

    @Test
    fun `redrafting from the old samples plus the new message fits both, under the same id`() {
        val miss = finder.closest(Samples.MTN, reworded)!!
        val draft = finder.redraft(miss, Samples.MTN, listOf(reworded))
        println(draft.describe())

        val registry = TemplateRegistry.load()
        val old = registry.all.first { it.id == miss.templateId }
        val fixed = draft.toTemplate(miss.templateId, old.account, kind = old.kind, direction = old.direction)
        assertEquals(emptyList(), draft.failures(fixed))

        val updated = registry.withUserTemplate(fixed)
        assertEquals(old.version + 1, updated.version(miss.templateId))
        val t = (updated.parser().parse(Samples.MTN, reworded) as ParseResult.Parsed).transaction
        assertEquals(0, BigDecimal("31000").compareTo(t.amount))
    }
}
