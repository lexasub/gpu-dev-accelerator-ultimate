/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Structured value of a GDB/MI result record.
 *
 * MI prints nested data without a JSON parser-friendly schema, for example
 * `stack=[frame={level="0",func="main"},frame={level="1",func="run"}]`. Keeping repeated keys
 * (a list repeats `frame=`) is essential, so a tuple stores an ordered field list rather than a map.
 */
internal sealed interface CudaMiValue {

    data class Text(val value: String) : CudaMiValue

    data class Tuple(val fields: List<Field>) : CudaMiValue {
        data class Field(val key: String, val value: CudaMiValue)
    }

    data class Sequence(val values: List<CudaMiValue>) : CudaMiValue
}

/**
 * Recursive-descent parser for the payload of a `^done,...`/`^error,...` record.
 *
 * Only the subset GDB/MI actually emits is accepted: `{key=value,...}` tuples, `[value,...]`
 * lists, C-quoted strings and bare tokens. Malformed input stops at the first unexpected character
 * and returns whatever was parsed so far, because a debugger must keep working with newer output.
 */
internal object CudaMiValueParser {

    fun parseFields(body: String): CudaMiValue.Tuple = Parser(body).parseFields()

    fun parseValue(raw: String): CudaMiValue? = Parser(raw).parseWholeValue()
}

private class Parser(private val text: String) {

    private var index = 0

    fun parseFields(): CudaMiValue.Tuple = CudaMiValue.Tuple(readFields(null))

    fun parseWholeValue(): CudaMiValue? {
        skipSpaces()
        if (index >= text.length) return null
        return parseValue()
    }

    private fun readFields(terminator: Char?): List<CudaMiValue.Tuple.Field> {
        val fields = mutableListOf<CudaMiValue.Tuple.Field>()
        var parsing = true
        skipSpaces()
        while (parsing) {
            val atEnd = index >= text.length || (terminator != null && peek() == terminator)
            parsing = !atEnd && readField(fields)
        }
        return fields
    }

    private fun readField(fields: MutableList<CudaMiValue.Tuple.Field>): Boolean {
        val start = index
        val key = readKey() ?: return false
        skipSpaces()
        if (peek() != '=') {
            index = start
            return false
        }
        index++
        fields += CudaMiValue.Tuple.Field(key, parseValue())
        skipSpaces()
        if (peek() != ',') return false
        index++
        skipSpaces()
        return true
    }

    private fun parseValue(): CudaMiValue {
        skipSpaces()
        return when (peek()) {
            '{' -> parseTuple()
            '[' -> parseSequence()
            '"' -> CudaMiValue.Text(readString())
            else -> CudaMiValue.Text(readBare())
        }
    }

    private fun parseTuple(): CudaMiValue.Tuple {
        expect('{')
        val fields = readFields('}')
        expect('}')
        return CudaMiValue.Tuple(fields)
    }

    private fun parseSequence(): CudaMiValue.Sequence {
        expect('[')
        val values = mutableListOf<CudaMiValue>()
        skipSpaces()
        while (index < text.length && peek() != ']') {
            values += parseListItem()
            skipSpaces()
            if (peek() == ',') {
                index++
                skipSpaces()
            } else {
                break
            }
        }
        expect(']')
        return CudaMiValue.Sequence(values)
    }

    /** A list item is either `key=value` (MI's repeated-key form) or a plain value. */
    private fun parseListItem(): CudaMiValue {
        skipSpaces()
        val start = index
        val key = readKey()
        skipSpaces()
        if (key != null && peek() == '=') {
            index++
            return CudaMiValue.Tuple(listOf(CudaMiValue.Tuple.Field(key, parseValue())))
        }
        index = start
        return parseValue()
    }

    private fun readKey(): String? {
        val start = index
        while (index < text.length) {
            val ch = text[index]
            if (!ch.isLetterOrDigit() && ch != '_' && ch != '-') break
            index++
        }
        return if (index == start) null else text.substring(start, index)
    }

    private fun readString(): String {
        expect('"')
        val out = StringBuilder()
        while (index < text.length) {
            val ch = text[index]
            if (ch == '\\' && index + 1 < text.length) {
                out.append(ch).append(text[index + 1])
                index += 2
            } else if (ch == '"') {
                index++
                break
            } else {
                out.append(ch)
                index++
            }
        }
        return CudaMiText.decode(out.toString())
    }

    private fun readBare(): String {
        val start = index
        while (index < text.length && text[index] !in ",}]") index++
        return text.substring(start, index).trim()
    }

    private fun skipSpaces() {
        while (index < text.length && text[index].isWhitespace()) index++
    }

    private fun peek(): Char? = if (index < text.length) text[index] else null

    private fun expect(ch: Char) {
        if (peek() == ch) index++
    }
}

/** Last value stored under [key]; MI tuples may repeat a key inside a list item. */
internal fun CudaMiValue.Tuple.text(key: String): String? =
    (lastValue(key) as? CudaMiValue.Text)?.value

/**
 * Values of [key] as a list of tuples, accepting `stack=[frame={...}]`, `variables=[{...}]` and
 * `children=[child={...}]`. Single-field wrappers (`frame=`, `child=`, `value=`) are unwrapped.
 */
internal fun CudaMiValue.Tuple.tuples(key: String): List<CudaMiValue.Tuple> {
    val value = lastValue(key) ?: return emptyList()
    return when (value) {
        is CudaMiValue.Sequence -> value.values.flatMap { itemTuples(it) }
        is CudaMiValue.Tuple -> listOf(unwrapItem(value))
        else -> emptyList()
    }
}

private fun CudaMiValue.Tuple.lastValue(key: String): CudaMiValue? =
    fields.lastOrNull { it.key == key }?.value

private fun itemTuples(value: CudaMiValue): List<CudaMiValue.Tuple> = when (value) {
    is CudaMiValue.Tuple -> listOf(unwrapItem(value))
    is CudaMiValue.Sequence -> value.values.flatMap { itemTuples(it) }
    else -> emptyList()
}

private fun unwrapItem(tuple: CudaMiValue.Tuple): CudaMiValue.Tuple {
    if (tuple.fields.size != 1) return tuple
    return tuple.fields.first().value as? CudaMiValue.Tuple ?: tuple
}
