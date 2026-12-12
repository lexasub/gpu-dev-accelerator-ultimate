/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

/**
 * Parses compute-sanitizer / cuda-memcheck output.
 *
 * compute-sanitizer prefixes every line with `=========` by default (the `--prefix` option can
 * change it; only the default prefix is understood). The last line is a summary:
 * - memcheck, initcheck and synccheck: `ERROR SUMMARY: N errors`
 * - racecheck: `RACECHECK SUMMARY: N hazard(s) displayed (N error, N warnings)`
 * - leak checking adds `LEAK SUMMARY: N bytes leaked in N allocations`
 *
 * The parser is pure and keeps the raw finding text next to the structured data, so the console
 * can show both the tool's original wording and a compact per-type summary.
 */
object SanitizerOutputParser {

    /** Coarse defect classes used for the per-type counts in the console summary. */
    enum class ErrorType(val displayName: String) {
        INVALID_ACCESS("Invalid access"),
        UNINITIALIZED("Uninitialized memory"),
        LEAK("Memory leak"),
        RACE("Race hazard"),
        SYNC("Synchronization"),
        API("CUDA API error"),
        OTHER("Other")
    }

    /**
     * One reported defect. [location] is `file:line` exactly as printed (absolute when
     * compute-sanitizer ran with `--strip-paths no`), so the console can link it. [function] is
     * the first frame the report named, when present.
     */
    data class Occurrence(
        val type: ErrorType,
        val message: String,
        val location: String? = null,
        val function: String? = null
    )

    /**
     * Structured result of one sanitizer run.
     *
     * [errorCount] is the tool's own summary count, which is authoritative and may exceed the
     * number of [occurrences] because `--print-limit` truncates reports. It is `-1` when no
     * summary line was present (truncated output, crash, or a non-sanitizer binary).
     */
    data class Summary(
        val errorCount: Int,
        val occurrences: List<Occurrence> = emptyList(),
        val leakedBytes: Long? = null,
        val leakAllocations: Int? = null
    ) {
        /** Raw finding lines; kept for callers that only need the text. */
        val findings: List<String> get() = occurrences.map(Occurrence::message)

        val typeCounts: Map<ErrorType, Int> get() = occurrences.groupingBy(Occurrence::type).eachCount()

        val isClean: Boolean get() = errorCount == 0

        val hasErrors: Boolean get() = errorCount > 0

        /** One-line verdict: no errors, N errors, or a missing summary. */
        val headline: String
            get() = when {
                errorCount > 0 -> "$errorCount error(s)"
                errorCount == 0 -> "No errors"
                else -> "No ERROR SUMMARY in output (truncated, crashed, or not a sanitizer run)"
            }
    }

    private val linePrefix = Regex("""^\s*=+\s?""")
    private val summaryLine = Regex("""=*\s*ERROR SUMMARY:\s*([\d,]+)\s+errors?""")
    private val racecheckSummary = Regex(
        """RACECHECK SUMMARY:\s*([\d,]+)\s+hazards?\s+displayed(?:\s*\(([\d,]+)\s+errors?,\s*([\d,]+)\s+warnings?\))?"""
    )
    private val leakSummary = Regex("""LEAK SUMMARY:\s*([\d,]+)\s+bytes leaked in\s+([\d,]+)\s+allocations?""")

    private val finding = Regex(
        "^(?:Invalid\\s|Uninitialized\\s|Leaked\\s|Malloc/Free error|Program hit\\s|" +
            "Barrier error detected|Warpgroup MMA sequence error|ERROR:\\s|" +
            "WARNING:\\s+(?:Race|Potential)|\\s*Race reported)"
    )

    private val sourceLocation = Regex(
        """((?:[A-Za-z]:)?[^\s:()]+\.(?:cu|cuh|cpp|cc|cxx|c|h|hpp|metal|cl|ptx)):(\d+)(?::\d+)?"""
    )
    private val hostFrameFunction = Regex("""Host Frame:\s*([A-Za-z_~][\w:~<>]*)\s*[(\[]""")
    private val atFunction = Regex(
        """\bat\s+(?:\[[^\]]*]\s*)?([A-Za-z_~][\w:~<>]*)\s*(?=\(|\+0x|:0x)"""
    )
    private val inFunction = Regex("""\bin\s+([A-Za-z_~][\w:~<>]*)\s*(?:\(|$)""")

    fun parse(output: String): Summary {
        var errors = -1
        var leakedBytes: Long? = null
        var leakAllocations: Int? = null
        val occurrences = mutableListOf<Occurrence>()
        var current: Occurrence? = null

        fun flush() {
            current?.let(occurrences::add)
            current = null
        }

        for (rawLine in output.lineSequence()) {
            val body = prefixedBody(rawLine) ?: continue
            when (val line = classify(body)) {
                is Classified.Summary -> {
                    errors = line.errorCount
                    flush()
                }
                is Classified.RaceSummary -> {
                    errors = line.errorCount
                    flush()
                }
                is Classified.Leak -> {
                    leakedBytes = line.bytes
                    leakAllocations = line.allocations
                }
                is Classified.Finding -> {
                    flush()
                    current = line.occurrence
                }
                Classified.Other -> current = current?.withDetailsFrom(body)
            }
        }
        flush()
        return Summary(errors, occurrences, leakedBytes, leakAllocations)
    }

    /** Body of a prefixed line, or `null` for lines that are not part of a sanitizer report. */
    private fun prefixedBody(rawLine: String): String? {
        val prefix = linePrefix.find(rawLine) ?: return null
        return rawLine.substring(prefix.range.last + 1).trim().takeIf(String::isNotEmpty)
    }

    private sealed interface Classified {
        data class Summary(val errorCount: Int) : Classified
        data class RaceSummary(val errorCount: Int) : Classified
        data class Leak(val bytes: Long, val allocations: Int) : Classified
        data class Finding(val occurrence: Occurrence) : Classified
        data object Other : Classified
    }

    /** Routes one report line to the summary field or finding it belongs to. */
    private fun classify(body: String): Classified {
        summaryLine.find(body)?.let { return Classified.Summary(it.groupValues[1].number().toInt()) }
        racecheckSummary.find(body)?.let { match ->
            // Prefer the explicit error count; older releases print only the hazard count.
            val raw = match.groupValues[2].takeIf(String::isNotEmpty) ?: match.groupValues[1]
            return Classified.RaceSummary(raw.number().toInt())
        }
        leakSummary.find(body)?.let { match ->
            return Classified.Leak(match.groupValues[1].number(), match.groupValues[2].number().toInt())
        }
        if (finding.containsMatchIn(body)) {
            // Some reports (racecheck analysis) put the location on the headline itself.
            return Classified.Finding(Occurrence(typeOf(body), body, locationOf(body), functionOf(body)))
        }
        return Classified.Other
    }

    /** Fills in a `file:line` or function that a follow-up line carried but the headline did not. */
    private fun Occurrence.withDetailsFrom(line: String): Occurrence {
        val resolvedLocation = location ?: locationOf(line)
        val resolvedFunction = function ?: functionOf(line)
        if (resolvedLocation == location && resolvedFunction == function) return this
        return copy(location = resolvedLocation, function = resolvedFunction)
    }

    /**
     * Renders the structured summary for the GPU console: a headline, per-type counts, and the
     * first [maxOccurrences] findings with their `file:line` (clickable there) and function.
     */
    fun consoleReport(summary: Summary, check: SanitizerCheck, maxOccurrences: Int = 5): String = buildString {
        append("compute-sanitizer · ").append(check.displayName).append(": ").append(summary.headline).append('\n')
        summary.typeCounts.entries.sortedBy { it.key.ordinal }.forEach { (type, count) ->
            append("  ").append(count).append(" × ").append(type.displayName.lowercase()).append('\n')
        }
        summary.leakedBytes?.let { bytes ->
            append("  leaked ").append(bytes).append(" byte(s) in ")
                .append(summary.leakAllocations ?: 0).append(" allocation(s)\n")
        }
        if (summary.occurrences.isNotEmpty()) {
            append("First occurrences:\n")
            summary.occurrences.take(maxOccurrences).forEach { occurrence ->
                append("  • [").append(occurrence.type.displayName).append("] ").append(occurrence.message)
                occurrence.location?.let { append(" — ").append(it) }
                occurrence.function?.let { append(" (").append(it).append(')') }
                append('\n')
            }
            val remaining = summary.occurrences.size - maxOccurrences
            if (remaining > 0) append("  … ").append(remaining).append(" more finding(s) in the raw output above\n")
        }
    }

    private fun typeOf(message: String): ErrorType = when {
        message.startsWith("Invalid") -> ErrorType.INVALID_ACCESS
        message.startsWith("Uninitialized") -> ErrorType.UNINITIALIZED
        message.startsWith("Leaked") -> ErrorType.LEAK
        message.startsWith("Barrier") || message.startsWith("Warpgroup") -> ErrorType.SYNC
        message.startsWith("Program hit") -> ErrorType.API
        message.contains("hazard", ignoreCase = true) ||
            message.contains("Race reported", ignoreCase = true) -> ErrorType.RACE
        else -> ErrorType.OTHER
    }

    private fun locationOf(line: String): String? {
        val match = sourceLocation.find(line) ?: return null
        return "${match.groupValues[1]}:${match.groupValues[2]}"
    }

    private fun functionOf(line: String): String? {
        // `by thread (..) in block (..)` names a block, not a function.
        if (line.contains("by thread")) return null
        hostFrameFunction.find(line)?.groupValues?.get(1)?.takeIf(String::isNotBlank)?.let { return it }
        atFunction.find(line)?.groupValues?.get(1)?.takeIf(String::isNotBlank)?.let { return it }
        val name = inFunction.find(line)?.groupValues?.get(1)?.takeIf(String::isNotBlank) ?: return null
        // "Divergent thread(s) in warp" / "in block" describe a scope, not a function.
        return name.takeUnless { it == "block" || it == "warp" }
    }

    private fun String.number(): Long = replace(",", "").toLong()
}
