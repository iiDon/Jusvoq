package app.jusvoq.android

import org.json.JSONObject

/**
 * OpenAI's hosted web search, only for chat sessions on the user's ChatGPT plan.
 * Tool, items and citations: developers.openai.com/api/docs/guides/tools-web-search.
 */
internal object WebSearch {
    /** What a finished search looks like among the output items. It never touches the phone. */
    const val CALL = "web_search_call"

    /**
     * A private session never searches: its rules promise that nothing but the chosen screen is used.
     * [guard] is the second lock, because only private turns have one.
     */
    fun allowed(profile: Profile, access: SessionAccess, guard: ReadOnlyTurn? = null) =
        profile.provider == CHATGPT && profile.webSearch && !access.readOnly && guard == null

    /** Without a location OpenAI assumes the United States. This form says "unknown" and shares nothing. */
    fun tool(): JSONObject = JSONObject().put("type", "web_search").put("search_context_size", "low")
        .put("user_location", JSONObject().put("type", "approximate"))

    /**
     * True when a refused request may work without the tool. OpenAI names the tools, the model or nothing at all.
     * Asking again is safe, because the refusal came instead of an answer.
     */
    fun refused(e: ResponsesError): Boolean = when {
        e.param.startsWith("tools") -> e.status == 400 || e.status == 403
        e.status != 400 -> false
        else -> e.param.isEmpty() || e.param == "model" && e.code != "model_not_found"
    }

    // ---- citations ----

    private const val URL = """(?:https?://|www\.)(?:[^\s()\[\]<>]|\([^\s()]*\))*(?:[^\s()\[\]<>.,،؛;:!?؟"'»*_]|\([^\s()]*\))"""
    private const val LINK = """\[[^\[\]]*\]\(\s*<?(?:https?://|www\.)(?:[^\s()]|\([^\s()]*\))*(?:\s+"[^"\n]*")?\s*\)"""
    private const val RUN = """(?:$LINK|$URL)(?:[ \t]*[,،;؛|]?[ \t]*(?:$LINK|$URL))*"""
    private const val SOURCES = """(?<!\p{L})(?:Sources?|References?|المصادر|المصدر|مصادر|مصدر)[*_ \t]*[:：][*_ \t]*"""

    /** Private-use brackets, 【1†source】 and [1]. None of them means anything when heard. */
    private val markers = Regex("""\uE200[^\uE201\n]*\uE201|【[^】\n]*(?:†|turn\d)[^】\n]*】|(?:cite)?(?:turn\d+[a-z]+\d+)+|[\uE200-\uE202]|\[\^?\d{1,3}\](?!\()""")
    private val heading = Regex("""^[\s#*_-]*$SOURCES$""", RegexOption.IGNORE_CASE)
    private val listed = Regex("""^\s*(?:[-*•]|\d+[.)])?\s*(?:$RUN)[\s.]*$""")
    private val labelled = Regex("""$SOURCES(?:$RUN)\.?""", RegexOption.IGNORE_CASE)
    private val bracketed = Regex("""(?<!\])[(（]\s*(?:$RUN)\s*[)）]""")
    private val run = Regex(RUN)
    private val one = Regex("$LINK|$URL")
    private val domain = Regex("""[\p{L}\p{N}-]+(?:\.[\p{L}\p{N}-]+)+(?:/\S*)?""")

    private fun host(url: String) = url.substringAfter("://").removePrefix("www.").substringBefore('/').substringBefore('?')

    /** The words a link stands for: its label, or the site's name for a bare address. */
    private fun name(link: String): String {
        if (!link.startsWith("[")) return host(link)
        val label = link.substringAfter('[').substringBefore(']').trim()
        return if (label.isEmpty() || one.containsMatchIn(label)) host(link.substringAfter("](").trim(' ', '<')) else label
    }

    /** [raw] without citation markers, links and source lists. Text without any of them comes back unchanged. */
    fun spoken(raw: String): String {
        if (!markers.containsMatchIn(raw) && !one.containsMatchIn(raw)) return raw
        var text = withoutSourceList(raw.replace(markers, ""))
        text = text.replace(labelled, "").replace(bracketed, "")
        val before = text
        text = before.replace(run) { match ->
            val links = one.findAll(match.value).map { it.value }.toList()
            // After a finished sentence a bare address or site name is a source. Inside one it is part of the answer.
            val ended = before.substring(0, match.range.first).trimEnd(' ', '\t').lastOrNull()?.let { it in ".!?؟…" } == true
            links.filterNot { ended && (!it.startsWith("[") || domain.matches(name(it))) }.joinToString(" ", transform = ::name)
        }
        return tidy(text).ifEmpty { tidy(one.findAll(raw).joinToString(" ") { name(it.value) }) }
    }

    /** Drops a "Sources:" heading together with the links listed under it. */
    private fun withoutSourceList(text: String): String {
        var listing = false
        return text.lines().filterNot { line ->
            if (heading.matches(line)) listing = true
            else if (listing && line.isNotBlank() && !listed.matches(line)) listing = false
            listing
        }.joinToString("\n")
    }

    /** Closes the gaps that the removed pieces left behind. */
    private fun tidy(text: String) = text.replace(Regex("""[ \t]{2,}"""), " ")
        .replace(Regex("""[ \t]+([.,،؛;!?؟])(?=\s|$)"""), "$1")
        .replace(Regex("""(?<!\.)([.!?؟])\.(?!\.)"""), "$1")
        .lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
}
