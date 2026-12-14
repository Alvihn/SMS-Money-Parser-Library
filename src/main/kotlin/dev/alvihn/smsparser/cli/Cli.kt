package dev.alvihn.smsparser.cli

import dev.alvihn.smsparser.Anonymiser
import dev.alvihn.smsparser.Coverage
import dev.alvihn.smsparser.FormatClusterer
import dev.alvihn.smsparser.ParseResult
import dev.alvihn.smsparser.ParsedTransaction
import dev.alvihn.smsparser.SmsParser
import dev.alvihn.smsparser.TemplateGuard
import dev.alvihn.smsparser.TemplateSuggester
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.system.exitProcess

/**
 * Command-line helper for contributors. Everything runs on your machine; nothing is sent anywhere.
 *
 *   parse  <sender> <message>       parse one message and print the result as JSON
 *   parse  --file <path>            parse many: one "sender<TAB>message" per line
 *   draft  <sender> --file <path>   group messages by format and propose a template for each group
 *   anonymise --file <path>         replace names, numbers and IDs with made-up ones before you share
 *   check                           run every bundled sample and its expected values
 *   coverage [path]                 rewrite COVERAGE.md (default: ./COVERAGE.md)
 *
 * Through Gradle: ./gradlew cli --args="parse MPESA 'TLA1B2C3D4 Confirmed...'"
 */
fun main(args: Array<String>) {
    val code = when (args.firstOrNull()) {
        "parse" -> parse(args.drop(1))
        "draft" -> draft(args.drop(1))
        "anonymise", "anonymize" -> anonymise(args.drop(1))
        "check" -> check()
        "coverage" -> coverage(args.drop(1))
        else -> usage()
    }
    exitProcess(code)
}

private val pretty = Json { prettyPrint = true }

private fun usage(): Int {
    System.err.println(
        """
        sms-money-parser-library command-line helper

          parse <sender> <message>       parse one message
          parse --file <path>            one "sender<TAB>message" per line
          draft <sender> --file <path>   propose templates from your own messages, one per line
          anonymise --file <path>        swap names, numbers and IDs for made-up ones, one message per line
          check                          run the bundled samples and their expected values
          coverage [path]                rewrite COVERAGE.md
        """.trimIndent(),
    )
    return 2
}

private fun fileArg(args: List<String>): File? =
    args.indexOf("--file").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }?.let(::File)

private fun parse(args: List<String>): Int {
    val parser = SmsParser.default()
    val file = fileArg(args)
    val inputs = if (file != null) {
        file.readLines().filter { it.isNotBlank() }.map { line ->
            val tab = line.indexOf('\t')
            if (tab < 0) "" to line else line.substring(0, tab) to line.substring(tab + 1)
        }
    } else {
        if (args.size < 2) return usage()
        listOf(args[0] to args.drop(1).joinToString(" "))
    }
    var failures = 0
    for ((sender, body) in inputs) {
        val r = if (sender.isBlank()) parser.parseIgnoringSender(body) else parser.parse(sender, body)
        if (r !is ParseResult.Parsed) failures++
        println(pretty.encodeToString(JsonElement.serializer(), toJson(r)))
    }
    return if (failures == 0) 0 else 1
}

internal fun toJson(r: ParseResult): JsonElement = when (r) {
    is ParseResult.Parsed -> toJson(r.transaction)
    is ParseResult.Unparsed -> buildJsonObject {
        put("parsed", false)
        put("reason", r.reason.name)
        put("detail", r.detail)
        put("looksFinancial", r.looksFinancial)
        put("matchedTemplateId", r.matchedTemplateId)
        put("senderIsPhoneNumber", r.senderIsPhoneNumber)
    }
}

internal fun toJson(t: ParsedTransaction): JsonElement = buildJsonObject {
    put("parsed", true)
    put("templateId", t.templateId)
    put("country", t.country)
    put("account", t.account)
    put("kind", t.kind.name)
    put("direction", t.direction.name)
    put("amount", t.amount.toPlainString())
    put("currency", t.currency)
    put("fee", t.fee.toPlainString())
    put("tax", t.tax.toPlainString())
    put("balanceAfter", t.balanceAfter?.toPlainString())
    put("accountCurrency", t.accountCurrency)
    put("counterparty", t.counterparty)
    put("counterpartyRef", t.counterpartyRef)
    put("providerTxnId", t.providerTxnId)
    put("date", t.messageDate?.toString())
    put("time", t.messageTime?.toString())
    put("extras", buildJsonObject { t.extras.forEach { (k, v) -> put(k, v) } })
}

private fun draft(args: List<String>): Int {
    val sender = args.firstOrNull { it != "--file" } ?: return usage()
    val file = fileArg(args) ?: return usage()
    val messages = file.readLines().filter { it.isNotBlank() }
    val groups = messages.groupBy { FormatClusterer.signature(it) }
    for ((signature, group) in groups) {
        val d = TemplateSuggester.suggest(sender, group)
        println("== ${group.size} message(s): $signature")
        print(d.describe())
        println("pattern: ${d.pattern()}")
        d.slots.firstOrNull { d.guessedRoles[it.index] == "date" }?.dateShape?.let { println("dateFormat: ${it.format}") }
        println()
    }
    return 0
}

private fun anonymise(args: List<String>): Int {
    val file = fileArg(args) ?: return usage()
    file.readLines().filter { it.isNotBlank() }.forEach { println(Anonymiser.anonymise(it)) }
    System.err.println("Check every line by eye before you share it: names in unusual places can slip through.")
    return 0
}

private fun check(): Int {
    val parser = SmsParser.default()
    var bad = 0
    for (s in TemplateGuard.bundledSamples()) {
        val r = parser.parseSample(s)
        val problems = when {
            r !is ParseResult.Parsed -> listOf("not parsed: ${(r as ParseResult.Unparsed).reason}")
            r.transaction.templateId != s.templateId -> listOf("went to ${r.transaction.templateId}")
            else -> s.expected?.mismatches(r.transaction).orEmpty()
        }
        if (problems.isNotEmpty()) {
            bad++
            println("${s.templateId}: ${problems.joinToString("; ")}\n  ${s.body}")
        }
    }
    println(if (bad == 0) "All samples pass." else "$bad sample(s) failed.")
    return if (bad == 0) 0 else 1
}

private fun coverage(args: List<String>): Int {
    val target = File(args.firstOrNull() ?: "COVERAGE.md")
    target.writeText(Coverage.markdown())
    println("Wrote ${target.path}")
    return 0
}
