/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * GDB/MI text helpers.
 *
 * MI wraps console output in `~"..."` records. The payload is a C string, so the parser has to
 * unescape `\n`, `\"`, octal and hex escapes before any table parser sees the text.
 */
internal object CudaMiText {

    fun escape(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    fun decode(raw: String): String {
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            if (raw[index] != '\\') {
                out.append(raw[index])
                index++
            } else {
                index++
                if (index >= raw.length) {
                    out.append('\\')
                } else {
                    index = appendEscape(raw, index, out)
                }
            }
        }
        return out.toString()
    }

    private fun appendEscape(raw: String, escapedIndex: Int, out: StringBuilder): Int {
        when (val escaped = raw[escapedIndex]) {
            'n' -> out.append('\n')
            't' -> out.append('\t')
            'r' -> out.append('\r')
            '"' -> out.append('"')
            '\\' -> out.append('\\')
            'a' -> out.append('\u0007')
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'v' -> out.append('\u000B')
            'e' -> out.append('\u001B')
            'x' -> return appendRadix(raw, escapedIndex + 1, 2, 16, out)
            in '0'..'7' -> return appendRadix(raw, escapedIndex, 3, 8, out)
            else -> out.append(escaped)
        }
        return escapedIndex + 1
    }

    private fun appendRadix(
        raw: String,
        start: Int,
        maxDigits: Int,
        radix: Int,
        out: StringBuilder
    ): Int {
        var end = start
        while (end < raw.length && end < start + maxDigits && Character.digit(raw[end], radix) >= 0) end++
        if (end == start) {
            out.append(raw[start - 1])
            return start
        }
        out.append(raw.substring(start, end).toInt(radix).toChar())
        return end
    }
}

/** One parsed GDB/MI output line. */
internal sealed interface CudaMiRecord {

    data class Console(val text: String) : CudaMiRecord

    data class Target(val text: String) : CudaMiRecord

    data class Log(val text: String) : CudaMiRecord

    /**
     * `^done`, `^running`, `^connected` or `^error,msg="..."`.
     *
     * [body] is the field list after the class name (`stack=[...]`, `variables=[...]`, or empty),
     * which the stack/variable parsers consume through [CudaMiValueParser].
     */
    data class Result(
        val name: String,
        val isError: Boolean,
        val message: String?,
        val body: String = ""
    ) : CudaMiRecord

    /** `*stopped`, `*running`, `=thread-created`, ... [body] is everything after the name. */
    data class Async(val token: Char, val name: String, val reason: String?, val body: String = "") :
        CudaMiRecord

    data class Other(val line: String) : CudaMiRecord
}

internal object CudaMiRecords {

    private const val QUOTED_PREFIX_LENGTH = 2

    fun parse(line: String): CudaMiRecord {
        val trimmed = line.trimEnd()
        return when {
            trimmed.startsWith("~\"") && trimmed.endsWith("\"") ->
                CudaMiRecord.Console(CudaMiText.decode(trimmed.substring(QUOTED_PREFIX_LENGTH, trimmed.length - 1)))

            trimmed.startsWith("@\"") && trimmed.endsWith("\"") ->
                CudaMiRecord.Target(CudaMiText.decode(trimmed.substring(QUOTED_PREFIX_LENGTH, trimmed.length - 1)))

            trimmed.startsWith("&\"") && trimmed.endsWith("\"") ->
                CudaMiRecord.Log(CudaMiText.decode(trimmed.substring(QUOTED_PREFIX_LENGTH, trimmed.length - 1)))

            trimmed.startsWith("^") -> parseResult(trimmed)
            trimmed.startsWith("*") || trimmed.startsWith("+") || trimmed.startsWith("=") -> parseAsync(trimmed)
            trimmed.isEmpty() -> CudaMiRecord.Other("")
            else -> CudaMiRecord.Other(trimmed)
        }
    }

    private fun parseResult(line: String): CudaMiRecord {
        val body = line.substring(1)
        val name = body.substringBefore(',').trim()
        return CudaMiRecord.Result(
            name = name,
            isError = name == "error",
            message = field(body, "msg"),
            body = body.substringAfter(',', "")
        )
    }

    private fun parseAsync(line: String): CudaMiRecord {
        val token = line[0]
        val body = line.substring(1)
        return CudaMiRecord.Async(
            token = token,
            name = body.substringBefore(',').trim(),
            reason = field(body, "reason"),
            body = body.substringAfter(',', "")
        )
    }

    /** Reads one top-level `key=value` field from an MI record body. */
    fun field(body: String, key: String): String? {
        val value = topLevelValue(body, key) ?: return null
        if (!value.startsWith("\"")) return value
        return CudaMiText.decode(value.substring(1, value.length - 1))
    }

    private fun topLevelValue(body: String, key: String): String? {
        var index = 0
        while (index < body.length) {
            index = skipSpaces(body, index)
            if (index >= body.length) return null
            if (matchesTopLevelKey(body, index, key)) {
                return readTopLevelValue(body, index + key.length + 1)
            }
            index = nextTopLevelFieldStart(body, index)
            if (index < 0) return null
        }
        return null
    }

    private fun matchesTopLevelKey(body: String, index: Int, key: String): Boolean {
        if (!isFieldBoundary(body, index)) return false
        if (!body.regionMatches(index, key, 0, key.length)) return false
        val separator = index + key.length
        return separator < body.length && body[separator] == '='
    }

    private fun isFieldBoundary(body: String, index: Int): Boolean {
        if (index == 0) return true
        var previous = index - 1
        while (previous >= 0 && body[previous].isWhitespace()) previous--
        return previous < 0 || body[previous] == ','
    }

    private fun nextTopLevelFieldStart(body: String, index: Int): Int {
        var i = index
        var depth = 0
        var inString = false
        var escape = false
        while (i < body.length) {
            val ch = body[i]
            if (inString) {
                if (escape) {
                    escape = false
                } else if (ch == '\\') {
                    escape = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> if (depth > 0) depth--
                ',' -> if (depth == 0) return i + 1
            }
            i++
        }
        return -1
    }

    private fun readTopLevelValue(body: String, start: Int): String {
        var i = start
        var depth = 0
        var inString = false
        var escape = false
        while (i < body.length) {
            val ch = body[i]
            if (inString) {
                if (escape) {
                    escape = false
                } else if (ch == '\\') {
                    escape = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> if (depth > 0) depth--
                ',' -> if (depth == 0) return body.substring(start, i)
            }
            i++
        }
        return body.substring(start, i)
    }

    private fun skipSpaces(body: String, start: Int): Int {
        var index = start
        while (index < body.length && body[index].isWhitespace()) index++
        return index
    }
}

/**
 * Accumulates console records until the terminating result record of one MI command.
 *
 * Kept deliberately small: the session only sends one command at a time, so there is no need for
 * token correlation. Async records are ignored here and handled by the session.
 */
internal class CudaMiResponseCollector {

    private val output = StringBuilder()
    private var result: CudaMiRecord.Result? = null

    fun accept(record: CudaMiRecord) {
        when (record) {
            is CudaMiRecord.Console -> output.append(record.text)
            is CudaMiRecord.Target -> output.append(record.text)
            is CudaMiRecord.Result -> result = record
            is CudaMiRecord.Log, is CudaMiRecord.Async, is CudaMiRecord.Other -> Unit
        }
    }

    fun isComplete(): Boolean = result != null

    fun text(): String = output.toString()

    /** Raw field payload of the terminating result record; empty for a plain `^done`. */
    fun resultBody(): String = result?.body.orEmpty()

    fun error(): String? {
        val completed = result ?: return null
        if (!completed.isError) return null
        return completed.message ?: "cuda-gdb rejected the command"
    }

    fun succeeded(): Boolean = result?.isError == false

    fun reset() {
        output.setLength(0)
        result = null
    }
}
