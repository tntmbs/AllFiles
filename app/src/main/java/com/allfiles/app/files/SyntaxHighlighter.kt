package com.allfiles.app.files

/**
 * A small, fast, line-based syntax highlighter. It is not a full parser: it colours keywords, strings,
 * comments, numbers, tags and keys well enough to make code readable. Pure Kotlin.
 */
object SyntaxHighlighter {

    enum class TokenType { KEYWORD, STRING, COMMENT, NUMBER, TAG, ATTRIBUTE, KEY, PUNCTUATION }

    data class Token(val start: Int, val end: Int, val type: TokenType)

    /** State carried from one line to the next (block comments and multi-line strings). */
    enum class LineState { NORMAL, BLOCK_COMMENT, TRIPLE_STRING_DOUBLE, TRIPLE_STRING_SINGLE, BACKTICK_STRING, XML_COMMENT }

    data class LineResult(val tokens: List<Token>, val endState: LineState)

    private class Rules(
        val keywords: Set<String>,
        val lineComments: List<String>,
        val blockComment: Pair<String, String>?,
        val tripleQuotes: Boolean = false,
        val backtickStrings: Boolean = false,
        val singleQuoteStrings: Boolean = true,
        val caseInsensitiveKeywords: Boolean = false,
    )

    private fun kw(vararg s: String) = s.toSet()

    private val C_LIKE_COMMON = kw(
        "if", "else", "for", "while", "do", "switch", "case", "default", "break", "continue", "return",
        "true", "false", "null", "new", "this", "class", "struct", "enum", "public", "private", "protected",
        "static", "const", "void", "int", "long", "short", "char", "float", "double", "bool", "boolean",
        "try", "catch", "finally", "throw", "throws", "import", "package", "interface", "extends", "implements",
    )

    private val rules: Map<CodeLang, Rules> = mapOf(
        CodeLang.JAVA to Rules(C_LIKE_COMMON + kw("final", "abstract", "synchronized", "volatile", "transient", "native", "instanceof", "super", "byte", "var", "record", "sealed", "permits", "yield", "assert"), listOf("//"), "/*" to "*/"),
        CodeLang.KOTLIN to Rules(kw("fun", "val", "var", "class", "object", "interface", "if", "else", "when", "for", "while", "do", "return", "break", "continue", "true", "false", "null", "this", "super", "is", "as", "in", "import", "package", "private", "public", "internal", "protected", "override", "open", "abstract", "data", "sealed", "enum", "companion", "suspend", "inline", "lateinit", "by", "try", "catch", "finally", "throw", "typealias", "const", "init", "constructor", "where", "out", "reified", "operator", "infix", "value"), listOf("//"), "/*" to "*/", tripleQuotes = true),
        CodeLang.PYTHON to Rules(kw("def", "class", "if", "elif", "else", "for", "while", "return", "import", "from", "as", "in", "is", "not", "and", "or", "True", "False", "None", "try", "except", "finally", "raise", "with", "lambda", "yield", "pass", "break", "continue", "global", "nonlocal", "async", "await", "assert", "del", "self", "match", "case"), listOf("#"), null, tripleQuotes = true),
        CodeLang.JAVASCRIPT to Rules(kw("function", "var", "let", "const", "if", "else", "for", "while", "do", "return", "break", "continue", "switch", "case", "default", "true", "false", "null", "undefined", "new", "this", "class", "extends", "super", "import", "export", "from", "as", "async", "await", "try", "catch", "finally", "throw", "typeof", "instanceof", "in", "of", "yield", "delete", "void", "static", "get", "set"), listOf("//"), "/*" to "*/", backtickStrings = true),
        CodeLang.TYPESCRIPT to Rules(kw("function", "var", "let", "const", "if", "else", "for", "while", "do", "return", "break", "continue", "switch", "case", "default", "true", "false", "null", "undefined", "new", "this", "class", "extends", "implements", "super", "import", "export", "from", "as", "async", "await", "try", "catch", "finally", "throw", "typeof", "instanceof", "in", "of", "yield", "interface", "type", "enum", "public", "private", "protected", "readonly", "static", "abstract", "declare", "namespace", "keyof", "any", "unknown", "never", "string", "number", "boolean", "void", "get", "set"), listOf("//"), "/*" to "*/", backtickStrings = true),
        CodeLang.CSS to Rules(kw("important", "media", "import", "keyframes", "font-face", "supports", "inherit", "initial", "none", "auto"), emptyList(), "/*" to "*/"),
        CodeLang.C to Rules(C_LIKE_COMMON + kw("unsigned", "signed", "sizeof", "typedef", "union", "extern", "register", "volatile", "goto", "#include", "#define", "#ifdef", "#ifndef", "#endif", "#if", "#pragma", "NULL", "auto", "inline"), listOf("//"), "/*" to "*/"),
        CodeLang.CPP to Rules(C_LIKE_COMMON + kw("unsigned", "signed", "sizeof", "typedef", "union", "extern", "namespace", "using", "template", "typename", "virtual", "override", "nullptr", "auto", "delete", "operator", "friend", "inline", "constexpr", "#include", "#define", "#ifdef", "#ifndef", "#endif", "#if", "#pragma", "std"), listOf("//"), "/*" to "*/"),
        CodeLang.CSHARP to Rules(C_LIKE_COMMON + kw("using", "namespace", "var", "string", "object", "decimal", "foreach", "in", "is", "as", "override", "virtual", "abstract", "sealed", "readonly", "async", "await", "get", "set", "base", "out", "ref", "params", "internal", "partial", "record", "async"), listOf("//"), "/*" to "*/"),
        CodeLang.GO to Rules(kw("func", "package", "import", "var", "const", "type", "struct", "interface", "map", "chan", "if", "else", "for", "range", "switch", "case", "default", "return", "break", "continue", "go", "defer", "select", "true", "false", "nil", "string", "int", "bool", "error", "byte", "rune", "float64"), listOf("//"), "/*" to "*/", backtickStrings = true, singleQuoteStrings = true),
        CodeLang.RUST to Rules(kw("fn", "let", "mut", "const", "static", "struct", "enum", "trait", "impl", "for", "in", "if", "else", "match", "loop", "while", "return", "break", "continue", "pub", "use", "mod", "crate", "self", "Self", "super", "true", "false", "as", "where", "async", "await", "move", "ref", "dyn", "unsafe", "type", "Some", "None", "Ok", "Err"), listOf("//"), "/*" to "*/", singleQuoteStrings = false),
        CodeLang.PHP to Rules(C_LIKE_COMMON + kw("function", "echo", "foreach", "as", "elseif", "namespace", "use", "require", "require_once", "include", "array", "isset", "unset", "empty", "fn", "match", "<?php", "?>"), listOf("//", "#"), "/*" to "*/"),
        CodeLang.RUBY to Rules(kw("def", "end", "class", "module", "if", "elsif", "else", "unless", "while", "until", "for", "in", "do", "return", "yield", "begin", "rescue", "ensure", "raise", "true", "false", "nil", "self", "require", "attr_accessor", "puts", "then", "case", "when", "and", "or", "not"), listOf("#"), null),
        CodeLang.SWIFT to Rules(kw("func", "let", "var", "class", "struct", "enum", "protocol", "extension", "if", "else", "guard", "for", "in", "while", "repeat", "return", "break", "continue", "switch", "case", "default", "true", "false", "nil", "self", "import", "public", "private", "internal", "static", "override", "init", "throws", "try", "catch", "async", "await", "some", "any"), listOf("//"), "/*" to "*/", tripleQuotes = true, singleQuoteStrings = false),
        CodeLang.DART to Rules(C_LIKE_COMMON + kw("var", "final", "dynamic", "async", "await", "is", "as", "in", "late", "required", "factory", "mixin", "with", "library", "part", "show", "hide", "String", "List", "Map", "Future"), listOf("//"), "/*" to "*/", tripleQuotes = true),
        CodeLang.LUA to Rules(kw("function", "local", "if", "then", "else", "elseif", "end", "for", "in", "do", "while", "repeat", "until", "return", "break", "true", "false", "nil", "and", "or", "not"), listOf("--"), "--[[" to "]]"),
        CodeLang.SHELL to Rules(kw("if", "then", "else", "elif", "fi", "for", "in", "do", "done", "while", "until", "case", "esac", "function", "return", "exit", "export", "local", "echo", "source", "set", "unset", "readonly"), listOf("#"), null),
        CodeLang.BATCH to Rules(kw("echo", "set", "if", "else", "for", "in", "do", "goto", "call", "exit", "not", "exist", "defined", "setlocal", "endlocal", "off", "on", "pause", "rem"), listOf("rem ", "::"), null, singleQuoteStrings = false, caseInsensitiveKeywords = true),
        CodeLang.POWERSHELL to Rules(kw("function", "param", "if", "else", "elseif", "foreach", "for", "while", "do", "switch", "return", "break", "continue", "try", "catch", "finally", "throw", "begin", "process", "end", "in", "true", "false", "null"), listOf("#"), "<#" to "#>", caseInsensitiveKeywords = true),
        CodeLang.SQL to Rules(kw("select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create", "table", "drop", "alter", "index", "view", "join", "left", "right", "inner", "outer", "on", "and", "or", "not", "null", "is", "in", "as", "order", "by", "group", "having", "limit", "offset", "distinct", "primary", "key", "foreign", "references", "union", "all", "case", "when", "then", "else", "end", "exists", "like", "between", "count", "sum", "avg", "min", "max", "default", "integer", "text", "varchar", "int"), listOf("--"), "/*" to "*/", caseInsensitiveKeywords = true),
        CodeLang.R to Rules(kw("function", "if", "else", "for", "while", "repeat", "return", "break", "next", "TRUE", "FALSE", "NULL", "NA", "Inf", "NaN", "in", "library", "require"), listOf("#"), null),
        CodeLang.GRADLE to Rules(kw("plugins", "dependencies", "repositories", "android", "implementation", "api", "testImplementation", "id", "apply", "def", "task", "true", "false", "null", "if", "else", "return", "val", "var"), listOf("//"), "/*" to "*/", tripleQuotes = true),
        CodeLang.JSON to Rules(kw("true", "false", "null"), emptyList(), null, singleQuoteStrings = false),
        CodeLang.YAML to Rules(kw("true", "false", "null", "yes", "no", "on", "off"), listOf("#"), null),
        CodeLang.TOML to Rules(kw("true", "false"), listOf("#"), null, tripleQuotes = true),
        CodeLang.INI to Rules(kw("true", "false", "yes", "no", "on", "off"), listOf(";", "#"), null),
        CodeLang.PROPERTIES to Rules(emptySet(), listOf("#", "!"), null, singleQuoteStrings = false),
    )

    fun supports(lang: CodeLang): Boolean = lang in rules || lang == CodeLang.XML || lang == CodeLang.HTML

    /** Highlights one line. [state] is the end state of the previous line. */
    fun highlightLine(line: String, lang: CodeLang, state: LineState): LineResult {
        if (lang == CodeLang.XML || lang == CodeLang.HTML) return highlightMarkup(line, state)
        val r = rules[lang] ?: return LineResult(emptyList(), LineState.NORMAL)
        val tokens = ArrayList<Token>()
        var i = 0
        val n = line.length
        var st = state

        // Continue a construct started on an earlier line.
        when (st) {
            LineState.BLOCK_COMMENT -> {
                val end = r.blockComment?.second?.let { line.indexOf(it) } ?: -1
                if (end < 0) return LineResult(listOf(Token(0, n, TokenType.COMMENT)), st)
                val stop = end + r.blockComment!!.second.length
                tokens.add(Token(0, stop, TokenType.COMMENT)); i = stop; st = LineState.NORMAL
            }
            LineState.TRIPLE_STRING_DOUBLE, LineState.TRIPLE_STRING_SINGLE, LineState.BACKTICK_STRING -> {
                val closer = when (st) { LineState.TRIPLE_STRING_DOUBLE -> "\"\"\""; LineState.TRIPLE_STRING_SINGLE -> "'''"; else -> "`" }
                val end = line.indexOf(closer)
                if (end < 0) return LineResult(listOf(Token(0, n, TokenType.STRING)), st)
                val stop = end + closer.length
                tokens.add(Token(0, stop, TokenType.STRING)); i = stop; st = LineState.NORMAL
            }
            else -> {}
        }

        val keyValueLang = lang == CodeLang.YAML || lang == CodeLang.INI || lang == CodeLang.PROPERTIES || lang == CodeLang.TOML
        if (keyValueLang && i == 0) {
            val trimmedStart = line.indexOfFirst { !it.isWhitespace() }
            if (trimmedStart >= 0) {
                if (line[trimmedStart] == '[' && (lang == CodeLang.INI || lang == CodeLang.TOML)) {
                    return LineResult(listOf(Token(trimmedStart, n, TokenType.TAG)), LineState.NORMAL)
                }
                val sep = line.indexOfAny(if (lang == CodeLang.YAML) charArrayOf(':') else charArrayOf('=', ':'), trimmedStart)
                val commentStart = r.lineComments.any { line.startsWith(it, trimmedStart) }
                if (sep > trimmedStart && !commentStart) {
                    tokens.add(Token(trimmedStart, sep, TokenType.KEY))
                    i = sep
                }
            }
        }

        while (i < n) {
            val c = line[i]
            // Line comment
            val lc = r.lineComments.firstOrNull { line.regionMatches(i, it, 0, it.length, ignoreCase = r.caseInsensitiveKeywords) }
            if (lc != null && (lang != CodeLang.BATCH || line.substring(0, i).isBlank())) {
                tokens.add(Token(i, n, TokenType.COMMENT)); return LineResult(tokens, LineState.NORMAL)
            }
            // Block comment
            val bc = r.blockComment
            if (bc != null && line.startsWith(bc.first, i)) {
                val end = line.indexOf(bc.second, i + bc.first.length)
                if (end < 0) { tokens.add(Token(i, n, TokenType.COMMENT)); return LineResult(tokens, LineState.BLOCK_COMMENT) }
                val stop = end + bc.second.length
                tokens.add(Token(i, stop, TokenType.COMMENT)); i = stop; continue
            }
            // Strings
            if (r.tripleQuotes && (line.startsWith("\"\"\"", i) || line.startsWith("'''", i))) {
                val q = line.substring(i, i + 3)
                val end = line.indexOf(q, i + 3)
                if (end < 0) {
                    tokens.add(Token(i, n, TokenType.STRING))
                    return LineResult(tokens, if (q == "\"\"\"") LineState.TRIPLE_STRING_DOUBLE else LineState.TRIPLE_STRING_SINGLE)
                }
                tokens.add(Token(i, end + 3, TokenType.STRING)); i = end + 3; continue
            }
            if (r.backtickStrings && c == '`') {
                val end = line.indexOf('`', i + 1)
                if (end < 0) { tokens.add(Token(i, n, TokenType.STRING)); return LineResult(tokens, LineState.BACKTICK_STRING) }
                tokens.add(Token(i, end + 1, TokenType.STRING)); i = end + 1; continue
            }
            if (c == '"' || (c == '\'' && r.singleQuoteStrings)) {
                var j = i + 1
                while (j < n && line[j] != c) { if (line[j] == '\\') j++; j++ }
                val stop = minOf(j + 1, n)
                val type = if (lang == CodeLang.JSON && isJsonKey(line, stop)) TokenType.KEY else TokenType.STRING
                tokens.add(Token(i, stop, type)); i = stop; continue
            }
            // Numbers
            if (c.isDigit() && (i == 0 || !isWordChar(line[i - 1]))) {
                var j = i + 1
                while (j < n && (line[j].isLetterOrDigit() || line[j] == '.' || line[j] == '_')) j++
                tokens.add(Token(i, j, TokenType.NUMBER)); i = j; continue
            }
            // Words
            if (isWordStart(c)) {
                var j = i + 1
                while (j < n && isWordChar(line[j])) j++
                val word = line.substring(i, j)
                val isKw = if (r.caseInsensitiveKeywords) word.lowercase() in r.keywords || word in r.keywords else word in r.keywords
                if (isKw) tokens.add(Token(i, j, TokenType.KEYWORD))
                i = j; continue
            }
            i++
        }
        return LineResult(tokens, st)
    }

    private fun isJsonKey(line: String, after: Int): Boolean {
        var k = after
        while (k < line.length && line[k].isWhitespace()) k++
        return k < line.length && line[k] == ':'
    }

    private fun isWordStart(c: Char) = c.isLetter() || c == '_' || c == '#' || c == '@' || c == '$'
    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_'

    /** HTML/XML: tags, attribute names, attribute values, comments. */
    private fun highlightMarkup(line: String, state: LineState): LineResult {
        val tokens = ArrayList<Token>()
        var i = 0
        val n = line.length
        if (state == LineState.XML_COMMENT) {
            val end = line.indexOf("-->")
            if (end < 0) return LineResult(listOf(Token(0, n, TokenType.COMMENT)), state)
            tokens.add(Token(0, end + 3, TokenType.COMMENT)); i = end + 3
        }
        var inTag = false
        while (i < n) {
            if (!inTag && line.startsWith("<!--", i)) {
                val end = line.indexOf("-->", i + 4)
                if (end < 0) { tokens.add(Token(i, n, TokenType.COMMENT)); return LineResult(tokens, LineState.XML_COMMENT) }
                tokens.add(Token(i, end + 3, TokenType.COMMENT)); i = end + 3; continue
            }
            val c = line[i]
            if (!inTag && c == '<') {
                var j = i + 1
                while (j < n && !line[j].isWhitespace() && line[j] != '>' && !(line[j] == '/' && j + 1 < n && line[j + 1] == '>')) j++
                tokens.add(Token(i, j, TokenType.TAG)); i = j; inTag = true; continue
            }
            if (inTag) {
                when {
                    c == '>' || (c == '/' && i + 1 < n && line[i + 1] == '>') -> {
                        val len = if (c == '/') 2 else 1
                        tokens.add(Token(i, i + len, TokenType.TAG)); i += len; inTag = false; continue
                    }
                    c == '"' || c == '\'' -> {
                        val end = line.indexOf(c, i + 1)
                        val stop = if (end < 0) n else end + 1
                        tokens.add(Token(i, stop, TokenType.STRING)); i = stop; continue
                    }
                    c.isLetter() -> {
                        var j = i + 1
                        while (j < n && (line[j].isLetterOrDigit() || line[j] == '-' || line[j] == ':' || line[j] == '_')) j++
                        tokens.add(Token(i, j, TokenType.ATTRIBUTE)); i = j; continue
                    }
                }
            }
            i++
        }
        return LineResult(tokens, LineState.NORMAL)
    }

    /** Computes the start state of every line in one pass (cheap; done once per load). */
    fun lineStartStates(lines: List<String>, lang: CodeLang): Array<LineState> {
        val states = Array(lines.size) { LineState.NORMAL }
        if (!supports(lang)) return states
        var st = LineState.NORMAL
        for (index in lines.indices) {
            states[index] = st
            st = highlightLine(lines[index], lang, st).endState
        }
        return states
    }
}
