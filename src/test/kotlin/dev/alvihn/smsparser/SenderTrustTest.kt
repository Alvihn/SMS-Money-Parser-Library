package dev.alvihn.smsparser

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Only trusted sender IDs produce transactions; look-alike messages wait for you. */
class SenderTrustTest {

    private val parser = SmsParser.fromClasspath()

    @Test
    fun `a copy of an MTN receive sent from a phone number is never counted`() {
        val r = parser.parse("+256700000099", Samples.MTN_RECEIVE)

        assertIs<ParseResult.Unparsed>(r)
        assertEquals(ParseResult.Reason.UNVERIFIED_SENDER, r.reason)
        assertEquals("mtn.receive", r.matchedTemplateId)
        assertTrue(r.senderIsPhoneNumber, "a personal number is the classic fake-MoMo scam")
        assertTrue(r.looksFinancial)
    }

    @Test
    fun `a new sender name is held for review and trusted with one confirmation`() {
        val r = parser.parse("MoMo", Samples.MTN_RECEIVE)
        assertIs<ParseResult.Unparsed>(r)
        assertEquals(ParseResult.Reason.UNVERIFIED_SENDER, r.reason)
        assertFalse(r.senderIsPhoneNumber)

        val registry = TemplateRegistry.load().withSenderAdded(r.matchedTemplateId!!, "MoMo")
        val trusted = registry.parser().parse("MoMo", Samples.MTN_RECEIVE)

        assertIs<ParseResult.Parsed>(trusted)
        assertEquals("MTN_MOMO", trusted.transaction.account)
        assertEquals(TemplateRegistry.load().version("mtn.receive"), registry.version("mtn.receive"),
            "only the sender list changed, so rows already parsed don't need re-parsing")
    }

    @Test
    fun `a phone number can't be added as a trusted sender`() {
        assertFailsWith<IllegalArgumentException> {
            TemplateRegistry.load().withSenderAdded("mtn.receive", "0772 000 000")
        }
    }

    @Test
    fun `sender names and phone numbers are told apart`() {
        assertTrue(SenderCheck.looksLikePhoneNumber("+256700000099"))
        assertTrue(SenderCheck.looksLikePhoneNumber("0772 000 000"))
        assertFalse(SenderCheck.looksLikePhoneNumber("MTNMobMoney"))
        assertFalse(SenderCheck.looksLikePhoneNumber("165"), "short codes are not personal numbers")
    }

    @Test
    fun `held messages stay out of the new-format inbox`() {
        val unparsed = listOf(
            parser.parse("+256700000099", Samples.MTN_RECEIVE),
            parser.parse("MTN", "You have been charged 700 shs for Weekly_Data_Saver."),
        ).filterIsInstance<ParseResult.Unparsed>()

        val clusters = FormatClusterer.cluster(unparsed)

        assertEquals(1, clusters.size)
        assertTrue(clusters.single().messages.single().startsWith("You have been charged"))
    }

    @Test
    fun `trusting a sender back-fills its held messages on the next re-parse`() {
        val before = TemplateRegistry.load()
        val messages = listOf(StoredMessage(1, "MoMo", Samples.MTN_RECEIVE, Instant.parse("2026-06-20T10:51:00Z")))
        assertIs<Reparser.Outcome.StillUnparsed>(Reparser.plan(messages, emptyMap(), before).single())

        val after = before.withSenderAdded("mtn.receive", "MoMo")
        assertIs<Reparser.Outcome.NewlyParsed>(Reparser.plan(messages, emptyMap(), after).single())
    }
}
