package com.asyncapi.lsp.syntax

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Fault-tolerant JSON parser.
 *
 * It always returns a tree, even for text that is being typed: missing commas, colons, values,
 * closing brackets and unterminated strings are reported as [SyntaxProblem]s and parsing goes on.
 * Unquoted words are accepted as strings (with a problem reported), so that `{"info": {tit|` still
 * yields a property named `tit` for completion to work with.
 */
class JsonSyntaxParser(private val text: String) {

    private enum class T { LBRACE, RBRACE, LBRACKET, RBRACKET, COLON, COMMA, STRING, NUMBER, TRUE, FALSE, NULL, WORD, EOF }

    private class Token(val type: T, val start: Int, val end: Int, val value: Any? = null, val terminated: Boolean = true)

    private val problems = mutableListOf<SyntaxProblem>()
    private var pos = 0
    private var token: Token = Token(T.EOF, 0, 0)

    fun parse(): Pair<SyntaxNode?, List<SyntaxProblem>> {
        advance()
        if (token.type == T.EOF) return null to problems
        val root = parseValue()
        if (root == null) {
            problem(token.start, token.end, "Expected a JSON object, array or value")
        }
        while (token.type != T.EOF) {
            problem(token.start, token.end, "End of file expected")
            advance()
        }
        return root to problems
    }

    private fun problem(start: Int, end: Int, message: String) {
        if (problems.none { it.start == start && it.message == message }) {
            problems += SyntaxProblem(start, end.coerceAtLeast(start), message)
        }
    }

    // ---- parser ----

    private fun parseValue(): SyntaxNode? = when (token.type) {
        T.LBRACE -> parseObject()
        T.LBRACKET -> parseArray()
        T.STRING, T.NUMBER, T.TRUE, T.FALSE, T.NULL, T.WORD -> scalar(token).also { advance() }
        else -> null
    }

    private fun scalar(t: Token): ScalarNode {
        val raw = text.substring(t.start, t.end)
        return when (t.type) {
            T.STRING -> {
                if (!t.terminated) problem(t.start, t.end, "Unterminated string")
                ScalarNode(t.start, t.end, t.value, ScalarKind.STRING, raw, quoted = true)
            }
            T.NUMBER -> ScalarNode(t.start, t.end, t.value, ScalarKind.NUMBER, raw, quoted = false)
            T.TRUE -> ScalarNode(t.start, t.end, true, ScalarKind.BOOLEAN, raw, quoted = false)
            T.FALSE -> ScalarNode(t.start, t.end, false, ScalarKind.BOOLEAN, raw, quoted = false)
            T.NULL -> ScalarNode(t.start, t.end, null, ScalarKind.NULL, raw, quoted = false)
            else -> {
                problem(t.start, t.end, "Value expected, found '$raw'. Strings must be double-quoted")
                ScalarNode(t.start, t.end, raw, ScalarKind.STRING, raw, quoted = false)
            }
        }
    }

    private fun parseObject(): ObjectNode {
        val node = ObjectNode(token.start, token.end)
        advance() // {
        var needComma = false
        while (true) {
            when (token.type) {
                T.RBRACE -> {
                    node.end = token.end
                    advance()
                    return node
                }
                T.EOF -> {
                    problem(node.start, node.start + 1, "Expected '}'")
                    node.end = text.length
                    return node
                }
                T.COMMA -> {
                    if (!needComma) problem(token.start, token.end, "Property expected")
                    needComma = false
                    advance()
                    if (token.type == T.RBRACE) problem(token.start, token.end, "Trailing comma")
                    continue
                }
                T.STRING, T.WORD, T.NUMBER, T.TRUE, T.FALSE, T.NULL -> {
                    if (needComma) problem(token.start, token.start, "Expected comma")
                    node.add(parseProperty())
                    node.end = node.properties.last().end
                    needComma = true
                }
                else -> {
                    problem(token.start, token.end, "Property expected")
                    // Let the enclosing container deal with brackets that close it.
                    if (token.type == T.RBRACKET) {
                        node.end = token.start
                        return node
                    }
                    if (token.type == T.LBRACE || token.type == T.LBRACKET) parseValue() else advance()
                }
            }
        }
    }

    private fun parseProperty(): PropertyNode {
        val keyToken = token
        if (keyToken.type != T.STRING) {
            problem(keyToken.start, keyToken.end, "Property keys must be double-quoted")
        } else if (!keyToken.terminated) {
            problem(keyToken.start, keyToken.end, "Unterminated string")
        }
        val keyValue = if (keyToken.type == T.STRING) keyToken.value as String else text.substring(keyToken.start, keyToken.end)
        val key = ScalarNode(
            keyToken.start, keyToken.end, keyValue, ScalarKind.STRING,
            text.substring(keyToken.start, keyToken.end), quoted = keyToken.type == T.STRING,
        )
        val property = PropertyNode(keyToken.start, keyToken.end, key)
        advance()
        if (token.type == T.COLON) {
            property.colonOffset = token.start
            property.end = token.end
            advance()
        } else {
            problem(key.end, key.end, "Colon expected")
            // `"key" "value"` on one line: assume the colon was forgotten.
            if (token.type !in VALUE_STARTS || lineOf(token.start) != lineOf(key.end)) return property
        }
        val value = parseValue()
        if (value == null) {
            problem(property.end, property.end, "Value expected")
        } else {
            property.value = value
            property.end = value.end
        }
        return property
    }

    private fun parseArray(): ArrayNode {
        val node = ArrayNode(token.start, token.end)
        advance() // [
        var needComma = false
        while (true) {
            when (token.type) {
                T.RBRACKET -> {
                    node.end = token.end
                    advance()
                    return node
                }
                T.EOF -> {
                    problem(node.start, node.start + 1, "Expected ']'")
                    node.end = text.length
                    return node
                }
                T.COMMA -> {
                    if (!needComma) problem(token.start, token.end, "Value expected")
                    needComma = false
                    advance()
                    if (token.type == T.RBRACKET) problem(token.start, token.end, "Trailing comma")
                }
                T.RBRACE -> {
                    problem(token.start, token.end, "Expected ']'")
                    node.end = token.start
                    return node
                }
                T.COLON -> {
                    problem(token.start, token.end, "Value expected")
                    advance()
                }
                else -> {
                    if (needComma) problem(token.start, token.start, "Expected comma")
                    val item = parseValue()
                    if (item == null) {
                        advance()
                    } else {
                        node.add(item)
                        node.end = item.end
                        needComma = true
                    }
                }
            }
        }
    }

    private fun lineOf(offset: Int): Int {
        var line = 0
        for (i in 0 until offset.coerceAtMost(text.length)) if (text[i] == '\n') line++
        return line
    }

    // ---- scanner ----

    private fun advance() {
        skipTrivia()
        if (pos >= text.length) {
            token = Token(T.EOF, text.length, text.length)
            return
        }
        val start = pos
        token = when (val c = text[pos]) {
            '{' -> single(T.LBRACE)
            '}' -> single(T.RBRACE)
            '[' -> single(T.LBRACKET)
            ']' -> single(T.RBRACKET)
            ':' -> single(T.COLON)
            ',' -> single(T.COMMA)
            '"' -> scanString()
            else -> if (c == '-' || c.isDigit()) scanNumber() else scanWord(start)
        }
    }

    private fun single(type: T): Token = Token(type, pos, ++pos)

    private fun skipTrivia() {
        while (pos < text.length) {
            val c = text[pos]
            when {
                c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '﻿' -> pos++
                c == '/' && pos + 1 < text.length && text[pos + 1] == '/' -> {
                    val start = pos
                    while (pos < text.length && text[pos] != '\n' && text[pos] != '\r') pos++
                    problem(start, pos, "Comments are not permitted in JSON")
                }
                c == '/' && pos + 1 < text.length && text[pos + 1] == '*' -> {
                    val start = pos
                    val close = text.indexOf("*/", pos + 2)
                    pos = if (close < 0) text.length else close + 2
                    problem(start, pos, "Comments are not permitted in JSON")
                }
                else -> return
            }
        }
    }

    private fun scanString(): Token {
        val start = pos
        pos++ // opening quote
        val value = StringBuilder()
        while (pos < text.length) {
            val c = text[pos]
            when {
                c == '"' -> {
                    pos++
                    return Token(T.STRING, start, pos, value.toString())
                }
                c == '\n' || c == '\r' -> return Token(T.STRING, start, pos, value.toString(), terminated = false)
                c == '\\' && pos + 1 < text.length -> {
                    val e = text[pos + 1]
                    pos += 2
                    when (e) {
                        'n' -> value.append('\n')
                        't' -> value.append('\t')
                        'r' -> value.append('\r')
                        'b' -> value.append('\b')
                        'f' -> value.append('\u000C')
                        'u' -> {
                            val hex = text.substring(pos, (pos + 4).coerceAtMost(text.length))
                            val code = hex.toIntOrNull(16)
                            if (hex.length == 4 && code != null) {
                                value.append(code.toChar())
                                pos += 4
                            } else {
                                problem(pos - 2, pos, "Invalid unicode escape")
                            }
                        }
                        '"', '\\', '/' -> value.append(e)
                        else -> {
                            problem(pos - 2, pos, "Invalid escape character")
                            value.append(e)
                        }
                    }
                }
                else -> {
                    value.append(c)
                    pos++
                }
            }
        }
        return Token(T.STRING, start, pos, value.toString(), terminated = false)
    }

    private fun scanNumber(): Token {
        val start = pos
        if (text[pos] == '-') pos++
        while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] in ".+-")) pos++
        val raw = text.substring(start, pos)
        val number: Number? = if (NUMBER.matches(raw)) {
            if (raw.any { it == '.' || it == 'e' || it == 'E' }) BigDecimal(raw).let { if (it.precision() <= 15) it.toDouble() else it }
            else BigInteger(raw).let { if (it.bitLength() < 63) it.toLong() else it }
        } else {
            null
        }
        if (number == null) {
            problem(start, pos, "Invalid number format")
            return Token(T.WORD, start, pos)
        }
        return Token(T.NUMBER, start, pos, number)
    }

    private fun scanWord(start: Int): Token {
        while (pos < text.length) {
            val c = text[pos]
            if (c.isWhitespace() || c in "{}[]:,\"") break
            pos++
        }
        if (pos == start) pos++ // any other single character
        return when (text.substring(start, pos)) {
            "true" -> Token(T.TRUE, start, pos)
            "false" -> Token(T.FALSE, start, pos)
            "null" -> Token(T.NULL, start, pos)
            else -> Token(T.WORD, start, pos)
        }
    }

    private companion object {
        val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
        val VALUE_STARTS = setOf(T.LBRACE, T.LBRACKET, T.STRING, T.NUMBER, T.TRUE, T.FALSE, T.NULL)
    }
}
