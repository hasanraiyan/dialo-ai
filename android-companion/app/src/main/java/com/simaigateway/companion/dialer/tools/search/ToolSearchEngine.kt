package com.simaigateway.companion.dialer.tools.search

import com.simaigateway.companion.dialer.tools.ToolDefinition
import kotlin.math.ln
import kotlin.math.max

/**
 * Representation of any tool item that can be indexed and searched deterministically.
 */
interface SearchableTool {
    val qualifiedId: String
    val name: String
    val groupId: String
    val description: String
    val aliases: List<String>
    val keywords: List<String>
}

/**
 * Lightweight, in-memory searchable item.
 */
data class SearchToolItem(
    override val qualifiedId: String,
    override val name: String,
    override val groupId: String,
    override val description: String,
    override val aliases: List<String> = emptyList(),
    override val keywords: List<String> = emptyList(),
    val payload: Any? = null
) : SearchableTool

/**
 * Adapter converting a [ToolDefinition] to [SearchableTool].
 */
fun ToolDefinition.asSearchable(): SearchableTool = object : SearchableTool {
    override val qualifiedId: String get() = this@asSearchable.qualifiedId
    override val name: String get() = this@asSearchable.name
    override val groupId: String get() = this@asSearchable.groupId
    override val description: String get() = this@asSearchable.description
    override val aliases: List<String> get() = this@asSearchable.aliases
    override val keywords: List<String> get() = this@asSearchable.keywords
}

/**
 * Search result containing the matched tool, deterministic score, and matched reasons.
 */
data class ToolSearchResult<T>(
    val tool: T,
    val score: Double,
    val matchReasons: List<String> = emptyList()
)

/**
 * Common Hinglish and English dictionary for colloquial intents, synonyms, and translations.
 * Deterministic mapping without requiring cloud models or embeddings.
 */
object HinglishDictionary {

    val PHRASE_INTENTS: Map<String, List<String>> = mapOf(
        "phone lagao" to listOf("prepare_ai_call"),
        "call lagao" to listOf("prepare_ai_call"),
        "call karo" to listOf("prepare_ai_call"),
        "phone milao" to listOf("prepare_ai_call"),
        "dial karo" to listOf("prepare_ai_call"),
        "phone ghumao" to listOf("prepare_ai_call"),
        "baat karao" to listOf("prepare_ai_call"),
        "kisne call kiya" to listOf("recent_calls", "call_log", "missed_calls", "calls"),
        "call log dekho" to listOf("recent_calls", "call_log", "calls"),
        "missed call" to listOf("recent_calls", "missed"),
        "pichli call" to listOf("recent_calls", "history"),
        "contact dhoondo" to listOf("search_contacts", "contacts", "phonebook"),
        "number dhoondo" to listOf("search_contacts", "contacts", "phonebook"),
        "naam khojo" to listOf("search_contacts", "contacts"),
        "sampark dhoondo" to listOf("search_contacts", "contacts"),
        "sms bhejo" to listOf("send_sms", "sms", "message", "text"),
        "msg bhejo" to listOf("send_sms", "sms", "message"),
        "message bhejo" to listOf("send_sms", "sms", "message"),
        "sandesh bhejo" to listOf("send_sms", "sms", "message"),
        "text karo" to listOf("send_sms", "sms", "message"),
        "file padho" to listOf("read_file", "file", "read", "view"),
        "file dekho" to listOf("read_file", "file", "view", "ls"),
        "file kholo" to listOf("read_file", "file", "open"),
        "file likho" to listOf("write_file", "file", "write", "create"),
        "file banao" to listOf("write_file", "file", "create", "write"),
        "file badlo" to listOf("edit_file", "file", "edit", "modify"),
        "edit karo" to listOf("edit_file", "file", "edit"),
        "file hatao" to listOf("delete_file", "file", "delete", "remove"),
        "file mitao" to listOf("delete_file", "file", "delete"),
        "folder dekho" to listOf("ls", "glob", "directory", "list_files"),
        "directory dekho" to listOf("ls", "glob", "directory"),
        "files dikhao" to listOf("ls", "glob", "file"),
        "file me dhoondo" to listOf("grep", "file", "search"),
        "grep karo" to listOf("grep", "search", "file"),
        "net pe dhoondo" to listOf("web_search", "internet", "search", "web"),
        "internet pe dekho" to listOf("web_search", "internet", "web"),
        "google karo" to listOf("web_search", "search", "internet"),
        "web search karo" to listOf("web_search", "search", "internet"),
        "website kholo" to listOf("fetch_web_page", "web", "fetch", "url"),
        "web page padho" to listOf("fetch_web_page", "web", "read"),
        "mausam kaisa hai" to listOf("weather", "get_current_weather", "temperature", "forecast"),
        "weather batao" to listOf("weather", "get_current_weather", "temperature"),
        "mausam batao" to listOf("weather", "get_current_weather", "temperature"),
        "barish hogi kya" to listOf("weather", "get_current_weather", "rain"),
        "tapman kitna hai" to listOf("weather", "get_current_weather", "temperature"),
        "rule banao" to listOf("propose_rule", "rule", "automation"),
        "rule lagao" to listOf("propose_rule", "rule", "automation"),
        "setting badlo" to listOf("automation", "settings", "rule"),
        "automation on karo" to listOf("propose_automation", "automation"),
        "automation band karo" to listOf("propose_automation", "automation"),
        "yaad rakho" to listOf("personal_memory", "memory", "remember", "save"),
        "memory me save karo" to listOf("personal_memory", "memory", "store"),
        "kya yaad hai" to listOf("personal_memory", "memory", "recall"),
        "sakura smile" to listOf("sakura", "expression", "smile", "avatar"),
        "hans do" to listOf("sakura", "smile", "expression"),
        "khush ho jao" to listOf("sakura", "expression", "happy"),
        "muskurao" to listOf("sakura", "smile", "expression")
    )

    val TOKEN_EQUIVALENTS: Map<String, List<String>> = mapOf(
        "lagao" to listOf("call", "dial", "apply", "set"),
        "karo" to listOf("do", "run", "execute"),
        "milao" to listOf("dial", "call"),
        "ghumao" to listOf("dial", "call"),
        "padho" to listOf("read", "view", "cat", "open"),
        "dekho" to listOf("view", "list", "show", "read", "check"),
        "dikhao" to listOf("show", "list", "view", "display"),
        "kholo" to listOf("open", "read", "view"),
        "likho" to listOf("write", "create", "save"),
        "banao" to listOf("create", "write", "make"),
        "badlo" to listOf("edit", "modify", "update"),
        "hatao" to listOf("delete", "remove"),
        "mitao" to listOf("delete", "remove", "erase"),
        "dhoondo" to listOf("search", "find", "grep", "lookup"),
        "khojo" to listOf("search", "find", "lookup"),
        "nikalo" to listOf("find", "extract", "get"),
        "bhejo" to listOf("send", "sms", "message", "dispatch"),
        "batao" to listOf("get", "show", "tell", "describe"),
        "mausam" to listOf("weather", "forecast", "climate"),
        "barish" to listOf("rain", "weather"),
        "tapman" to listOf("temperature", "weather"),
        "sandesh" to listOf("sms", "message", "text"),
        "sampark" to listOf("contact", "contacts", "phonebook"),
        "pustak" to listOf("book", "contacts", "list"),
        "suchi" to listOf("list", "catalog"),
        "pichli" to listOf("previous", "recent", "history"),
        "aakhri" to listOf("last", "recent"),
        "yaad" to listOf("memory", "remember", "recall"),
        "chehra" to listOf("avatar", "face", "expression"),
        "hanso" to listOf("smile", "laugh", "happy"),
        "muskurao" to listOf("smile", "expression")
    )

    val STOPWORDS: Set<String> = setOf(
        "a", "an", "the", "and", "or", "of", "in", "on", "at", "to", "for", "with", "by", "from", "is", "it",
        "ka", "ki", "ke", "ko", "se", "me", "mein", "pe", "par", "hai", "hain", "kya", "bhi", "tha", "thi", "the",
        "please", "kripya", "zara", "mujhe", "mera", "meri", "mere", "apna", "apne"
    )
}

/**
 * Deterministic search index supporting exact name matching, qualified ID matching,
 * group matching, alias matching, keyword matching, Hinglish normalization, and BM25 ranking.
 */
class ToolSearchIndex<T : SearchableTool>(
    tools: Collection<T>
) {
    private val toolList: List<T> = tools.toList()
    private val docCount: Int = toolList.size

    // Inverted index for terms -> list of (docIndex, termFrequency)
    private val invertedIndex = HashMap<String, MutableMap<Int, Double>>()
    private val docLengths = DoubleArray(docCount)
    private val avgDocLength: Double

    // Pre-computed normalized metadata per document
    private class DocMetadata(
        val exactNameLower: String,
        val normalizedName: String,
        val exactQualifiedIdLower: String,
        val qualifiedIdSuffixLower: String,
        val groupIdLower: String,
        val aliasesLower: List<String>,
        val keywordsLower: Set<String>,
        val allSearchableText: String
    )

    private val docMetadataList: List<DocMetadata>

    init {
        var totalLength = 0.0
        val metaList = ArrayList<DocMetadata>(docCount)

        for (idx in toolList.indices) {
            val tool = toolList[idx]
            val exactNameLower = tool.name.trim().lowercase()
            val normalizedName = normalizeText(tool.name)
            val exactQualifiedIdLower = tool.qualifiedId.trim().lowercase()
            val qualifiedIdSuffix = tool.qualifiedId.substringAfterLast('.').lowercase()
            val groupIdLower = tool.groupId.trim().lowercase()
            val aliasesLower = tool.aliases.map { it.trim().lowercase() }
            val keywordsLower = tool.keywords.map { normalizeToken(it) }.filter { it.isNotBlank() }.toSet()

            val allText = buildString {
                append(tool.name).append(" ")
                append(tool.qualifiedId).append(" ")
                append(tool.groupId).append(" ")
                tool.aliases.forEach { append(it).append(" ") }
                tool.keywords.forEach { append(it).append(" ") }
                append(tool.description)
            }

            metaList.add(
                DocMetadata(
                    exactNameLower = exactNameLower,
                    normalizedName = normalizedName,
                    exactQualifiedIdLower = exactQualifiedIdLower,
                    qualifiedIdSuffixLower = qualifiedIdSuffix,
                    groupIdLower = groupIdLower,
                    aliasesLower = aliasesLower,
                    keywordsLower = keywordsLower,
                    allSearchableText = allText
                )
            )

            // Index weighted tokens for BM25
            val tokenFreqs = HashMap<String, Double>()

            fun addTokens(text: String, weight: Double) {
                tokenize(text).forEach { token ->
                    if (token !in HinglishDictionary.STOPWORDS && token.length > 1) {
                        tokenFreqs[token] = (tokenFreqs[token] ?: 0.0) + weight
                    }
                }
            }

            addTokens(tool.name, 4.0)
            addTokens(tool.qualifiedId.replace('.', ' '), 3.0)
            tool.aliases.forEach { addTokens(it, 3.5) }
            tool.keywords.forEach { addTokens(it, 2.5) }
            addTokens(tool.groupId, 2.0)
            addTokens(tool.description, 1.0)

            var docLen = 0.0
            for ((token, freq) in tokenFreqs) {
                docLen += freq
                invertedIndex.getOrPut(token) { HashMap() }[idx] = freq
            }

            docLengths[idx] = max(docLen, 1.0)
            totalLength += docLengths[idx]
        }

        docMetadataList = metaList
        avgDocLength = if (docCount > 0) totalLength / docCount else 1.0
    }

    /**
     * Search the indexed tools deterministically.
     */
    fun search(query: String, limit: Int = 10): List<ToolSearchResult<T>> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() || docCount == 0) return emptyList()

        val queryLower = trimmedQuery.lowercase()
        val queryNorm = normalizeText(trimmedQuery)
        val queryTokens = tokenize(queryNorm).filter { it !in HinglishDictionary.STOPWORDS }

        // Hinglish phrase expansion
        val matchedPhraseIntents = ArrayList<String>()
        for ((phrase, intents) in HinglishDictionary.PHRASE_INTENTS) {
            if (queryLower.contains(phrase) || queryNorm.contains(normalizeText(phrase))) {
                matchedPhraseIntents.addAll(intents)
            }
        }

        // Hinglish token expansion
        val expandedTokens = LinkedHashSet<String>(queryTokens)
        queryTokens.forEach { token ->
            HinglishDictionary.TOKEN_EQUIVALENTS[token]?.forEach { eq ->
                expandedTokens.add(eq.lowercase())
            }
        }

        val effectiveTokens = expandedTokens.filter { it.length > 1 }

        val scores = DoubleArray(docCount)
        val matchReasons = Array(docCount) { mutableListOf<String>() }

        // 1. Exact Name Matching (+120.0 exact, +100.0 normalized)
        for (i in 0 until docCount) {
            val meta = docMetadataList[i]
            if (queryLower == meta.exactNameLower) {
                scores[i] += 120.0
                matchReasons[i].add("EXACT_NAME")
            } else if (queryNorm == meta.normalizedName) {
                scores[i] += 100.0
                matchReasons[i].add("NORMALIZED_NAME")
            }
        }

        // 2. Qualified ID Matching (+110.0 exact, +95.0 suffix, +60.0 prefix)
        for (i in 0 until docCount) {
            val meta = docMetadataList[i]
            if (queryLower == meta.exactQualifiedIdLower) {
                scores[i] += 110.0
                matchReasons[i].add("EXACT_QUALIFIED_ID")
            } else if (queryLower == meta.qualifiedIdSuffixLower || queryNorm == meta.qualifiedIdSuffixLower) {
                scores[i] += 95.0
                matchReasons[i].add("QUALIFIED_ID_SUFFIX")
            } else if (meta.exactQualifiedIdLower.startsWith(queryLower) && queryLower.length >= 3) {
                scores[i] += 60.0
                matchReasons[i].add("QUALIFIED_ID_PREFIX")
            }
        }

        // 3. Exact & Partial Alias Matching (+90.0 exact, +70.0 phrase containment, +40.0 word overlap)
        for (i in 0 until docCount) {
            val meta = docMetadataList[i]
            for (alias in meta.aliasesLower) {
                val aliasNorm = normalizeText(alias)
                if (queryLower == alias || queryNorm == aliasNorm) {
                    scores[i] += 90.0
                    matchReasons[i].add("EXACT_ALIAS")
                    break
                } else if (queryNorm.contains(aliasNorm) && aliasNorm.length >= 3) {
                    scores[i] += 70.0
                    matchReasons[i].add("ALIAS_CONTAINED")
                    break
                } else if (aliasNorm.contains(queryNorm) && queryNorm.length >= 3) {
                    scores[i] += 65.0
                    matchReasons[i].add("QUERY_IN_ALIAS")
                    break
                } else {
                    val aliasWords = tokenize(aliasNorm).filter { it !in HinglishDictionary.STOPWORDS }
                    if (aliasWords.isNotEmpty()) {
                        val overlap = aliasWords.count { it in queryTokens }
                        if (overlap > 0 && overlap == aliasWords.size) {
                            scores[i] += 50.0
                            matchReasons[i].add("ALIAS_ALL_WORDS_MATCH")
                            break
                        }
                    }
                }
            }
        }

        // 4. Group Matching (+50.0 exact group, +25.0 group token in query)
        for (i in 0 until docCount) {
            val meta = docMetadataList[i]
            if (queryLower == meta.groupIdLower || queryNorm == meta.groupIdLower) {
                scores[i] += 50.0
                matchReasons[i].add("EXACT_GROUP")
            } else if (queryTokens.contains(meta.groupIdLower)) {
                scores[i] += 25.0
                matchReasons[i].add("GROUP_TOKEN")
            }
        }

        // 5. Keyword Matching (+15.0 per matched keyword, capped at +45.0)
        for (i in 0 until docCount) {
            val meta = docMetadataList[i]
            var kwMatches = 0
            for (token in queryTokens) {
                if (token in meta.keywordsLower) {
                    kwMatches++
                }
            }
            if (kwMatches > 0) {
                val boost = (kwMatches * 15.0).coerceAtMost(45.0)
                scores[i] += boost
                matchReasons[i].add("KEYWORD_MATCH($kwMatches)")
            }
        }

        // 6. Hinglish Intent Matching (+80.0 for phrase intent match, +20.0 for token intent match)
        if (matchedPhraseIntents.isNotEmpty()) {
            for (i in 0 until docCount) {
                val meta = docMetadataList[i]
                var phraseHit = false
                for (intent in matchedPhraseIntents) {
                    val intentLower = intent.lowercase()
                    if (meta.exactNameLower == intentLower ||
                        meta.exactNameLower.contains(intentLower) ||
                        meta.exactQualifiedIdLower.contains(intentLower) ||
                        meta.groupIdLower == intentLower ||
                        intentLower in meta.keywordsLower ||
                        meta.aliasesLower.any { it.contains(intentLower) }
                    ) {
                        phraseHit = true
                        break
                    }
                }
                if (phraseHit) {
                    scores[i] += 80.0
                    matchReasons[i].add("HINGLISH_PHRASE_INTENT")
                }
            }
        }

        // Expanded token Hinglish matching
        val extraTokens = effectiveTokens.filter { it !in queryTokens }
        if (extraTokens.isNotEmpty()) {
            for (i in 0 until docCount) {
                val meta = docMetadataList[i]
                var extraHits = 0
                for (et in extraTokens) {
                    if (et in meta.keywordsLower || meta.exactNameLower.contains(et) || meta.groupIdLower == et) {
                        extraHits++
                    }
                }
                if (extraHits > 0) {
                    scores[i] += (extraHits * 15.0).coerceAtMost(30.0)
                    matchReasons[i].add("HINGLISH_TOKEN_EQUIV($extraHits)")
                }
            }
        }

        // 7. BM25 Ranking over all searchable fields
        val k1 = 1.2
        val b = 0.75

        for (token in effectiveTokens) {
            val postings = invertedIndex[token] ?: continue
            val docFreq = postings.size
            if (docFreq == 0) continue

            // Standard BM25 Robertson-Spärck Jones IDF
            val idf = ln(1.0 + (docCount - docFreq + 0.5) / (docFreq + 0.5))

            for ((docIdx, tf) in postings) {
                val docLen = docLengths[docIdx]
                val tfNorm = (tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * (docLen / avgDocLength)))
                val bm25Gain = idf * tfNorm
                scores[docIdx] += bm25Gain
            }
        }

        // Collect, filter, and sort deterministically
        val candidates = ArrayList<ToolSearchResult<T>>()
        for (i in 0 until docCount) {
            val finalScore = scores[i]
            if (finalScore > 0.0) {
                val reasons = matchReasons[i]
                if (reasons.isEmpty()) reasons.add("BM25")
                candidates.add(
                    ToolSearchResult(
                        tool = toolList[i],
                        score = finalScore,
                        matchReasons = reasons
                    )
                )
            }
        }

        // Deterministic sorting: highest score first, tie-break by qualifiedId ascending
        candidates.sortWith(
            Comparator { a, b ->
                val cmp = b.score.compareTo(a.score)
                if (cmp != 0) cmp else a.tool.qualifiedId.compareTo(b.tool.qualifiedId)
            }
        )

        val effectiveLimit = max(1, limit)
        return if (candidates.size > effectiveLimit) candidates.subList(0, effectiveLimit) else candidates
    }

    companion object {
        fun normalizeText(text: String): String =
            text.lowercase()
                .replace('_', ' ')
                .replace('-', ' ')
                .replace('.', ' ')
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        fun normalizeToken(token: String): String =
            token.lowercase()
                .replace(Regex("[^a-z0-9]"), "")
                .trim()

        fun tokenize(text: String): List<String> =
            normalizeText(text).split(' ').filter { it.isNotBlank() }
    }
}

/**
 * High-level deterministic tool search engine.
 */
object ToolSearchEngine {

    /**
     * Search an un-indexed collection of [ToolDefinition]s deterministically.
     */
    fun searchTools(
        query: String,
        tools: Collection<ToolDefinition>,
        limit: Int = 10
    ): List<ToolSearchResult<ToolDefinition>> {
        val adapterList = tools.map { it.asSearchable() to it }
        val index = ToolSearchIndex(adapterList.map { it.first })
        val results = index.search(query, limit)
        val lookup = adapterList.associate { it.first.qualifiedId to it.second }

        return results.mapNotNull { res ->
            lookup[res.tool.qualifiedId]?.let { original ->
                ToolSearchResult(
                    tool = original,
                    score = res.score,
                    matchReasons = res.matchReasons
                )
            }
        }
    }

    /**
     * Search generic [SearchableTool] collection deterministically.
     */
    fun <T : SearchableTool> search(
        query: String,
        tools: Collection<T>,
        limit: Int = 10
    ): List<ToolSearchResult<T>> {
        val index = ToolSearchIndex(tools)
        return index.search(query, limit)
    }

    /**
     * Create an indexed wrapper around [ToolDefinition]s for high-throughput or repetitive searches.
     */
    fun indexTools(tools: Collection<ToolDefinition>): ToolDefinitionIndex {
        return ToolDefinitionIndex(tools)
    }

    /**
     * Create an indexed wrapper around generic [SearchableTool] items.
     */
    fun <T : SearchableTool> createIndex(tools: Collection<T>): ToolSearchIndex<T> {
        return ToolSearchIndex(tools)
    }
}

/**
 * Pre-indexed engine specifically for [ToolDefinition] instances.
 */
class ToolDefinitionIndex(tools: Collection<ToolDefinition>) {
    private val toolLookup: Map<String, ToolDefinition> = tools.associateBy { it.qualifiedId }
    private val underlyingIndex: ToolSearchIndex<SearchableTool> =
        ToolSearchIndex(tools.map { it.asSearchable() })

    fun search(query: String, limit: Int = 10): List<ToolSearchResult<ToolDefinition>> {
        val results = underlyingIndex.search(query, limit)
        return results.mapNotNull { res ->
            toolLookup[res.tool.qualifiedId]?.let { original ->
                ToolSearchResult(
                    tool = original,
                    score = res.score,
                    matchReasons = res.matchReasons
                )
            }
        }
    }
}
