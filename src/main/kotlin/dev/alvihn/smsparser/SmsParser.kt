package dev.alvihn.smsparser

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Turns raw SMS into [ParseResult]s using data-driven [ParserTemplate]s.
 *
 * Pure Kotlin, no Android dependencies, so it can be unit-tested on the JVM and dropped
 * into the Android app as a plain library module.
 */
/** Tells apart a provider's sender name ("MTNMobMoney") from a personal phone number. */
object SenderCheck {
    private val PHONE = Regex("""^\+?[\d\s-]{7,16}$""")

    fun looksLikePhoneNumber(sender: String): Boolean =
        PHONE.matches(sender.trim()) && sender.count(Char::isDigit) >= 7
}

class SmsParser(templates: List<ParserTemplate>) {

    /** The templates this parser tries, in order. */
    val templates: List<ParserTemplate> = templates.toList()

    private val compiled: List<CompiledTemplate> = templates.map(::compile)

    /**
     * Normal path: only templates registered for [sender] are tried, so only messages from a
     * trusted sender ID ever become a [ParseResult.Parsed] transaction.
     *
     * A money message from any other sender is checked against every template, but a match only
     * comes back as [ParseResult.Reason.UNVERIFIED_SENDER] for you to confirm. Anyone can send an
     * SMS that copies MTN's wording, and counting those would add fake income to your totals.
     */
    fun parse(sender: String, body: String): ParseResult {
        val candidates = compiled.filter { t -> t.template.senderIds.any { it.equals(sender, ignoreCase = true) } }
        if (candidates.isNotEmpty()) return tryTemplates(candidates, sender, body)

        val looksFinancial = FinancialSignal.looksFinancial(body)
        if (!looksFinancial) {
            return ParseResult.Unparsed(sender, body, ParseResult.Reason.UNKNOWN_SENDER, looksFinancial = false)
        }
        val normalized = normalize(body)
        val match = compiled.firstOrNull { it.regex.find(normalized) != null }
            ?: return ParseResult.Unparsed(sender, body, ParseResult.Reason.NO_TEMPLATE_MATCHED, looksFinancial = true)
        return ParseResult.Unparsed(
            sender, body, ParseResult.Reason.UNVERIFIED_SENDER,
            detail = "Wording matches ${match.template.id}, but $sender is not one of its senders",
            looksFinancial = true,
            matchedTemplateId = match.template.id,
            senderIsPhoneNumber = SenderCheck.looksLikePhoneNumber(sender),
        )
    }

    /**
     * Tries every template regardless of sender. Useful during Phase 0 to discover which
     * sender IDs your phone actually shows; not for production use, because it trusts any sender.
     */
    fun parseIgnoringSender(body: String): ParseResult = tryTemplates(compiled, sender = "?", body = body)

    /** How a stored sample is checked: by its sender, or ignoring the sender when it has none. */
    fun parseSample(sample: TemplateSample): ParseResult =
        if (sample.sender.isBlank()) parseIgnoringSender(sample.body) else parse(sample.sender, sample.body)

    /**
     * Ids of every template that matches, not just the first. More than one means two templates
     * overlap, which [TemplateGuard] reports before a new template is saved.
     */
    fun matchingTemplateIds(sender: String, body: String): List<String> {
        val normalized = normalize(body)
        return compiled
            .filter { t -> sender.isBlank() || t.template.senderIds.any { it.equals(sender, ignoreCase = true) } }
            .filter { it.regex.find(normalized) != null }
            .map { it.template.id }
    }

    private fun isAmbiguousFormat(format: String?): Boolean =
        format != null && "MM" in format && "MMM" !in format && "dd" in format

    private fun tryTemplates(candidates: List<CompiledTemplate>, sender: String, body: String): ParseResult {
        val normalized = normalize(body)
        for (candidate in candidates) {
            val match = candidate.regex.find(normalized) ?: continue
            return try {
                ParseResult.Parsed(build(candidate, match, sender, body, normalized))
            } catch (e: FieldException) {
                ParseResult.Unparsed(sender, body, ParseResult.Reason.FIELD_ERROR, "${candidate.template.id}: ${e.message}", looksFinancial = true)
            }
        }
        return ParseResult.Unparsed(sender, body, ParseResult.Reason.NO_TEMPLATE_MATCHED, looksFinancial = FinancialSignal.looksFinancial(body))
    }

    private fun build(
        c: CompiledTemplate,
        match: MatchResult,
        sender: String,
        rawBody: String,
        normalized: String,
    ): ParsedTransaction {
        val t = c.template
        fun group(name: String): String? =
            if (name in c.groupNames) match.groups[name]?.value?.trim()?.takeIf { it.isNotEmpty() } else null

        val amount = money(group("amount"), "amount") ?: throw FieldException("amount is required")
        val (date, time) = parseDate(group("date"), t.dateFormat, t.extraDateFormats)
        val txnId = group("tid")
        val extras = (c.groupNames - KNOWN_GROUPS)
            .mapNotNull { name -> group(name)?.let { name to it } }
            .toMap()

        return ParsedTransaction(
            templateId = t.id,
            templateVersion = t.version,
            account = t.account,
            sender = sender,
            kind = t.kind,
            direction = t.direction,
            amount = amount,
            currency = group("currency") ?: t.currency,
            fee = money(group("fee"), "fee") ?: BigDecimal.ZERO,
            tax = money(group("tax"), "tax") ?: BigDecimal.ZERO,
            counterparty = group("counterparty")?.trimEnd('.', ',', ' ')?.takeIf { it.isNotEmpty() },
            counterpartyRef = group("counterpartyRef"),
            providerTxnId = txnId,
            balanceAfter = money(group("balance"), "balance"),
            messageDate = date,
            messageTime = time,
            dateIsAmbiguous = date != null && isAmbiguousFormat(t.dateFormat) &&
                date.dayOfMonth <= 12 && date.dayOfMonth != date.monthValue,
            foreignAmount = money(group("foreignAmount"), "foreignAmount"),
            foreignCurrency = group("foreignCurrency"),
            extras = extras,
            // Provider IDs are the best key. Formats without one (MTN withdrawals, bank debits)
            // print a timestamp to the second, so the normalised body is unique enough.
            dedupKey = if (txnId != null) "${t.account}:tid:$txnId" else "${t.account}:body:${sha256(normalized)}",
            rawBody = rawBody,
            accountCurrency = t.accountCurrency ?: t.currency,
            country = t.country,
        )
    }

    private fun parseDate(value: String?, format: String?, extra: List<String>): Pair<LocalDate?, java.time.LocalTime?> {
        if (value == null) return null to null
        if (format == null) throw FieldException("date group present but template has no dateFormat")
        for (f in listOf(format) + extra) {
            tryParseDate(value, f)?.let { return it }
        }
        throw FieldException("date '$value' does not fit '${(listOf(format) + extra).joinToString("' or '")}'")
    }

    private fun tryParseDate(value: String, format: String): Pair<LocalDate?, java.time.LocalTime?>? {
        val formatter = java.time.format.DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern(format)
            .toFormatter(Locale.ENGLISH)
        return try {
            if (format.any { it in "HhmsaK" }) {
                val dt = LocalDateTime.parse(value, formatter)
                dt.toLocalDate() to dt.toLocalTime()
            } else {
                LocalDate.parse(value, formatter) to null
            }
        } catch (e: DateTimeParseException) {
            null
        }
    }

    private fun money(value: String?, field: String): BigDecimal? {
        if (value == null) return null
        return value.replace(",", "").toBigDecimalOrNull() ?: throw FieldException("$field '$value' is not a number")
    }

    private class FieldException(message: String) : Exception(message)

    private data class CompiledTemplate(val template: ParserTemplate, val regex: Regex, val groupNames: Set<String>)

    companion object {
        /** Money & account numbers: 16,000 · 500.0 · 256XXXXXXXXX000 · 4XXXXXXXXX000. */
        internal const val NUM = """(?:\d(?:[\d,]*\d)?(?:\.\d+)?|[0-9Xx*]*\d[0-9Xx*]*)"""

        private val GROUP_NAME = Regex("""\(\?<([a-zA-Z][a-zA-Z0-9]*)>""")

        private val KNOWN_GROUPS = setOf(
            "amount", "currency", "fee", "tax", "counterparty", "counterpartyRef",
            "tid", "balance", "date", "foreignAmount", "foreignCurrency",
        )

        private val JSON = Json { ignoreUnknownKeys = true; prettyPrint = true }

        @JvmStatic
        fun fromJson(json: String): SmsParser = SmsParser(templatesFromJson(json))

        @JvmStatic
        fun templatesFromJson(json: String): List<ParserTemplate> = JSON.decodeFromString(json)

        @JvmStatic
        fun templatesToJson(templates: List<ParserTemplate>): String = JSON.encodeToString(templates)

        @JvmStatic
        fun samplesFromJson(json: String): List<TemplateSample> = JSON.decodeFromString(json)

        @JvmStatic
        fun samplesToJson(samples: List<TemplateSample>): String = JSON.encodeToString(samples)

        @JvmStatic
        @JvmOverloads
        fun bundledTemplates(resource: String = "/parser-templates.json"): List<ParserTemplate> {
            val text = SmsParser::class.java.getResource(resource)?.readText()
                ?: error("Template resource $resource not found")
            return templatesFromJson(text)
        }

        /** Loads the bundled templates. On Android you would read the same file from assets instead. */
        @JvmStatic
        @JvmOverloads
        fun fromClasspath(resource: String = "/parser-templates.json"): SmsParser = SmsParser(bundledTemplates(resource))

        /**
         * Every bundled template, for every country. The usual way to start.
         * From Java, where `default` is a keyword, call `SmsParser.defaultParser()`.
         */
        @JvmStatic
        @JvmName("defaultParser")
        fun default(): SmsParser = fromClasspath()

        /**
         * Only the bundled templates for these countries (ISO codes such as "UG", "KE", "GH").
         * Fewer templates means fewer chances for a look-alike message to match the wrong one.
         */
        @JvmStatic
        fun forCountries(vararg countries: String): SmsParser {
            val wanted = countries.map { it.uppercase() }.toSet()
            return SmsParser(bundledTemplates().filter { it.country?.uppercase() in wanted })
        }

        /**
         * Standardises the message for parsing:
         * 1. Adds spaces after punctuation followed by letters (e.g. "1,500.Tax" -> "1,500. Tax").
         * 2. Collapses all runs of whitespace into single spaces.
         */
        @JvmStatic
        fun normalize(body: String): String = body
            .replace(Regex("""([.:,])([a-zA-Z])"""), "$1 $2")
            .replace(Regex("""\s+"""), " ")
            .trim()

        private fun compile(t: ParserTemplate): CompiledTemplate {
            val expanded = "^" + t.pattern.removePrefix("^").replace("{NUM}", NUM)
            val regex = try {
                // Providers change capitalisation without notice ("Received" vs "received",
                // "New Balance"), and case never changes what a message means.
                Regex(expanded, RegexOption.IGNORE_CASE)
            } catch (e: Exception) {
                throw IllegalArgumentException("Template ${t.id} has an invalid pattern: ${e.message}", e)
            }
            val names = GROUP_NAME.findAll(expanded).map { it.groupValues[1] }.toSet()
            require("amount" in names) { "Template ${t.id} must capture an 'amount' group" }
            require("date" !in names || t.dateFormat != null) { "Template ${t.id} captures 'date' but has no dateFormat" }
            return CompiledTemplate(t, regex, names)
        }

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
}
