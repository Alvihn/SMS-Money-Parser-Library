package dev.alvihn.smsparser

import kotlinx.serialization.Serializable

/*
 * Upgrade 2: a new template can't quietly break an existing one.
 *
 * Every template keeps the messages it was built or tested on. Before a template is saved, the
 * guard re-runs all of them against the registry as it would be after the save:
 *   - a sample that now goes to a different template was "stolen": blocked
 *   - the new template failing its own samples: blocked
 *   - a sample matching two or more templates: allowed (order decides) but shown as a warning,
 *     because it means one pattern is looser than it should be
 */

/**
 * A message a template must parse. [sender] is blank for templates whose sender ID isn't
 * confirmed yet; those samples are checked with [SmsParser.parseIgnoringSender].
 */
@Serializable
data class TemplateSample(
    val templateId: String,
    val sender: String,
    val body: String,
    /** What the parse must produce. Checked by the test suite and shown in COVERAGE.md. */
    val expected: SampleExpectation? = null,
)

/**
 * Field values a sample must parse to. Money is written as text ("1500.00") so JSON keeps it
 * exact; it is compared as a number, so "1500" and "1500.00" agree. Null means "not checked".
 */
@Serializable
data class SampleExpectation(
    val amount: String? = null,
    val fee: String? = null,
    val tax: String? = null,
    val balance: String? = null,
    val currency: String? = null,
    val tid: String? = null,
    val counterparty: String? = null,
    val counterpartyRef: String? = null,
    /** ISO date, "2026-03-14". */
    val date: String? = null,
    /** 24-hour time, "09:41". */
    val time: String? = null,
) {
    /** Differences between this expectation and [t], one line each; empty when it all fits. */
    fun mismatches(t: ParsedTransaction): List<String> {
        val out = mutableListOf<String>()
        fun money(name: String, want: String?, got: java.math.BigDecimal?) {
            if (want != null && (got == null || want.toBigDecimal().compareTo(got) != 0)) out += "$name: expected $want, got $got"
        }
        fun text(name: String, want: String?, got: String?) {
            if (want != null && want != got) out += "$name: expected '$want', got '$got'"
        }
        money("amount", amount, t.amount)
        money("fee", fee, t.fee)
        money("tax", tax, t.tax)
        money("balance", balance, t.balanceAfter)
        text("currency", currency, t.currency)
        text("tid", tid, t.providerTxnId)
        text("counterparty", counterparty, t.counterparty)
        text("counterpartyRef", counterpartyRef, t.counterpartyRef)
        text("date", date, t.messageDate?.toString())
        text("time", time, t.messageTime?.toString()?.take(5))
        return out
    }
}

data class GuardReport(
    val stolen: List<Stolen>,
    val ownFailures: List<String>,
    val overlaps: List<Overlap>,
) {
    data class Stolen(val sample: TemplateSample, val nowParsedBy: String?)
    data class Overlap(val sample: TemplateSample, val matchingTemplates: List<String>)

    val ok: Boolean get() = stolen.isEmpty() && ownFailures.isEmpty()

    fun describe(): String = buildString {
        if (ok && overlaps.isEmpty()) append("OK: every stored sample still goes to its own template.")
        stolen.forEach { appendLine("BLOCKED: a ${it.sample.templateId} message would now go to ${it.nowParsedBy ?: "no template"}: ${it.sample.body.take(60)}") }
        ownFailures.forEach { appendLine("BLOCKED: the new template fails its own sample: ${it.take(60)}") }
        overlaps.forEach { appendLine("WARNING: matches ${it.matchingTemplates.joinToString()}: ${it.sample.body.take(60)}") }
    }
}

object TemplateGuard {

    /**
     * @param stored samples of every existing template (bundled plus the ones saved on the phone)
     * @param candidateSamples the messages the new template was drafted from
     */
    fun check(
        registry: TemplateRegistry,
        candidate: ParserTemplate,
        stored: List<TemplateSample>,
        candidateSamples: List<TemplateSample>,
        isOverride: Boolean = false,
    ): GuardReport {
        val after = registry.withUserTemplate(candidate).parser()
        fun winner(s: TemplateSample) = (after.parseSample(s) as? ParseResult.Parsed)?.transaction?.templateId

        val stolen = stored
            .filter { it.templateId != candidate.id }
            .mapNotNull { s ->
                val won = winner(s)
                if (won != s.templateId) GuardReport.Stolen(s, won) else null
            }

        // When editing an existing template, if it's an override, we test new candidate samples; otherwise old ones must keep parsing too.
        val own = if (isOverride) candidateSamples else candidateSamples + stored.filter { it.templateId == candidate.id }
        val ownFailures = own
            .filter { s -> winner(s) != candidate.id }
            .map { it.body }
            .distinct()

        val overlaps = (stored + candidateSamples)
            .mapNotNull { s ->
                val ids = after.matchingTemplateIds(s.sender, s.body)
                if (ids.size > 1) GuardReport.Overlap(s, ids) else null
            }

        return GuardReport(stolen, ownFailures, overlaps)
    }

    /** Samples that ship with the app, one set per bundled template. Also a regression suite. */
    fun bundledSamples(resource: String = "/template-samples.json"): List<TemplateSample> {
        val text = TemplateGuard::class.java.getResource(resource)?.readText()
            ?: error("Sample resource $resource not found")
        return SmsParser.samplesFromJson(text)
    }
}
