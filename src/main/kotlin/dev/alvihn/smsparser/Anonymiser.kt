package dev.alvihn.smsparser

import java.math.BigDecimal

/**
 * Makes a message safe to share as a sample: the wording stays exactly as the provider wrote it,
 * while names, phone and account numbers, transaction IDs and balances become made-up values of
 * the same shape. Shape matters, because a template that expects 12 digits must still match.
 *
 * It works best on messages a template already understands, because then it knows which words
 * are a name. On anything else it only swaps long numbers and e-mail addresses, so read the
 * result before you share it.
 */
object Anonymiser {

    private val LONG_NUMBER = Regex("""\+?\d[\d*Xx]{5,}\d""")
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+\.[\w.]+""")
    private val NUMBER = Regex(SmsParser.NUM)
    private val NOT_A_PERSON = setOf(
        TransactionKind.BUNDLE_PURCHASE, TransactionKind.AIRTIME_PURCHASE, TransactionKind.BILL_PAYMENT,
        TransactionKind.BILL_RECEIPT, TransactionKind.MERCHANT_PAYMENT, TransactionKind.CARD_PURCHASE,
    )
    private val FAKE_NAMES = listOf("JANE DOE", "JOHN DOE", "ALEX MWANGI", "SAM OTIENO", "GRACE AUMA", "PETER BANDA")

    fun anonymise(body: String, parser: SmsParser = SmsParser.default()): String {
        val t = (parser.parseIgnoringSender(body) as? ParseResult.Parsed)?.transaction
        val template = t?.let { parsed -> parser.templates.firstOrNull { it.id == parsed.templateId } }
        val only = template?.let { SmsParser(listOf(it)) }
        var out = body
        // Each swap is kept only if the message still fits its template, so the shared sample stays useful.
        fun attempt(change: (String) -> String) {
            val next = change(out)
            if (only == null || only.parseIgnoringSender(next) is ParseResult.Parsed) out = next
        }
        if (t != null) {
            // Products, billers and shops are kept: they're part of the format, not personal.
            t.counterparty?.takeIf { t.kind !in NOT_A_PERSON && it.any(Char::isLetter) }?.let { name ->
                attempt { it.replace(name, fakeName(name)) }
            }
            t.providerTxnId?.let { tid -> attempt { it.replace(tid, scramble(tid)) } }
            t.balanceAfter?.let { balance -> attempt { replaceNumberEqualTo(it, balance) } }
        }
        attempt { LONG_NUMBER.replace(it) { m -> scramble(m.value) } }
        attempt { EMAIL.replace(it, "someone@example.com") }
        return out
    }

    private fun fakeName(real: String): String {
        val words = real.trim().split(Regex("\\s+")).size
        val pick = FAKE_NAMES[Math.floorMod(real.hashCode(), FAKE_NAMES.size)]
        val name = if (words >= 3) "$pick ${FAKE_NAMES[Math.floorMod(real.hashCode() / 7, FAKE_NAMES.size)].split(' ').last()}" else pick
        return if (real == real.lowercase()) name.lowercase() else name
    }

    /** Swaps each digit and letter for another of the same kind, keeping masks (* and X), signs and separators. */
    internal fun scramble(value: String): String {
        var i = 0
        return value.map { c ->
            when {
                c.isDigit() -> ('0' + (c - '0' + 3 + (i++ % 5)) % 10)
                c == 'X' || c == 'x' || c == '*' -> c
                c.isUpperCase() -> ('A' + (c - 'A' + 7 + (i++ % 3)) % 26)
                c.isLowerCase() -> ('a' + (c - 'a' + 7 + (i++ % 3)) % 26)
                else -> c
            }
        }.joinToString("")
    }

    /** Every printed copy of the balance gets the same made-up figure (MTN prints it twice). */
    private fun replaceNumberEqualTo(body: String, value: BigDecimal): String =
        NUMBER.replace(body) { m ->
            if (m.value.replace(",", "").toBigDecimalOrNull()?.compareTo(value.abs()) != 0) return@replace m.value
            // Keep the first digit non-zero so "0.52" stays a plausible "3.85", not "00.52".
            val fake = scramble(m.value)
            if (m.value.count(Char::isDigit) > 1 && fake.first() == '0') "1" + fake.drop(1) else fake
        }
}
