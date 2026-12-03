package com.simaigateway.companion.dialer

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle

private data class CodePalette(
    val keyword: Color,
    val type: Color,
    val function: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val tag: Color,
)

private fun codePalette(colors: DialerColors) = if (colors.isDark) {
    CodePalette(
        keyword = Color(0xFFC678DD),
        type = Color(0xFF56B6C2),
        function = Color(0xFF61AFEF),
        string = Color(0xFF98C379),
        number = Color(0xFFD19A66),
        comment = colors.subtext,
        tag = Color(0xFFE06C75),
    )
} else {
    CodePalette(
        keyword = Color(0xFFAF00DB),
        type = Color(0xFF098658),
        function = Color(0xFF005CC5),
        string = Color(0xFF22863A),
        number = Color(0xFFB05A00),
        comment = colors.subtext,
        tag = Color(0xFFD73A49),
    )
}

private enum class CodeFamily {
    PYTHON, C_CPP, KOTLIN, JAVA, JS_TS, RUST, GO, SHELL, SQL, MARKUP, CSS, DATA, PLAIN
}

private fun resolveFamily(language: String?): CodeFamily {
    val normalized = language?.trim()?.lowercase()?.substringBefore(' ')?.substringBefore('{').orEmpty()
    return when (normalized) {
        "py", "python", "python3" -> CodeFamily.PYTHON
        "c", "h", "cpp", "c++", "cc", "cxx", "hpp", "hh" -> CodeFamily.C_CPP
        "kt", "kts", "kotlin" -> CodeFamily.KOTLIN
        "java" -> CodeFamily.JAVA
        "js", "jsx", "ts", "tsx", "javascript", "typescript", "mjs", "cjs" -> CodeFamily.JS_TS
        "rs", "rust" -> CodeFamily.RUST
        "go", "golang" -> CodeFamily.GO
        "sh", "bash", "zsh", "shell" -> CodeFamily.SHELL
        "sql", "sqlite", "postgres", "mysql" -> CodeFamily.SQL
        "html", "htm", "xml", "svg" -> CodeFamily.MARKUP
        "css", "scss", "sass", "less" -> CodeFamily.CSS
        "json", "yaml", "yml", "toml", "ini", "conf", "cfg" -> CodeFamily.DATA
        else -> CodeFamily.PLAIN
    }
}

private val pythonKeywords = setOf(
    "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else",
    "except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "match", "case",
    "nonlocal", "not", "or", "pass", "raise", "return", "try", "while", "with", "yield"
)
private val pythonBuiltins = setOf(
    "True", "False", "None", "self", "cls", "int", "float", "str", "bool", "list", "dict", "set", "tuple",
    "len", "range", "print", "enumerate", "zip", "map", "filter", "isinstance", "Exception"
)

private val cKeywords = setOf(
    "auto", "break", "case", "class", "const", "constexpr", "continue", "default", "delete", "do", "else",
    "enum", "explicit", "extern", "for", "friend", "goto", "if", "inline", "namespace", "new", "noexcept",
    "operator", "override", "private", "protected", "public", "register", "return", "sizeof", "static",
    "struct", "switch", "template", "this", "throw", "try", "catch", "typedef", "typename", "union",
    "using", "virtual", "volatile", "while"
)
private val cTypes = setOf(
    "void", "bool", "char", "short", "int", "long", "float", "double", "signed", "unsigned", "size_t",
    "ssize_t", "int8_t", "int16_t", "int32_t", "int64_t", "uint8_t", "uint16_t", "uint32_t", "uint64_t",
    "NULL", "nullptr", "true", "false", "std", "string", "vector"
)

private val kotlinKeywords = setOf(
    "abstract", "actual", "annotation", "as", "break", "by", "catch", "class", "companion", "const",
    "constructor", "continue", "crossinline", "data", "do", "else", "enum", "expect", "external", "final",
    "finally", "for", "fun", "get", "if", "import", "in", "infix", "init", "inline", "inner", "interface",
    "internal", "is", "lateinit", "noinline", "object", "open", "operator", "out", "override", "package",
    "private", "protected", "public", "reified", "return", "sealed", "set", "super", "suspend", "tailrec",
    "this", "throw", "try", "typealias", "val", "var", "vararg", "when", "where", "while"
)
private val javaKeywords = setOf(
    "abstract", "assert", "break", "case", "catch", "class", "const", "continue", "default", "do", "else",
    "enum", "extends", "final", "finally", "for", "goto", "if", "implements", "import", "instanceof",
    "interface", "native", "new", "package", "private", "protected", "public", "record", "return", "sealed",
    "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try",
    "var", "void", "volatile", "while"
)
private val jsKeywords = setOf(
    "as", "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default",
    "delete", "do", "else", "enum", "export", "extends", "finally", "for", "from", "function", "if",
    "implements", "import", "in", "instanceof", "interface", "let", "new", "of", "package", "private",
    "protected", "public", "readonly", "return", "static", "super", "switch", "this", "throw", "try",
    "type", "typeof", "var", "void", "while", "with", "yield"
)
private val rustKeywords = setOf(
    "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum", "extern", "fn",
    "for", "if", "impl", "in", "let", "loop", "match", "mod", "move", "mut", "pub", "ref", "return",
    "self", "Self", "static", "struct", "super", "trait", "type", "unsafe", "use", "where", "while"
)
private val goKeywords = setOf(
    "break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough", "for", "func",
    "go", "goto", "if", "import", "interface", "map", "package", "range", "return", "select", "struct",
    "switch", "type", "var"
)
private val shellKeywords = setOf(
    "case", "do", "done", "elif", "else", "esac", "export", "fi", "for", "function", "if", "in", "local",
    "readonly", "return", "select", "set", "then", "until", "while"
)
private val sqlKeywords = setOf(
    "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE", "CREATE", "TABLE",
    "ALTER", "DROP", "JOIN", "INNER", "LEFT", "RIGHT", "OUTER", "ON", "AS", "AND", "OR", "NOT", "NULL",
    "IS", "IN", "LIKE", "ORDER", "BY", "GROUP", "HAVING", "LIMIT", "OFFSET", "PRIMARY", "KEY", "FOREIGN",
    "REFERENCES", "INDEX", "DISTINCT", "COUNT", "SUM", "AVG", "MIN", "MAX", "CASE", "WHEN", "THEN", "ELSE", "END"
)
private val commonLiterals = setOf("true", "false", "null", "undefined", "NaN", "Infinity", "nil", "Some", "None", "Ok", "Err")
private val jvmTypes = setOf(
    "Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char", "String", "Unit", "Nothing",
    "Any", "List", "MutableList", "Map", "MutableMap", "Set", "Pair", "Result", "boolean", "byte", "short",
    "int", "long", "float", "double", "char", "void", "Integer", "Object"
)
private val rustGoTypes = setOf(
    "bool", "char", "str", "String", "i8", "i16", "i32", "i64", "i128", "isize", "u8", "u16", "u32", "u64",
    "u128", "usize", "f32", "f64", "Vec", "Option", "Result", "Box", "int8", "int16", "int32", "int64",
    "uint", "uint8", "uint16", "uint32", "uint64", "uintptr", "float32", "float64", "byte", "rune", "error"
)

internal fun highlightMemoryCode(source: String, language: String?, colors: DialerColors): AnnotatedString {
    val family = resolveFamily(language)
    if (family == CodeFamily.PLAIN || source.isEmpty()) return AnnotatedString(source)
    val p = codePalette(colors)
    return buildAnnotatedString {
        append(source)
        val n = source.length
        var i = 0
        while (i < n) {
            val ch = source[i]

            // Block comments
            if (family == CodeFamily.MARKUP && source.startsWith("<!--", i)) {
                val end = source.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), i, end)
                i = end
                continue
            }
            if (family in setOf(CodeFamily.C_CPP, CodeFamily.KOTLIN, CodeFamily.JAVA, CodeFamily.JS_TS,
                    CodeFamily.RUST, CodeFamily.GO, CodeFamily.CSS, CodeFamily.SQL) &&
                ch == '/' && i + 1 < n && source[i + 1] == '*'
            ) {
                val end = source.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), i, end)
                i = end
                continue
            }

            // Line comments
            val isSlashComment = ch == '/' && i + 1 < n && source[i + 1] == '/' &&
                family in setOf(CodeFamily.C_CPP, CodeFamily.KOTLIN, CodeFamily.JAVA, CodeFamily.JS_TS, CodeFamily.RUST, CodeFamily.GO, CodeFamily.CSS)
            val isHashComment = ch == '#' && family in setOf(CodeFamily.PYTHON, CodeFamily.SHELL, CodeFamily.DATA)
            val isDashComment = ch == '-' && i + 1 < n && source[i + 1] == '-' && family == CodeFamily.SQL
            val isSemiComment = ch == ';' && family == CodeFamily.DATA
            if (isSlashComment || isHashComment || isDashComment || isSemiComment) {
                val end = source.indexOf('\n', i).let { if (it < 0) n else it }
                addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), i, end)
                i = end
                continue
            }

            // C/C++ preprocessor (#include, #define, ...)
            if (ch == '#' && family == CodeFamily.C_CPP) {
                val end = source.indexOf('\n', i).let { if (it < 0) n else it }
                addStyle(SpanStyle(color = p.tag), i, end)
                i = end
                continue
            }

            // Triple-quoted strings (Python / Kotlin)
            if ((family == CodeFamily.PYTHON || family == CodeFamily.KOTLIN) &&
                (source.startsWith("\"\"\"", i) || (family == CodeFamily.PYTHON && source.startsWith("'''", i)))
            ) {
                val quote = source.substring(i, i + 3)
                val end = source.indexOf(quote, i + 3).let { if (it < 0) n else it + 3 }
                addStyle(SpanStyle(color = p.string), i, end)
                i = end
                continue
            }

            // Quoted strings
            if (ch == '"' || ch == '\'' || (ch == '`' && family in setOf(CodeFamily.JS_TS, CodeFamily.GO, CodeFamily.SHELL, CodeFamily.SQL))) {
                var end = i + 1
                while (end < n) {
                    val c = source[end]
                    if (c == '\\' && end + 1 < n) {
                        end += 2
                        continue
                    }
                    if (c == ch) {
                        end++
                        break
                    }
                    if (c == '\n' && ch != '`') break
                    end++
                }
                val isJsonKey = family == CodeFamily.DATA && ch == '"' && run {
                    var k = end
                    while (k < n && (source[k] == ' ' || source[k] == '\t')) k++
                    k < n && source[k] == ':'
                }
                addStyle(SpanStyle(color = if (isJsonKey) p.tag else p.string), i, end)
                i = end
                continue
            }

            // HTML/XML tags
            if (family == CodeFamily.MARKUP && ch == '<') {
                var end = i + 1
                if (end < n && source[end] == '/') end++
                val nameStart = end
                while (end < n && (source[end].isLetterOrDigit() || source[end] in "-_:")) end++
                if (end > nameStart) {
                    addStyle(SpanStyle(color = p.tag), i, end)
                    i = end
                    continue
                }
            }

            // Decorators / annotations / @rules
            if (ch == '@' && i + 1 < n && (source[i + 1].isLetter() || source[i + 1] == '_')) {
                var end = i + 1
                while (end < n && (source[end].isLetterOrDigit() || source[end] in "_-")) end++
                addStyle(SpanStyle(color = p.tag), i, end)
                i = end
                continue
            }

            // Numbers
            if (ch.isDigit() && (i == 0 || (!source[i - 1].isLetterOrDigit() && source[i - 1] != '_'))) {
                var end = i + 1
                while (end < n && (source[end].isLetterOrDigit() || source[end] in "._xXbB")) end++
                addStyle(SpanStyle(color = p.number), i, end)
                i = end
                continue
            }

            // Identifiers, keywords, types, functions
            if (ch.isLetter() || ch == '_') {
                var end = i + 1
                while (end < n && (source[end].isLetterOrDigit() || source[end] == '_' ||
                        (family in setOf(CodeFamily.CSS, CodeFamily.DATA) && source[end] == '-'))) {
                    end++
                }
                val word = source.substring(i, end)
                val color = when {
                    family == CodeFamily.PYTHON && word in pythonKeywords -> p.keyword
                    family == CodeFamily.PYTHON && word in pythonBuiltins -> p.type
                    family == CodeFamily.C_CPP && word in cKeywords -> p.keyword
                    family == CodeFamily.C_CPP && word in cTypes -> p.type
                    family == CodeFamily.KOTLIN && word in kotlinKeywords -> p.keyword
                    family == CodeFamily.KOTLIN && (word in jvmTypes || word in commonLiterals) -> p.type
                    family == CodeFamily.JAVA && word in javaKeywords -> p.keyword
                    family == CodeFamily.JAVA && (word in jvmTypes || word in commonLiterals) -> p.type
                    family == CodeFamily.JS_TS && word in jsKeywords -> p.keyword
                    family == CodeFamily.JS_TS && word in commonLiterals -> p.type
                    family == CodeFamily.RUST && word in rustKeywords -> p.keyword
                    family == CodeFamily.RUST && (word in rustGoTypes || word in commonLiterals) -> p.type
                    family == CodeFamily.GO && word in goKeywords -> p.keyword
                    family == CodeFamily.GO && (word in rustGoTypes || word in commonLiterals) -> p.type
                    family == CodeFamily.SHELL && word in shellKeywords -> p.keyword
                    family == CodeFamily.SQL && word.uppercase() in sqlKeywords -> p.keyword
                    family == CodeFamily.DATA && word in commonLiterals -> p.type
                    family == CodeFamily.DATA && end < n && source[end] == ':' -> p.tag
                    else -> {
                        var k = end
                        while (k < n && source[k] == ' ') k++
                        when {
                            k < n && source[k] == '(' -> p.function
                            word[0].isUpperCase() && word.any { it.isLowerCase() } -> p.type
                            else -> null
                        }
                    }
                }
                if (color != null) addStyle(SpanStyle(color = color), i, end)
                i = end
                continue
            }

            i++
        }
    }
}
