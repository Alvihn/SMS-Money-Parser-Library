package dev.alvihn.smsparser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The sample corpus is the accuracy benchmark: every sample states the values it must parse to. */
class CorpusTest {

    private val samples = TemplateGuard.bundledSamples()

    @Test
    fun `every sample says what it must parse to`() {
        val missing = samples.filter { it.expected?.amount == null }.map { it.templateId }
        assertEquals(emptyList(), missing)
    }

    @Test
    fun `COVERAGE md matches the templates`() {
        val file = File("COVERAGE.md")
        assertTrue(file.exists(), "run ./gradlew coverage")
        assertEquals(Coverage.markdown(), file.readText(), "COVERAGE.md is out of date: run ./gradlew coverage")
    }

    @Test
    fun `a wrong expectation is caught`() {
        val s = samples.first { it.templateId == "ke.mpesa.received" }
        val t = (SmsParser.default().parseSample(s) as ParseResult.Parsed).transaction
        val wrong = s.expected!!.copy(amount = "1", counterpartyRef = "0700000000")
        assertEquals(2, wrong.mismatches(t).size)
    }

    @Test
    fun `anonymised samples keep their format and lose their details`() {
        val parser = SmsParser.default()
        for (s in samples) {
            val before = (parser.parseSample(s) as ParseResult.Parsed).transaction
            val shared = Anonymiser.anonymise(s.body, parser)
            val after = parser.parseSample(s.copy(body = shared))
            assertIs<ParseResult.Parsed>(after, "anonymised text no longer parses: $shared")
            assertEquals(s.templateId, after.transaction.templateId, shared)
            before.providerTxnId?.takeIf { it.any(Char::isDigit) }?.let { assertFalse(it in shared, "transaction ID kept: $shared") }
            before.counterpartyRef?.takeIf { it.length >= 7 }?.let { assertFalse(it in shared, "number kept: $shared") }
            if (before.balanceAfter != null && before.balanceAfter!!.signum() != 0) {
                assertNotEquals(0, before.balanceAfter!!.compareTo(after.transaction.balanceAfter), "balance kept: $shared")
            }
        }
    }

    @Test
    fun `the JSON Schema knows every template field and kind`() {
        val schema = Json.parseToJsonElement(File("schema/parser-templates.schema.json").readText()).jsonObject
        val props = schema.getValue("items").jsonObject.getValue("properties").jsonObject
        val fields = (0 until ParserTemplate.serializer().descriptor.elementsCount)
            .map { ParserTemplate.serializer().descriptor.getElementName(it) }.toSet()
        assertEquals(fields, props.keys)
        val kinds = props.getValue("kind").jsonObject.getValue("enum").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(TransactionKind.entries.map { it.name }, kinds)
    }
}
