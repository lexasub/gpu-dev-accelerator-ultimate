/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * Reader for the JSON document produced by the plugin's `transport-report` command.
 *
 * Types are strict, absence is tolerated: a missing number stays `null`, a missing array is
 * empty and a missing counter is zero. Every problem becomes a [TransportParseResult.Failed]
 * with a short message; nothing is thrown and no JSON is echoed back.
 */
object TransportReportParser {

    /** The only document schema this parser understands. */
    const val SCHEMA: Int = 1

    /** Parses [text]. Malformed JSON, a wrong type or another schema yields a failure. */
    fun parse(text: String): TransportParseResult {
        if (text.isBlank()) {
            return TransportParseResult.Failed("the report is empty")
        }
        val root = try {
            JsonParser.parseString(text)
        } catch (_: Exception) {
            return TransportParseResult.Failed("not valid JSON")
        } catch (_: StackOverflowError) {
            // Untrusted reports may nest arrays deeper than the reader's recursion allows.
            return TransportParseResult.Failed("not valid JSON")
        }
        if (root !is JsonObject) {
            return TransportParseResult.Failed("the report must be a JSON object")
        }
        return try {
            TransportParseResult.Ok(read(root))
        } catch (failure: ParseFailure) {
            TransportParseResult.Failed(failure.message ?: "the report is invalid")
        } catch (_: Exception) {
            TransportParseResult.Failed("the report is invalid")
        }
    }

    private fun read(root: JsonObject): TransportReport {
        val schema = readSchema(root)
        val generated = mutableListOf<String>()
        val requests = readRequests(root.get("requests"), generated)
        val counters = readCounters(root.get("counters"))
        val phases = readPhases(root.get("phases"))
        val evidence = readEvidence(root.get("evidence"), generated)
        return TransportReport(
            schema = schema,
            source = optionalString(root, "source", ROOT),
            requests = requests,
            counters = counters,
            phases = phases,
            evidence = evidence,
            warnings = readStrings(root.get("warnings"), "warnings") + generated,
            transport = readTransportMeta(root.get("transport"))
        )
    }

    private fun readTransportMeta(element: JsonElement?): TransportMeta? {
        if (element == null || element.isJsonNull) return null
        val obj = element as? JsonObject ?: fail("transport must be an object")
        val kind = optionalString(obj, "kind", "transport")?.trim()?.takeIf { it.isNotEmpty() }
        val source = optionalString(obj, "source", "transport")?.trim()?.takeIf { it.isNotEmpty() }
        val destination = optionalString(obj, "destination", "transport")?.trim()?.takeIf { it.isNotEmpty() }
        if (kind == null && source == null && destination == null) return null
        return TransportMeta(kind = kind, source = source, destination = destination)
    }

    private fun readSchema(root: JsonObject): Int {
        val element = root.get("schema") ?: fail("schema is required")
        val value = integral(element) ?: fail("schema must be an integer")
        if (value != SCHEMA.toLong()) {
            fail("schema $value is not supported, expected $SCHEMA")
        }
        return value.toInt()
    }

    private fun readRequests(element: JsonElement?, generated: MutableList<String>): List<TransportRequest> {
        if ((element == null || element.isJsonNull)) {
            return emptyList()
        }
        val array = element as? JsonArray ?: fail("requests must be an array")
        val seen = mutableSetOf<String>()
        return array.mapIndexed { index, item ->
            val path = "requests[$index]"
            val request = readRequest(item, path)
            if (!seen.add(request.id)) {
                generated += "duplicate request id '${request.id}' at $path"
            }
            request
        }
    }

    private fun readRequest(element: JsonElement, path: String): TransportRequest {
        val obj = element as? JsonObject ?: fail("$path must be an object")
        val firstTokenLine = optionalNonNegativeLong(obj, "first_token_line", path)?.let { value ->
            if (value > Int.MAX_VALUE.toLong()) fail("$path.first_token_line must fit in 32 bits")
            value.toInt()
        }
        return TransportRequest(
            id = requiredString(obj, "request", path),
            kvBytes = optionalLong(obj, "kv_bytes", path),
            credits = optionalInt(obj, "credits", path),
            importedTokens = optionalInt(obj, "imported_tokens", path),
            retransmits = optionalInt(obj, "retransmits", path) ?: 0,
            retransmittedChunks = readIntArray(obj.get("retransmitted_chunks"), "$path.retransmitted_chunks"),
            chunksTotal = optionalInt(obj, "chunks_total", path),
            importMs = optionalLong(obj, "import_ms", path),
            logLine = optionalInt(obj, "log_line", path),
            firstTokenMs = optionalNonNegativeLong(obj, "first_token_ms", path),
            firstTokenLine = firstTokenLine
        )
    }

    private fun readCounters(element: JsonElement?): TransportCounters {
        if ((element == null || element.isJsonNull)) {
            return TransportCounters(0, 0, 0, 0, emptyMap())
        }
        val obj = element as? JsonObject ?: fail("counters must be an object")
        return TransportCounters(
            linesScanned = optionalLong(obj, "lines_scanned", "counters") ?: 0,
            linesMatched = optionalLong(obj, "lines_matched", "counters") ?: 0,
            linesUnmatched = optionalLong(obj, "lines_unmatched", "counters") ?: 0,
            requests = optionalInt(obj, "requests", "counters") ?: 0,
            patterns = readIntMap(obj.get("patterns"), "counters.patterns")
        )
    }

    private fun readPhases(element: JsonElement?): List<TransportPhase> {
        if ((element == null || element.isJsonNull)) {
            return emptyList()
        }
        val array = element as? JsonArray ?: fail("phases must be an array")
        return array.mapIndexed { index, item ->
            val path = "phases[$index]"
            val obj = item as? JsonObject ?: fail("$path must be an object")
            val name = requiredString(obj, "name", path)
            val ms = optionalLong(obj, "ms", path) ?: fail("$path.ms is required")
            TransportPhase(name = name, ms = ms)
        }
    }

    private fun readEvidence(element: JsonElement?, generated: MutableList<String>): TransportEvidence {
        if ((element == null || element.isJsonNull)) {
            return TransportEvidence(TimestampMode.NONE, emptyMap())
        }
        val obj = element as? JsonObject ?: fail("evidence must be an object")
        return TransportEvidence(
            timestamp = readTimestamp(obj.get("timestamp"), generated),
            patterns = readStringMap(obj.get("patterns"), "evidence.patterns")
        )
    }

    private fun readTimestamp(element: JsonElement?, generated: MutableList<String>): TimestampMode {
        if ((element == null || element.isJsonNull)) {
            return TimestampMode.NONE
        }
        return when (val raw = stringOf(element) ?: fail("evidence.timestamp must be a string")) {
            "none" -> TimestampMode.NONE
            "iso" -> TimestampMode.ISO
            "monotonic" -> TimestampMode.MONOTONIC
            "epoch-ms" -> TimestampMode.EPOCH_MS
            else -> {
                generated += "unknown evidence timestamp '$raw', using none"
                TimestampMode.NONE
            }
        }
    }
}

/** The path prefix of the document root; nested paths append `.field` to it. */
private const val ROOT = ""

/** Internal control flow: [parse] turns this into [TransportParseResult.Failed]. */
private class ParseFailure(message: String) : RuntimeException(message)

private fun fail(message: String): Nothing = throw ParseFailure(message)

private fun fieldPath(parent: String, name: String): String = if (parent.isEmpty()) name else "$parent.$name"

/** Reads [element] as a string; non-strings and JSON `null` yield `null`. */
private fun stringOf(element: JsonElement?): String? {
    val primitive = element as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.asString else null
}

/** Reads [element] as a Long only when the JSON number is integral and in range. */
private fun integral(element: JsonElement?): Long? {
    val primitive = element as? JsonPrimitive ?: return null
    if (!primitive.isNumber) {
        return null
    }
    return try {
        primitive.asBigDecimal.longValueExact()
    } catch (_: NumberFormatException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}

private fun intOf(element: JsonElement?): Int? {
    val value = integral(element) ?: return null
    if (value < Int.MIN_VALUE.toLong() || value > Int.MAX_VALUE.toLong()) {
        return null
    }
    return value.toInt()
}

private fun requiredString(obj: JsonObject, name: String, parent: String): String {
    val element = obj.get(name)
    if ((element == null || element.isJsonNull)) {
        fail("${fieldPath(parent, name)} is required")
    }
    return stringOf(element) ?: fail("${fieldPath(parent, name)} must be a string")
}

private fun optionalString(obj: JsonObject, name: String, parent: String): String? {
    val element = obj.get(name)
    if ((element == null || element.isJsonNull)) {
        return null
    }
    return stringOf(element) ?: fail("${fieldPath(parent, name)} must be a string")
}

private fun optionalLong(obj: JsonObject, name: String, parent: String): Long? {
    val element = obj.get(name)
    if ((element == null || element.isJsonNull)) {
        return null
    }
    return integral(element) ?: fail("${fieldPath(parent, name)} must be an integer")
}

private fun optionalInt(obj: JsonObject, name: String, parent: String): Int? {
    val element = obj.get(name)
    if ((element == null || element.isJsonNull)) {
        return null
    }
    val value = integral(element) ?: fail("${fieldPath(parent, name)} must be an integer")
    if (value < Int.MIN_VALUE.toLong() || value > Int.MAX_VALUE.toLong()) {
        fail("${fieldPath(parent, name)} must fit in 32 bits")
    }
    return value.toInt()
}

private fun optionalNonNegativeLong(obj: JsonObject, name: String, parent: String): Long? {
    val element = obj.get(name)
    if ((element == null || element.isJsonNull)) {
        return null
    }
    val path = fieldPath(parent, name)
    val value = integral(element) ?: fail("$path must be an integer")
    if (value < 0) {
        fail("$path must be non-negative")
    }
    return value
}

private fun readIntArray(element: JsonElement?, path: String): List<Int> {
    if ((element == null || element.isJsonNull)) {
        return emptyList()
    }
    val array = element as? JsonArray ?: fail("$path must be an array")
    return array.mapIndexed { index, item ->
        intOf(item) ?: fail("$path[$index] must be an integer")
    }
}

private fun readIntMap(element: JsonElement?, path: String): Map<String, Int> {
    if ((element == null || element.isJsonNull)) {
        return emptyMap()
    }
    val obj = element as? JsonObject ?: fail("$path must be an object")
    return obj.entrySet().associate { (key, value) ->
        key to (intOf(value) ?: fail("$path.$key must be an integer"))
    }
}

private fun readStringMap(element: JsonElement?, path: String): Map<String, String> {
    if ((element == null || element.isJsonNull)) {
        return emptyMap()
    }
    val obj = element as? JsonObject ?: fail("$path must be an object")
    return obj.entrySet().associate { (key, value) ->
        key to (stringOf(value) ?: fail("$path.$key must be a string"))
    }
}

private fun readStrings(element: JsonElement?, path: String): List<String> {
    if ((element == null || element.isJsonNull)) {
        return emptyList()
    }
    val array = element as? JsonArray ?: fail("$path must be an array")
    return array.mapIndexed { index, item ->
        stringOf(item) ?: fail("$path[$index] must be a string")
    }
}
