package com.asyncapi.lsp.syntax

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentContentChangeEvent

/**
 * Converts between UTF-16 offsets (Kotlin string indices) and LSP positions.
 *
 * LSP's default position encoding is UTF-16, which is exactly how JVM strings are indexed,
 * so a character column is a plain `offset - lineStart`.
 */
class LineIndex(val text: String) {

    private val lineStarts: IntArray = buildList {
        add(0)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') {
                add(i + 1)
            } else if (c == '\r') {
                if (i + 1 < text.length && text[i + 1] == '\n') i++
                add(i + 1)
            }
            i++
        }
    }.toIntArray()

    val lineCount: Int get() = lineStarts.size

    fun lineStart(line: Int): Int = lineStarts[line.coerceIn(0, lineStarts.size - 1)]

    fun lineEnd(line: Int): Int {
        if (line + 1 >= lineStarts.size) return text.length
        var end = lineStarts[line + 1]
        if (end > 0 && text[end - 1] == '\n') end--
        if (end > 0 && text[end - 1] == '\r') end--
        return end
    }

    fun lineText(line: Int): String = text.substring(lineStart(line), lineEnd(line))

    fun lineOf(offset: Int): Int {
        val target = offset.coerceIn(0, text.length)
        var low = 0
        var high = lineStarts.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (lineStarts[mid] <= target) low = mid else high = mid - 1
        }
        return low
    }

    fun position(offset: Int): Position {
        val line = lineOf(offset)
        return Position(line, offset.coerceIn(0, text.length) - lineStarts[line])
    }

    fun offset(position: Position): Int {
        if (position.line < 0) return 0
        if (position.line >= lineStarts.size) return text.length
        return (lineStarts[position.line] + position.character).coerceAtMost(lineEnd(position.line))
    }

    fun range(start: Int, end: Int): Range = Range(position(start), position(end))

    companion object {
        /** Applies one `didChange` content change (incremental or full) to [text]. */
        fun apply(text: String, change: TextDocumentContentChangeEvent): String {
            val range = change.range ?: return change.text
            val index = LineIndex(text)
            val start = index.offset(range.start)
            val end = index.offset(range.end).coerceAtLeast(start)
            return text.substring(0, start) + change.text + text.substring(end)
        }
    }
}
