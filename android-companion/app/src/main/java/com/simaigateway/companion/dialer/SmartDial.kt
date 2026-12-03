package com.simaigateway.companion.dialer

/**
 * Smart dial: match the digits typed on the keypad against contact names (T9) and numbers,
 * then rank the matches so the most useful contact comes first.
 *
 * Matching (best first):
 *  1. the whole name starts with the digits         (7272 -> "Papa ...")
 *  2. any word in the name starts with the digits   (72 -> "Dr Papa")
 *  3. the number starts with the digits (ignoring country code / leading 0)
 *  4. the first letters of the words start with the digits (initials: "Papa Hasan" -> 74)
 *  5. the name contains the digits anywhere
 *  6. the number contains the digits anywhere
 * People you call often get a boost, so they outrank rare contacts at the same match level.
 */
object SmartDial {

    data class Match(val contact: ContactItem, val score: Int, val kind: String)

    private fun letterToDigit(c: Char): Char? = when (c.lowercaseChar()) {
        in 'a'..'c' -> '2'; in 'd'..'f' -> '3'; in 'g'..'i' -> '4'; in 'j'..'l' -> '5'
        in 'm'..'o' -> '6'; in 'p'..'s' -> '7'; in 't'..'v' -> '8'; in 'w'..'z' -> '9'
        in '0'..'9' -> c
        else -> null
    }

    /** One entry per word: the word's letters as T9 digits. Symbols and emoji are ignored. */
    private val MARKS = Regex("\\p{M}+")

    /** "José" -> "Jose": strip accents so they type like plain letters. */
    private fun plain(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(MARKS, "")

    private fun words(name: String): List<String> =
        plain(name).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            .map { w -> w.mapNotNull { letterToDigit(it) }.joinToString("") }
            .filter { it.isNotEmpty() }

    private fun digits(s: String) = s.filter { it.isDigit() }

    /**
     * Where the typed digits match inside [name], for highlighting: the first run of letters, starting at a
     * word boundary, whose keypad digits equal [typed]. Null when the match isn't a plain run (e.g. initials).
     */
    fun matchRange(name: String, typed: String): IntRange? {
        val q = typed.filter { it.isDigit() }
        if (q.isEmpty()) return null
        for (i in name.indices) {
            if (i > 0 && name[i - 1].isLetterOrDigit()) continue // word starts only
            var j = 0; var k = i
            while (j < q.length && k < name.length) {
                val base = java.text.Normalizer.normalize(name[k].toString(), java.text.Normalizer.Form.NFD).firstOrNull() ?: break
                val d = letterToDigit(base) ?: break
                if (d != q[j]) break
                j++; k++
            }
            if (j == q.length) return i until k
        }
        return null
    }

    /** The last 10 digits identify a number regardless of +91 / 0 prefixes. */
    fun key(number: String): String = digits(number).takeLast(10)

    fun callCounts(log: List<LogItem>): Map<String, Int> =
        log.groupingBy { key(it.number) }.eachCount()

    /** A contact with everything the matcher needs already computed, so ranking does no string building. */
    class Prepared(val contact: ContactItem) {
        val words: List<String> = words(contact.name)
        val nameAll: String = words.joinToString("")
        val initials: String = words.joinToString("") { it.take(1) }
        val num: String = digits(contact.number)
        val national: String = num.takeLast(10)
        val key: String = national
        val lowerName: String = contact.name.lowercase()
    }

    fun prepare(contacts: List<ContactItem>): List<Prepared> = contacts.map { Prepared(it) }

    fun rank(contacts: List<ContactItem>, typed: String, callCounts: Map<String, Int>, limit: Int = 8): List<Match> =
        rankPrepared(prepare(contacts), typed, callCounts, limit)

    fun rankPrepared(prepared: List<Prepared>, typed: String, callCounts: Map<String, Int>, limit: Int = 8): List<Match> {
        val q = digits(typed)
        if (q.length < 2) return emptyList()
        val out = ArrayList<Match>()
        for (p in prepared) {
            val w = p.words
            // first letters of the earlier words, then the rest of the name: "Raiyan Hasan" -> 7 + 42726
            val initialPlusName = w.size > 1 && (1 until w.size).any { j ->
                var s = ""
                for (a in 0 until j) s += w[a].take(1)
                for (a in j until w.size) s += w[a]
                s.startsWith(q)
            }

            val (score, kind) = when {
                p.nameAll.startsWith(q) -> 100 to "name"
                w.any { it.startsWith(q) } -> 90 to "word"
                p.national.startsWith(q) || p.num.startsWith(q) -> 85 to "number"
                initialPlusName -> 80 to "initial+name"
                p.initials.startsWith(q) -> 75 to "initials"
                p.nameAll.contains(q) -> 55 to "name"
                p.num.contains(q) -> 45 to "number"
                else -> continue
            }
            val boost = minOf(callCounts[p.key] ?: 0, 20)
            out.add(Match(p.contact, score + boost, kind))
        }
        return out.sortedWith(compareByDescending<Match> { it.score }.thenBy { it.contact.name.lowercase() })
            .distinctBy { key(it.contact.number) }
            .take(limit)
    }
}
