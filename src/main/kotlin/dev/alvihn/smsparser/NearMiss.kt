package dev.alvihn.smsparser

/*
 * Format drift: when a provider rewords a message you already have a template for.
 *
 * MTN renaming "New balance:" or dropping the fee line makes the old template stop matching, and
 * the message lands in the review inbox as if it were a brand-new format. Drafting a second
 * template from it would leave the old one stale and split one format in two. Instead,
 * NearMissFinder compares the message with every stored template sample and, when one is close,
 * says which template it probably is and which words changed. The review screen can then offer
 * "MTN changed this message, update mtn.receive" and redraft that template from its old samples
 * plus the new message, saved under the same id so the version bumps and the backlog re-parses.
 */

data class NearMiss(
    val templateId: String,
    /** 0 to 1: share of the message's opening wording that matches the closest sample. */
    val similarity: Double,
    val closestSample: TemplateSample,
    /** Words in the stored sample that the new message no longer has. */
    val removedWords: List<String>,
    /** Words in the new message that the stored sample doesn't have. */
    val addedWords: List<String>,
) {
    fun describe(): String = buildString {
        append("Looks like a changed version of $templateId (${(similarity * 100).toInt()}% the same).")
        if (removedWords.isNotEmpty()) append(" No longer says: ${removedWords.joinToString(" ")}.")
        if (addedWords.isNotEmpty()) append(" Now also says: ${addedWords.joinToString(" ")}.")
    }
}

class NearMissFinder(
    private val samples: List<TemplateSample>,
    private val threshold: Double = DEFAULT_THRESHOLD,
) {
    /**
     * The template [body] most likely used to match, or null when nothing is close enough.
     * Samples from the same sender are preferred; other senders are only searched when the
     * sender has no samples at all (a new sender ID for a known format).
     */
    fun closest(sender: String, body: String): NearMiss? {
        val sameSender = samples.filter { it.sender.equals(sender, ignoreCase = true) }
        val pool = sameSender.ifEmpty { samples }
        val message = shape(body)
        if (message.isEmpty()) return null

        return pool
            .map { sample -> sample to compare(shape(sample.body), message) }
            .filter { (_, c) -> c.similarity >= threshold }
            .maxByOrNull { (_, c) -> c.similarity }
            ?.let { (sample, c) -> NearMiss(sample.templateId, c.similarity, sample, c.removed, c.added) }
    }

    /**
     * A draft built from the template's stored samples plus the new message, so it fits the old
     * wording and the new. Pick roles as usual, then save it with `toTemplate(nearMiss.templateId, ...)`:
     * the same id replaces the old template and bumps its version.
     */
    fun redraft(nearMiss: NearMiss, sender: String, newMessages: List<String>): DraftTemplate {
        val old = samples.filter { it.templateId == nearMiss.templateId }.map { it.body }
        return TemplateSuggester.suggest(sender, old + newMessages)
    }

    private data class Comparison(val similarity: Double, val removed: List<String>, val added: List<String>)

    private data class Token(val key: String, val word: String?)

    /** The opening of the message as comparable tokens. Numbers and dates compare by shape, words by text. */
    private fun shape(body: String): List<Token> =
        Tokenizer.tokenize(body).take(MAX_TOKENS).map { c ->
            when (c.kind) {
                Tokenizer.Kind.LITERAL -> {
                    val w = c.core.lowercase().trimEnd('.', ',', ':', ';', '!')
                    Token("L:$w", w.takeIf { it.isNotEmpty() })
                }
                else -> Token(c.key.lowercase(), null)
            }
        }

    private fun compare(sample: List<Token>, message: List<Token>): Comparison {
        val pairs = lcs(sample.map { it.key }, message.map { it.key })
        val keptInSample = pairs.map { it.first }.toSet()
        val keptInMessage = pairs.map { it.second }.toSet()
        return Comparison(
            similarity = 2.0 * pairs.size / (sample.size + message.size),
            removed = sample.indices.filter { it !in keptInSample }.mapNotNull { sample[it].word },
            added = message.indices.filter { it !in keptInMessage }.mapNotNull { message[it].word },
        )
    }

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

    companion object {
        /** Below this, the message is treated as a genuinely new format. */
        const val DEFAULT_THRESHOLD = 0.6

        /** Adverts at the end change freely, so only the opening is compared. */
        private const val MAX_TOKENS = 24

        fun bundled(): NearMissFinder = NearMissFinder(TemplateGuard.bundledSamples())
    }
}
