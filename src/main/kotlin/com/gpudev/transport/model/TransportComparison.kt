/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

/** Whether an increase in a compared metric is desirable. */
enum class TransportDirection {
    LOWER_IS_BETTER,
    HIGHER_IS_BETTER,
    /** Workload counts: changing them is not judged as good or bad. */
    NEUTRAL
}

/** How a scalar, phase or request changed between the baseline (A) and candidate (B) report. */
enum class TransportDeltaVerdict {
    IMPROVEMENT,
    REGRESSION,
    UNCHANGED,
    /** The value changed, but the metric has no known direction or the evidence is incomplete. */
    UNKNOWN,
    ONLY_IN_BASELINE,
    ONLY_IN_CANDIDATE
}

/** Human-readable verdict label, shared by summaries and UI tables. */
val TransportDeltaVerdict.label: String
    get() = when (this) {
        TransportDeltaVerdict.IMPROVEMENT -> "Improvement"
        TransportDeltaVerdict.REGRESSION -> "Regression"
        TransportDeltaVerdict.UNCHANGED -> "No change"
        TransportDeltaVerdict.UNKNOWN -> "Change (unknown direction)"
        TransportDeltaVerdict.ONLY_IN_BASELINE -> "Only in A"
        TransportDeltaVerdict.ONLY_IN_CANDIDATE -> "Only in B"
    }

/**
 * Report-level integer delta (counts, byte totals and retransmit totals).
 *
 * Optional totals stay `null` when the underlying requests had no value, and [delta] stays `null`
 * whenever either side is `null`; nothing is coerced to zero.
 */
data class TransportCountDelta(
    val name: String,
    val baseline: Long?,
    val candidate: Long?,
    val delta: Long?,
    val direction: TransportDirection,
    val verdict: TransportDeltaVerdict
)

/**
 * Report-level timing delta (`max_import_ms` / `avg_import_ms`), in milliseconds.
 *
 * A side stays `null` when no request carried `import_ms`, so an empty report does not look like
 * a zero-millisecond import.
 */
data class TransportDurationDelta(
    val name: String,
    val baseline: Double?,
    val candidate: Double?,
    val delta: Double?,
    val direction: TransportDirection,
    val verdict: TransportDeltaVerdict
)

/**
 * Named phase delta keyed by [name]. Milliseconds and percentages come from
 * [TransportBudget.slices], so negative phases are clamped exactly as the budget view clamps them.
 * A phase present on only one side keeps the missing side `null`.
 */
@Suppress("LongParameterList")
data class TransportPhaseDelta(
    val name: String,
    val baselineMs: Long?,
    val candidateMs: Long?,
    val msDelta: Long?,
    val baselinePercent: Double?,
    val candidatePercent: Double?,
    val percentDelta: Double?,
    val direction: TransportDirection,
    val verdict: TransportDeltaVerdict
)

/** Identity of a request row: repeated ids are matched by 1-based [occurrence]. */
data class TransportRequestKey(val id: String, val occurrence: Int = 1) {
    /** Display label: the bare id for the first occurrence, `id#2` for later duplicates. */
    val label: String = if (occurrence <= 1) id else "$id#$occurrence"
}

/**
 * Per-request delta keyed by [key]. Every field delta is `null` when either side lacks the field
 * (or when the request exists on only one side); only parser-defaulted fields such as
 * `retransmits` are always present on both sides.
 */
@Suppress("LongParameterList")
data class TransportRequestDelta(
    val key: TransportRequestKey,
    val baseline: TransportRequest?,
    val candidate: TransportRequest?,
    val kvBytesDelta: Long?,
    val creditsDelta: Long?,
    val importedTokensDelta: Long?,
    val retransmitsDelta: Long?,
    val retransmittedChunksDelta: Long?,
    val chunksTotalDelta: Long?,
    val importMsDelta: Long?,
    val firstTokenMsDelta: Long?,
    val logLineDelta: Long?,
    val verdict: TransportDeltaVerdict
)

/** Complete result of [TransportComparison.compare]; all lists are deterministic and ordered. */
data class TransportComparisonResult(
    val countDeltas: List<TransportCountDelta>,
    val durationDeltas: List<TransportDurationDelta>,
    val phaseDeltas: List<TransportPhaseDelta>,
    val requestDeltas: List<TransportRequestDelta>,
    val warnings: List<String>,
    val baselineLabel: String? = null,
    val candidateLabel: String? = null
) {
    val countDeltaByName: Map<String, TransportCountDelta> = countDeltas.associateBy { it.name }
    val durationDeltaByName: Map<String, TransportDurationDelta> = durationDeltas.associateBy { it.name }
    val phaseDeltaByName: Map<String, TransportPhaseDelta> = phaseDeltas.associateBy { it.name }
    val requestDeltaByKey: Map<TransportRequestKey, TransportRequestDelta> =
        requestDeltas.associateBy { it.key }

    /** Stable one-line summary over every scalar, phase and request delta plus warnings. */
    fun summaryLine(): String {
        val verdicts = countDeltas.map { it.verdict } +
            durationDeltas.map { it.verdict } +
            phaseDeltas.map { it.verdict } +
            requestDeltas.map { it.verdict }
        val regressions = verdicts.count { it == TransportDeltaVerdict.REGRESSION }
        val improvements = verdicts.count { it == TransportDeltaVerdict.IMPROVEMENT }
        val onlyBaseline = verdicts.count { it == TransportDeltaVerdict.ONLY_IN_BASELINE }
        val onlyCandidate = verdicts.count { it == TransportDeltaVerdict.ONLY_IN_CANDIDATE }
        return "${verdicts.size} delta(s) · $regressions regression(s) · $improvements improvement(s) · " +
            "$onlyBaseline only in A · $onlyCandidate only in B · ${warnings.size} warning(s)"
    }
}

/** Pure A/B comparison of two parsed transport reports: no Swing, no services, no I/O. */
object TransportComparison {

    /**
     * Compares [baseline] (A) against [candidate] (B).
     *
     * Nullable request fields never become zero: a missing value yields a `null` delta and a
     * null-safe verdict. Counters and `retransmits` are non-null in the report contract because
     * the parser substitutes `0`; those are compared as-is.
     */
    fun compare(
        baseline: TransportReport,
        candidate: TransportReport,
        baselineLabel: String? = null,
        candidateLabel: String? = null
    ): TransportComparisonResult = TransportComparisonResult(
        countDeltas = countDeltasFor(baseline, candidate),
        durationDeltas = durationDeltasFor(baseline, candidate),
        phaseDeltas = phaseDeltasFor(baseline, candidate),
        requestDeltas = requestDeltasFor(baseline, candidate),
        warnings = warningsFor(baseline, candidate),
        baselineLabel = baselineLabel,
        candidateLabel = candidateLabel
    )

    private fun <T : Comparable<T>> verdictFor(
        baseline: T?,
        candidate: T?,
        direction: TransportDirection
    ): TransportDeltaVerdict = when {
        baseline == null && candidate == null -> TransportDeltaVerdict.UNCHANGED
        baseline == null -> TransportDeltaVerdict.ONLY_IN_CANDIDATE
        candidate == null -> TransportDeltaVerdict.ONLY_IN_BASELINE
        candidate == baseline -> TransportDeltaVerdict.UNCHANGED
        direction == TransportDirection.NEUTRAL -> TransportDeltaVerdict.UNKNOWN
        (candidate > baseline) == (direction == TransportDirection.HIGHER_IS_BETTER) ->
            TransportDeltaVerdict.IMPROVEMENT
        else -> TransportDeltaVerdict.REGRESSION
    }

    private fun countDeltasFor(
        baseline: TransportReport,
        candidate: TransportReport
    ): List<TransportCountDelta> {
        val totalKv = { report: TransportReport ->
            val values = report.requests.mapNotNull { it.kvBytes }
            if (values.isEmpty()) null else values.sum()
        }
        val totalRetransmits = { report: TransportReport ->
            report.requests.sumOf { it.retransmits.toLong() }
        }
        val delta: (String, Long?, Long?, TransportDirection) -> TransportCountDelta =
            { name, base, cand, direction ->
                TransportCountDelta(
                    name = name,
                    baseline = base,
                    candidate = cand,
                    delta = if (base != null && cand != null) cand - base else null,
                    direction = direction,
                    verdict = verdictFor(base, cand, direction)
                )
            }
        return listOf(
            delta(
                "requests",
                baseline.counters.requests.toLong(),
                candidate.counters.requests.toLong(),
                TransportDirection.NEUTRAL
            ),
            delta(
                "lines_matched",
                baseline.counters.linesMatched,
                candidate.counters.linesMatched,
                TransportDirection.NEUTRAL
            ),
            delta(
                "lines_unmatched",
                baseline.counters.linesUnmatched,
                candidate.counters.linesUnmatched,
                TransportDirection.LOWER_IS_BETTER
            ),
            delta(
                "total_kv_bytes",
                totalKv(baseline),
                totalKv(candidate),
                TransportDirection.NEUTRAL
            ),
            delta(
                "total_retransmits",
                totalRetransmits(baseline),
                totalRetransmits(candidate),
                TransportDirection.LOWER_IS_BETTER
            )
        )
    }

    private fun durationDeltasFor(
        baseline: TransportReport,
        candidate: TransportReport
    ): List<TransportDurationDelta> {
        val importValues = { report: TransportReport -> report.requests.mapNotNull { it.importMs } }
        val maxImport = { values: List<Long> -> values.maxOrNull()?.toDouble() }
        val avgImport = { values: List<Long> -> values.takeIf { it.isNotEmpty() }?.average() }
        val baseValues = importValues(baseline)
        val candidateValues = importValues(candidate)
        val delta = { name: String, base: Double?, cand: Double? ->
            TransportDurationDelta(
                name = name,
                baseline = base,
                candidate = cand,
                delta = if (base != null && cand != null) cand - base else null,
                direction = TransportDirection.LOWER_IS_BETTER,
                verdict = verdictFor(base, cand, TransportDirection.LOWER_IS_BETTER)
            )
        }
        return listOf(
            delta("max_import_ms", maxImport(baseValues), maxImport(candidateValues)),
            delta("avg_import_ms", avgImport(baseValues), avgImport(candidateValues))
        )
    }

    private fun phaseDeltasFor(
        baseline: TransportReport,
        candidate: TransportReport
    ): List<TransportPhaseDelta> {
        val baseSlices = TransportBudget.slices(baseline.phases).associateBy { it.name }
        val candidateSlices = TransportBudget.slices(candidate.phases).associateBy { it.name }
        val names = (baseSlices.keys + candidateSlices.keys).distinct().sorted()
        return names.map { name ->
            val base = baseSlices[name]
            val cand = candidateSlices[name]
            val baseMs = base?.ms
            val candMs = cand?.ms
            val basePercent = base?.percent
            val candPercent = cand?.percent
            TransportPhaseDelta(
                name = name,
                baselineMs = baseMs,
                candidateMs = candMs,
                msDelta = if (baseMs != null && candMs != null) candMs - baseMs else null,
                baselinePercent = basePercent,
                candidatePercent = candPercent,
                percentDelta = if (basePercent != null && candPercent != null) {
                    candPercent - basePercent
                } else {
                    null
                },
                direction = TransportDirection.LOWER_IS_BETTER,
                verdict = verdictFor(baseMs, candMs, TransportDirection.LOWER_IS_BETTER)
            )
        }
    }

    private fun indexRequests(report: TransportReport): Map<TransportRequestKey, TransportRequest> {
        val occurrences = mutableMapOf<String, Int>()
        val indexed = LinkedHashMap<TransportRequestKey, TransportRequest>()
        for (request in report.requests) {
            val occurrence = (occurrences[request.id] ?: 0) + 1
            occurrences[request.id] = occurrence
            indexed[TransportRequestKey(request.id, occurrence)] = request
        }
        return indexed
    }

    private fun requestDeltasFor(
        baseline: TransportReport,
        candidate: TransportReport
    ): List<TransportRequestDelta> {
        val baseIndex = indexRequests(baseline)
        val candIndex = indexRequests(candidate)
        val keys = (baseIndex.keys + candIndex.keys).distinct()
            .sortedWith(compareBy<TransportRequestKey> { it.id }.thenBy { it.occurrence })
        return keys.map { key -> requestDelta(key, baseIndex[key], candIndex[key]) }
    }

    private fun requestDelta(
        key: TransportRequestKey,
        base: TransportRequest?,
        cand: TransportRequest?
    ): TransportRequestDelta {
        val diff = { a: Long?, b: Long? -> if (a != null && b != null) b - a else null }
        val differs = { a: Any?, b: Any? -> (a != null) != (b != null) }
        val kvBytes = diff(base?.kvBytes, cand?.kvBytes)
        val credits = diff(base?.credits?.toLong(), cand?.credits?.toLong())
        val importedTokens = diff(base?.importedTokens?.toLong(), cand?.importedTokens?.toLong())
        val retransmits = diff(base?.retransmits?.toLong(), cand?.retransmits?.toLong())
        val chunks = diff(
            base?.retransmittedChunks?.size?.toLong(),
            cand?.retransmittedChunks?.size?.toLong()
        )
        val chunksTotal = diff(base?.chunksTotal?.toLong(), cand?.chunksTotal?.toLong())
        val importMs = diff(base?.importMs, cand?.importMs)
        val firstTokenMs = diff(base?.firstTokenMs, cand?.firstTokenMs)
        val logLine = diff(base?.logLine?.toLong(), cand?.logLine?.toLong())
        val availabilityChanged = listOf(
            differs(base?.kvBytes, cand?.kvBytes),
            differs(base?.credits, cand?.credits),
            differs(base?.importedTokens, cand?.importedTokens),
            differs(base?.chunksTotal, cand?.chunksTotal),
            differs(base?.importMs, cand?.importMs),
            differs(base?.firstTokenMs, cand?.firstTokenMs)
        ).any { it }
        val lowerDeltas = listOfNotNull(retransmits, chunks, importMs, firstTokenMs)
        val neutralDeltas = listOfNotNull(kvBytes, credits, importedTokens, chunksTotal, logLine)
        return TransportRequestDelta(
            key = key,
            baseline = base,
            candidate = cand,
            kvBytesDelta = kvBytes,
            creditsDelta = credits,
            importedTokensDelta = importedTokens,
            retransmitsDelta = retransmits,
            retransmittedChunksDelta = chunks,
            chunksTotalDelta = chunksTotal,
            importMsDelta = importMs,
            firstTokenMsDelta = firstTokenMs,
            logLineDelta = logLine,
            verdict = requestVerdict(base, cand, lowerDeltas, neutralDeltas, availabilityChanged)
        )
    }

    private fun requestVerdict(
        base: TransportRequest?,
        cand: TransportRequest?,
        lowerDeltas: List<Long>,
        neutralDeltas: List<Long>,
        availabilityChanged: Boolean
    ): TransportDeltaVerdict = when {
        base == null && cand == null -> TransportDeltaVerdict.UNCHANGED
        base == null -> TransportDeltaVerdict.ONLY_IN_CANDIDATE
        cand == null -> TransportDeltaVerdict.ONLY_IN_BASELINE
        lowerDeltas.any { it > 0L } -> TransportDeltaVerdict.REGRESSION
        lowerDeltas.any { it < 0L } -> TransportDeltaVerdict.IMPROVEMENT
        availabilityChanged || neutralDeltas.any { it != 0L } -> TransportDeltaVerdict.UNKNOWN
        else -> TransportDeltaVerdict.UNCHANGED
    }

    private fun warningsFor(
        baseline: TransportReport,
        candidate: TransportReport
    ): List<String> {
        val warnings = mutableListOf<String>()
        val baseTimestamp = baseline.evidence.timestamp
        val candTimestamp = candidate.evidence.timestamp
        if (baseTimestamp != candTimestamp) {
            warnings += "timestamp mode differs (A=$baseTimestamp, B=$candTimestamp)"
        }
        if (baseline.source != candidate.source) {
            val baseSource = baseline.source ?: "(none)"
            val candSource = candidate.source ?: "(none)"
            warnings += "source differs (A=$baseSource, B=$candSource)"
        }
        for ((side, report) in listOf("A" to baseline, "B" to candidate)) {
            val duplicates = report.requests.groupBy { it.id }
                .filterValues { it.size > 1 }
                .toSortedMap()
            for ((id, requests) in duplicates) {
                warnings += "duplicate request id '$id' in $side (${requests.size} occurrences)"
            }
        }
        return warnings
    }
}
