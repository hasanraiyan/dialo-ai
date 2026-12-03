package com.simaigateway.companion.dialer.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * Strict, bounded JSON parser used for gateway argument transport.
 *
 * Providers may deliver `arguments` / `tool_ids` as an already-parsed value or as one JSON string.
 * A string is parsed exactly once. Duplicate keys, trailing text, excess depth/size and wrong root
 * types are rejected; nothing is coerced (a string value that merely looks like JSON stays a string).
 */
object StrictJson {
    const val MAX_CHARS = 64 * 1024
    const val MAX_DEPTH = 8

    class Rejected(message: String) : Exception(message)

    fun parseObject(text: String): JSONObject =
        parse(text) as? JSONObject ?: throw Rejected("Expected a JSON object.")

    fun parseArray(text: String): JSONArray =
        parse(text) as? JSONArray ?: throw Rejected("Expected a JSON array.")

    fun parse(text: String): Any {
        if (text.length > MAX_CHARS) throw Rejected("JSON exceeds $MAX_CHARS characters.")
        val p = Parser(text)
        p.skipWs()
        val v = p.value(0)
        p.skipWs()
        if (!p.done()) throw Rejected("Unexpected text after the JSON value.")
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        fun done() = i >= s.length
        fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun peek(): Char = if (i < s.length) s[i] else throw Rejected("Unexpected end of JSON.")

        fun value(depth: Int): Any {
            if (depth > MAX_DEPTH) throw Rejected("JSON is nested deeper than $MAX_DEPTH levels.")
            return when (peek()) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", JSONObject.NULL)
                else -> num()
            }
        }

        fun lit(word: String, v: Any): Any {
            if (!s.startsWith(word, i)) throw Rejected("Invalid JSON literal.")
            i += word.length
            return v
        }

        fun num(): Any {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(start, i)
            if (t.isEmpty()) throw Rejected("Invalid JSON value.")
            t.toLongOrNull()?.let { return if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
            return t.toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw Rejected("Invalid JSON number.")
        }

        fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw Rejected("Unterminated JSON string.")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw Rejected("Bad escape.")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw Rejected("Bad unicode escape.")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: throw Rejected("Bad unicode escape.")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> throw Rejected("Bad escape.")
                        }
                    }
                    c < ' ' -> throw Rejected("Control character in JSON string.")
                    else -> sb.append(c)
                }
            }
        }

        fun arr(depth: Int): JSONArray {
            i++
            val out = JSONArray()
            skipWs()
            if (peek() == ']') { i++; return out }
            while (true) {
                skipWs()
                out.put(value(depth + 1))
                skipWs()
                when (peek()) {
                    ',' -> i++
                    ']' -> { i++; return out }
                    else -> throw Rejected("Expected ',' or ']'.")
                }
            }
        }

        fun obj(depth: Int): JSONObject {
            i++
            val out = JSONObject()
            skipWs()
            if (peek() == '}') { i++; return out }
            while (true) {
                skipWs()
                if (peek() != '"') throw Rejected("Expected a string key.")
                val key = str()
                if (out.has(key)) throw Rejected("Duplicate key '$key'.")
                skipWs()
                if (peek() != ':') throw Rejected("Expected ':'.")
                i++
                skipWs()
                out.put(key, value(depth + 1))
                skipWs()
                when (peek()) {
                    ',' -> i++
                    '}' -> { i++; return out }
                    else -> throw Rejected("Expected ',' or '}'.")
                }
            }
        }
    }
}
