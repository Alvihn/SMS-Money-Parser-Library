package dev.alvihn.smsparser

/*
 * Format discovery: how the app learns message formats it has never seen.
 *
 *   1. FinancialSignal     flags unparsed SMS that mention money, from any sender.
 *   2. FormatClusterer     groups those by wording, so 30 bundle messages become one review item.
 *   3. TemplateSuggester   lines the messages in a group up against each other. Words that are the
 *                          same everywhere become fixed text; the parts that change become slots,
 *                          and each slot gets a guessed role (amount, fee, balance, ...).
 *   4. DraftTemplate       what the review screen shows. You confirm or fix the roles, it checks the
 *                          template against every message in the group, and saves it as a "user"
 *                          template in the TemplateRegistry. Re-parse the backlog and they're in.
 */

/** Cheap test for "this SMS is probably about money". Deliberately generous: a false alarm costs one tap. */
object FinancialSignal {
    /**
     * ISO codes and the local spellings people actually see in SMS. Matched as a whole word, so
     * "MK" in "MK1,500" counts but "smk" doesn't.
     */
    val CURRENCY_WORDS = listOf(
        // East Africa
        "UGX", "USh", "Ushs", "Shs", "KES", "KSh", "Kshs", "TZS", "TSh", "Tshs", "RWF", "FRW", "RFW", "BIF", "FBu",
        "SSP", "SOS", "ETB", "Birr", "CDF", "FC",
        // Southern Africa
        "ZMW", "ZK", "K", "MWK", "MK", "MZN", "MT", "ZAR", "BWP", "NAD", "SZL", "LSL", "ZWG", "AOA", "Kz",
        // West and North Africa
        "GHS", "GHC", "GHs", "NGN", "XOF", "XAF", "CFA", "FCFA", "SLE", "Le", "LRD", "GMD", "GNF", "EGP", "MAD", "DH", "TND", "DZD",
        // Asia and beyond
        "INR", "Rs", "PKR", "BDT", "Tk", "LKR", "NPR", "PHP", "IDR", "Rp", "MYR", "RM", "VND",
        "USD", "EUR", "GBP", "AED", "SAR", "QAR", "CAD", "AUD",
    )
    private val SYMBOLS = listOf("₦", "₹", "₵", "GH₵", "$", "US$", "€", "£", "₱", "৳", "₨")

    private val MONEY = Regex(
        "(?i)(?:" +
            "\\b(?:${CURRENCY_WORDS.joinToString("|")})\\.?\\s?${SmsParser.NUM}" +
            "|(?:${SYMBOLS.joinToString("|") { Regex.escape(it) }})\\s?${SmsParser.NUM}" +
            "|${SmsParser.NUM}\\s?(?:/=|shs?\\b|ugx\\b|tsh\\b|frw\\b|rwf\\b|f?cfa\\b|birr\\b)" +
            ")",
    )

    fun looksFinancial(body: String): Boolean = MONEY.containsMatchIn(SmsParser.normalize(body))
}

data class DateShape(val regex: String, val format: String)

/** Splits a message into space-separated chunks, recognising numbers and whole dates. */
internal object Tokenizer {
    enum class Kind { LITERAL, NUM, DATE }

    data class Chunk(
        val kind: Kind,
        val core: String,
        val prefix: String = "",
        val trail: String = "",
        val date: DateShape? = null,
    ) {
        /** Two chunks "match" when they have the same key: identical text, or same-shaped number/date. */
        val key: String
            get() = when (kind) {
                Kind.LITERAL -> "L:$core"
                Kind.NUM -> "N:$prefix|$trail"
                Kind.DATE -> "D:${date!!.format}|$prefix|$trail"
            }
        val original: String get() = prefix + core + trail
    }

    /** Longest first, so a full timestamp wins over its date part. */
    val DATE_SHAPES = listOf(
        DateShape("""[A-Za-z]{3,9} \d{1,2},? \d{4},? \d{1,2}:\d{2}:\d{2}\s+[AP]M""", "MMM d, yyyy, h:mm:ss a"),
        DateShape("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""", "yyyy-MM-dd HH:mm:ss"),
        DateShape("""\d{1,2}-[A-Za-z]{3,9}-\d{4} \d{2}:\d{2}""", "d-MMMM-yyyy HH:mm"),
        DateShape("""\d{2}-\d{2}-\d{4} \d{2}:\d{2}:\d{2}""", "dd-MM-yyyy HH:mm:ss"),
        DateShape("""\d{2}-\d{2}-\d{4} \d{2}:\d{2}""", "dd-MM-yyyy HH:mm"),
        DateShape("""\d{1,2}/\d{1,2}/\d{2} at \d{1,2}:\d{2} [AP]M""", "d/M/yy 'at' h:mm a"),
        DateShape("""\d{2}/[A-Za-z]{3}/\d{4} \d{2}:\d{2}""", "dd/MMM/yyyy HH:mm"),
        DateShape("""\d{2}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""", "dd-MM-yy HH:mm:ss"),
        DateShape("""\d{2}/\d{2}/\d{4}""", "dd/MM/yyyy"),
        DateShape("""\d{4}-\d{2}-\d{2}""", "yyyy-MM-dd"),
    )

    private const val MARK = '\u0001'
    private val MASKED_NUM_PATTERN = """(?:[0-9Xx*]{4,}|${SmsParser.NUM})"""
    private val NUM_CHUNK = Regex("""^(\D*?)($MASKED_NUM_PATTERN)([^\w]*)$""")
    private val DATE_CHUNK = Regex("""^(\D*?)$MARK(\d+)$MARK([^\w]*)$""")
    private val ANY_MARK = Regex("""$MARK(\d+)$MARK""")

    fun tokenize(body: String): List<Chunk> {
        var text = SmsParser.normalize(body)
        val dates = mutableListOf<Pair<String, DateShape>>()
        for (shape in DATE_SHAPES) {
            text = Regex(shape.regex).replace(text) { m ->
                dates += m.value to shape
                "$MARK${dates.size - 1}$MARK"
            }
        }
        return text.split(' ').filter { it.isNotEmpty() }.map { raw ->
            DATE_CHUNK.matchEntire(raw)?.let { m ->
                val (value, shape) = dates[m.groupValues[2].toInt()]
                Chunk(Kind.DATE, value, m.groupValues[1], m.groupValues[3], shape)
            } ?: NUM_CHUNK.matchEntire(raw)?.let { m ->
                var prefix = m.groupValues[1]
                var core = m.groupValues[2]
                val trail = m.groupValues[3]
                if (prefix.length == 1 && prefix[0].isLetter()) {
                    core = prefix + core
                    prefix = ""
                }
                // USSD codes like *165# in adverts are fixed text, not values.
                if (raw.startsWith('*') && raw.endsWith('#')) Chunk(Kind.LITERAL, raw)
                else Chunk(Kind.NUM, core, prefix, trail)
            } ?: Chunk(Kind.LITERAL, ANY_MARK.replace(raw) { dates[it.groupValues[1].toInt()].first })
        }
    }
}

data class FormatCluster(
    val sender: String,
    val signature: String,
    val messages: List<String>,
    /** Set when the group looks like a changed version of an existing template: fix that one instead of adding a new one. */
    val nearMiss: NearMiss? = null,
) {
    fun suggest(): DraftTemplate = TemplateSuggester.suggest(sender, messages)
}

object FormatClusterer {
    /**
     * The message's first word plus its all-lowercase words ("have received from on"). Those stay
     * the same while names, amounts, product codes and dates change. Only the first dozen count,
     * so varying adverts at the end don't split a format into several groups.
     */
    fun signature(body: String): String {
        val chunks = Tokenizer.tokenize(body)
        val first = chunks.firstOrNull()?.takeIf { it.kind == Tokenizer.Kind.LITERAL }?.core.orEmpty()
        val words = chunks
            .filter { it.kind == Tokenizer.Kind.LITERAL }
            .map { it.core.trimEnd('.', ',', ':', ';', '!') }
            .filter { w -> w.isNotEmpty() && w.all(Char::isLowerCase) }
            .take(12)
        return (listOf(first) + words).joinToString(" ")
    }

    /**
     * Groups unparsed financial-looking messages into formats, biggest group first.
     * Messages that already match a template from an unverified sender are left out: they need a
     * "trust this sender?" decision, not a new template.
     */
    fun cluster(unparsed: List<ParseResult.Unparsed>, nearMisses: NearMissFinder? = null): List<FormatCluster> =
        unparsed
            .filter { it.looksFinancial && it.reason != ParseResult.Reason.UNVERIFIED_SENDER }
            .groupBy { it.sender.lowercase() to signature(it.rawBody) }
            .map { (key, group) ->
                val sender = group.first().sender
                val messages = group.map { it.rawBody }
                FormatCluster(sender, key.second, messages, nearMisses?.closest(sender, messages.first()))
            }
            .sortedByDescending { it.messages.size }
}

sealed interface Element

data class Literal(val text: String) : Element

enum class SlotType { NUM, DATE, TEXT }

data class Slot(
    val index: Int,
    val type: SlotType,
    /** The value this slot took in each sample message, in order. */
    val samples: List<String>,
    val prefix: String = "",
    val trail: String = "",
    val dateShape: DateShape? = null,
    val guessedRole: String? = null,
    /** Empty in some samples, so the pattern must allow it to be missing. */
    val optional: Boolean = false,
) : Element

/** A proposed template, before you confirm it. Shown on the review screen. */
data class DraftTemplate(
    val sender: String,
    val elements: List<Element>,
    val samples: List<String>,
    val guessedKind: TransactionKind,
    val guessedDirection: Direction,
) {
    val slots: List<Slot> get() = elements.filterIsInstance<Slot>()

    val guessedRoles: Map<Int, String?> get() = slots.associate { it.index to it.guessedRole }

    /** Regex for the template. [roles] maps slot index to a group name; null means "keep as extra". */
    fun pattern(roles: Map<Int, String?> = guessedRoles): String {
        val out = StringBuilder()
        elements.forEachIndexed { i, e ->
            val piece = when (e) {
                is Literal -> escape(e.text)
                is Slot -> {
                    val name = roles[e.index] ?: defaultName(e)
                    when (e.type) {
                        SlotType.NUM -> {
                            val numPattern = if (name == "tid") "[A-Za-z0-9]+" else "{NUM}"
                            escape(e.prefix) + "(?<$name>$numPattern)" + escape(e.trail)
                        }
                        SlotType.DATE -> escape(e.prefix) + "(?<$name>${e.dateShape!!.regex})" + escape(e.trail)
                        SlotType.TEXT -> escape(e.prefix) + "(?<$name>.+?)" + escape(e.trail)
                    }
                }
            }
            val last = i == elements.lastIndex
            if (e is Slot && e.optional) {
                out.append("(?:").append(piece).append(if (last) ")?" else " )?")
            } else {
                out.append(piece)
                if (!last) out.append(' ')
            }
        }
        return out.toString()
    }

    fun toTemplate(
        id: String,
        account: String,
        kind: TransactionKind = guessedKind,
        direction: Direction = guessedDirection,
        roles: Map<Int, String?> = guessedRoles,
        senderIds: List<String> = listOf(sender),
    ): ParserTemplate {
        require(roles.values.contains("amount")) { "Pick which number is the amount before saving" }
        val dateSlot = slots.firstOrNull { roles[it.index] == "date" }
        return ParserTemplate(
            id = id,
            account = account,
            senderIds = senderIds,
            kind = kind,
            direction = direction,
            pattern = pattern(roles),
            dateFormat = dateSlot?.dateShape?.format,
            origin = "user",
        )
    }

    /** Sample messages the template fails to parse. Save only when this is empty. */
    fun failures(template: ParserTemplate): List<String> {
        val parser = SmsParser(listOf(template))
        return samples.filter { parser.parse(template.senderIds.first(), it) !is ParseResult.Parsed }
    }

    /** Plain-text preview for the review screen: one line per slot with its guess and example values. */
    fun describe(): String = buildString {
        appendLine("Format from $sender, ${samples.size} message(s). Looks like $guessedKind ($guessedDirection).")
        for (s in slots) {
            val role = s.guessedRole ?: "(unassigned)"
            appendLine("  slot ${s.index} ${s.type.name.lowercase()} -> $role   e.g. ${s.samples.distinct().take(3).joinToString(" | ")}")
        }
    }

    private fun defaultName(s: Slot) = when (s.type) {
        SlotType.NUM -> "n${s.index}"
        SlotType.DATE -> "d${s.index}"
        SlotType.TEXT -> "t${s.index}"
    }

    private companion object {
        private val SPECIAL = setOf('\\', '.', '^', '$', '*', '+', '?', '(', ')', '[', ']', '{', '}', '|')
        fun escape(s: String) = buildString { s.forEach { c -> if (c in SPECIAL) append('\\'); append(c) } }
    }
}

object TemplateSuggester {

    private val STOP_WORDS = setOf(
        "on", "at", "for", "via", "and", "charge", "fee", "bal", "balance", "with", "has", "have", "is", "was", "new",
        "dial", "call", "ref", "tid", "id", "trans", "transaction", "transactions", "date", "time", "code", "app", "use", "visit",
        "wallet", "account", "ac", "card",
    )

    fun suggest(sender: String, messages: List<String>): DraftTemplate {
        require(messages.isNotEmpty())
        val seqs = messages.map(Tokenizer::tokenize)
        val elements = align(seqs)
        absorbVariableText(elements)
        truncateAfterLastValue(elements)
        val numbered = renumber(elements)
        val withRoles = guessRoles(numbered)
        val (kind, direction) = guessKind(withRoles)
        return DraftTemplate(sender, withRoles, messages, kind, direction)
    }

    /**
     * Keeps the chunks every message shares (longest common subsequence, one message at a time).
     * What sits between shared chunks differs somewhere, so it becomes a text slot.
     */
    private fun align(seqs: List<List<Tokenizer.Chunk>>): MutableList<Element> {
        val keys = seqs.map { s -> s.map { it.key } }
        var anchors: List<IntArray> = keys[0].indices.map { intArrayOf(it) }
        for (j in 1 until seqs.size) {
            val anchorKeys = anchors.map { keys[0][it[0]] }
            anchors = lcs(anchorKeys, keys[j]).map { (a, b) -> anchors[a] + b }
        }

        val out = mutableListOf<Element>()
        val prev = IntArray(seqs.size) { -1 }
        val end = IntArray(seqs.size) { seqs[it].size }
        for (anchor in anchors + listOf(end)) {
            val gaps = seqs.indices.map { m ->
                seqs[m].subList(prev[m] + 1, anchor[m]).joinToString(" ") { it.original }
            }
            if (gaps.any { it.isNotEmpty() }) {
                out += Slot(-1, SlotType.TEXT, gaps, optional = gaps.any { it.isEmpty() })
            }
            if (anchor !== end) {
                val first = seqs[0][anchor[0]]
                out += when (first.kind) {
                    Tokenizer.Kind.LITERAL -> Literal(first.core)
                    Tokenizer.Kind.NUM -> Slot(-1, SlotType.NUM, seqs.indices.map { seqs[it][anchor[it]].core }, first.prefix, first.trail)
                    Tokenizer.Kind.DATE -> Slot(-1, SlotType.DATE, seqs.indices.map { seqs[it][anchor[it]].core }, first.prefix, first.trail, first.date)
                }
            }
            anchor.copyInto(prev)
        }
        return out
    }

    /**
     * With one sample (or several that happen to agree) a name or product code looks like fixed
     * text. Turn the likely-variable parts into slots: codes such as 1GB_1Day, and the words
     * after "to" or "from" up to the next connecting word.
     */
    private fun absorbVariableText(elements: MutableList<Element>) {
        var i = 0
        while (i < elements.size) {
            val e = elements[i]
            val prevWord = (elements.getOrNull(i - 1) as? Literal)?.let { words(it.text).lastOrNull() }
            if (e is Literal && isCodeLike(e.text)) {
                elements[i] = textSlot(listOf(e.text))
            } else if (e is Literal && prevWord in setOf("to", "from")) {
                var j = i
                val wordsList = mutableListOf<String>()
                var trailingPunct: String? = null
                while (j < elements.size) {
                    val lit = elements[j] as? Literal ?: break
                    val rawText = lit.text
                    val w = words(rawText).firstOrNull() ?: ""
                    if (w in STOP_WORDS || w.isEmpty()) break

                    val punctMatch = Regex("""[.,:;!]+$""").find(rawText)
                    val cleanText = if (punctMatch != null) rawText.substring(0, punctMatch.range.first) else rawText

                    if (cleanText.isNotEmpty()) {
                        wordsList += cleanText
                    }

                    if (punctMatch != null) {
                        trailingPunct = punctMatch.value
                        j++
                        break
                    }
                    j++
                }
                if (wordsList.isNotEmpty()) {
                    val consumedCount = j - i
                    repeat(consumedCount) { elements.removeAt(i) }
                    elements.add(i, Slot(-1, SlotType.TEXT, listOf(wordsList.joinToString(" ")), trail = trailingPunct ?: ""))
                }
            }
            i++
        }
    }

    private fun textSlot(value: List<String>) = Slot(-1, SlotType.TEXT, value)

    /** Everything after the last number or date, up to the end of that sentence, is advertising. */
    private fun truncateAfterLastValue(elements: MutableList<Element>) {
        val last = elements.indexOfLast { it is Slot && it.type != SlotType.TEXT }
        if (last < 0) return
        val lastSlot = elements[last] as Slot
        var keepUntil = last
        if (!lastSlot.trail.endsWith(".")) {
            var k = last + 1
            while (k < elements.size) {
                keepUntil = k
                val endsSentence = when (val e = elements[k]) {
                    is Literal -> e.text.endsWith(".") || e.text.endsWith("!")
                    is Slot -> e.trail.endsWith(".") || e.samples.any { it.endsWith(".") || it.endsWith("!") }
                }
                if (endsSentence) break
                k++
            }
        }
        while (elements.size > keepUntil + 1) elements.removeAt(elements.lastIndex)
    }

    private fun renumber(elements: List<Element>): List<Element> {
        var n = 0
        return elements.map { if (it is Slot) it.copy(index = ++n) else it }
    }

    private fun guessRoles(elements: List<Element>): List<Element> {
        val used = mutableSetOf<String>()
        val roles = mutableMapOf<Int, String>()
        fun claim(idx: Int, role: String) {
            if (idx !in roles && used.add(role)) roles[idx] = role
        }

        val slots = elements.filterIsInstance<Slot>()

        // Pass 1: Clear context markers like 'to', 'wallet', 'ref', 'reference', 'tid', 'id', 'fee', 'balance', 'date'
        for (s in slots) {
            val ctx = contextWords(elements, s)
            val prefix = s.prefix
            when (s.type) {
                SlotType.DATE -> claim(s.index, "date")
                SlotType.TEXT -> if (ctx.any { it in setOf("to", "agent", "merchant", "merch") }) claim(s.index, "counterparty")
                SlotType.NUM -> when {
                    ctx.any { it in setOf("balance", "bal", "current") } -> claim(s.index, "balance")
                    ctx.any { it in setOf("fee", "charge") } -> claim(s.index, "fee")
                    "tax" in ctx -> claim(s.index, "tax")
                    ctx.any { it in setOf("agent", "agentid") } -> claim(s.index, "agentId")
                    ctx.any { it in setOf("merchant", "merch") } -> claim(s.index, "counterpartyRef")
                    ctx.any { it in setOf("id", "tid", "trans", "txn", "ref", "reference", "no", "num", "number") } || '#' in prefix || prefix.uppercase().startsWith("T") -> claim(s.index, "tid")
                    ctx.any { it in setOf("to", "wallet", "recipient", "payee") } -> claim(s.index, "counterpartyRef")
                }
            }
        }

        // Pass 2: Fallback for 'from', phone/account numbers, amounts, item
        for (s in slots) {
            if (s.index in roles) continue
            val ctx = contextWords(elements, s)
            val prefix = s.prefix
            when (s.type) {
                SlotType.TEXT -> if (ctx.any { it in setOf("from") }) claim(s.index, "counterparty")
                SlotType.NUM -> when {
                    s.samples.all {
                        val clean = it.filter(Char::isDigit)
                        clean.startsWith("256") || (clean.startsWith("07") && clean.length == 10) || clean.length in 9..12
                    } || '+' in prefix ->
                        claim(s.index, "counterpartyRef")
                }
                SlotType.DATE -> {}
            }
        }

        val amountHints = setOf("ugx", "usd", "kes", "charged", "of", "received", "sent", "transferred", "withdrawn", "paid", "deposit")
        val unclaimedNums = slots.filter { it.type == SlotType.NUM && it.index !in roles }
        val amount = unclaimedNums.firstOrNull { s ->
            contextWords(elements, s).any { it in amountHints } || nextWord(elements, s) in setOf("shs", "sh", "ugx")
        } ?: unclaimedNums.firstOrNull()
        amount?.let { claim(it.index, "amount") }

        slots.firstOrNull { it.type == SlotType.TEXT && it.index !in roles }?.let { claim(it.index, "item") }

        return elements.map { if (it is Slot) it.copy(guessedRole = roles[it.index]) else it }
    }

    private fun guessKind(elements: List<Element>): Pair<TransactionKind, Direction> {
        val words = elements.filterIsInstance<Literal>().flatMap { words(it.text) }.toSet()
        val slots = elements.filterIsInstance<Slot>()
        val slotWords = slots.flatMap { s -> s.samples.flatMap { words(it) } }.toSet()
        val allWords = words + slotWords
        return when {
            "nssf" in allWords -> {
                if ("withdrawn" in allWords || "payout" in allWords) TransactionKind.NSSF_WITHDRAWAL to Direction.DEBIT
                else TransactionKind.NSSF_DEPOSIT to Direction.CREDIT
            }
            "global" in allWords || "globalpay" in allWords -> TransactionKind.CARD_TOPUP to Direction.DEBIT
            "subscribed" in allWords -> TransactionKind.BUNDLE_PURCHASE to Direction.DEBIT
            "withdrawn" in allWords -> TransactionKind.CASH_WITHDRAWAL to Direction.DEBIT
            "received" in allWords || "credited" in allWords -> TransactionKind.P2P_RECEIVE to Direction.CREDIT
            "deposit" in allWords -> TransactionKind.WALLET_DEPOSIT to Direction.CREDIT
            "loaded" in allWords -> TransactionKind.CARD_TOPUP to Direction.CREDIT
            "debited" in allWords -> TransactionKind.BANK_DEBIT to Direction.DEBIT
            "paid" in allWords -> TransactionKind.MERCHANT_PAYMENT to Direction.DEBIT
            "sent" in allWords || "transferred" in allWords || "transfer" in allWords -> TransactionKind.P2P_SEND to Direction.DEBIT
            else -> TransactionKind.UNCLASSIFIED to Direction.DEBIT
        }
    }

    /** Up to four fixed words right before the slot, stopping at previous slots. */
    private fun contextWords(elements: List<Element>, slot: Slot): List<String> {
        val i = elements.indexOfFirst { (it as? Slot)?.index == slot.index }
        val words = mutableListOf<String>()
        words += words(slot.prefix)
        
        var k = i - 1
        while (k >= 0 && words.size < 4) {
            val e = elements[k]
            if (e is Slot) break
            if (e is Literal) {
                val w = words(e.text)
                if (w.isNotEmpty()) words.addAll(0, w)
            }
            k--
        }
        return words.takeLast(4)
    }

    private fun nextWord(elements: List<Element>, slot: Slot): String? =
        (elements.getOrNull(elements.indexOfFirst { (it as? Slot)?.index == slot.index } + 1) as? Literal)?.let { words(it.text).firstOrNull() }

    private fun words(s: String): List<String> = 
        s.split(Regex("""[^a-zA-Z]+""")).map { it.lowercase() }.filter { it.isNotEmpty() }

    private fun isCodeLike(s: String) = '_' in s || (s.any(Char::isDigit) && s.any(Char::isLetter))

    private fun lcs(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        val out = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> { out += i to j; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return out
    }
}

/**
 * Bundled templates plus the ones you create on the phone. User templates are tried first and
 * replace a bundled template with the same id, so a fix for a changed format wins immediately.
 */
class TemplateRegistry(
    private val bundled: List<ParserTemplate>,
    val user: List<ParserTemplate> = emptyList(),
) {
    val all: List<ParserTemplate> get() = user + bundled.filter { b -> user.none { it.id == b.id } }

    /**
     * Adds or replaces a user template. Replacing an id (user or bundled) bumps the version past
     * the old one, so the [Reparser] knows which stored rows came from the outdated template.
     * Run [TemplateGuard.check] first.
     */
    fun withUserTemplate(template: ParserTemplate): TemplateRegistry {
        val previous = all.firstOrNull { it.id == template.id }
        val version = if (previous != null && template.version <= previous.version) previous.version + 1 else template.version
        return TemplateRegistry(bundled, user.filterNot { it.id == template.id } + template.copy(origin = "user", version = version))
    }

    /**
     * Trusts [sender] for one template, after you confirm on the review screen that a message
     * flagged [ParseResult.Reason.UNVERIFIED_SENDER] really came from your provider. The
     * template's sender list grows by one; its pattern and the rows it produced are unchanged.
     * Personal phone numbers are refused, because providers never send from one.
     */
    fun withSenderAdded(templateId: String, sender: String): TemplateRegistry {
        require(!SenderCheck.looksLikePhoneNumber(sender)) {
            "$sender is a phone number. Mobile money and bank messages never come from one, so it can't be trusted."
        }
        val template = all.firstOrNull { it.id == templateId } ?: error("No template $templateId")
        if (template.senderIds.any { it.equals(sender, ignoreCase = true) }) return this
        val updated = template.copy(senderIds = template.senderIds + sender, origin = "user")
        // Keep the version: only who may send changed, not what the template extracts.
        return TemplateRegistry(bundled, user.filterNot { it.id == templateId } + updated)
    }

    fun version(templateId: String): Int? = all.firstOrNull { it.id == templateId }?.version

    fun parser(): SmsParser = SmsParser(all)

    /** Store this string on the phone (a Room row or a file) and pass it back in on start-up. */
    fun userTemplatesJson(): String = SmsParser.templatesToJson(user)

    companion object {
        @JvmStatic
        @JvmOverloads
        fun load(userTemplatesJson: String? = null): TemplateRegistry =
            TemplateRegistry(SmsParser.bundledTemplates(), userTemplatesJson?.let(SmsParser::templatesFromJson).orEmpty())
    }
}
