package com.gpudev.profiler.model

import kotlin.math.abs

/** Whether a metric value going up or down is desirable. */
enum class MetricDirection { LOWER_IS_BETTER, HIGHER_IS_BETTER, UNKNOWN }

/** Human-readable direction, shared by the delta table and its exports. */
val MetricDirection.label: String
    get() = when (this) {
        MetricDirection.LOWER_IS_BETTER -> "lower is better"
        MetricDirection.HIGHER_IS_BETTER -> "higher is better"
        MetricDirection.UNKNOWN -> "unknown"
    }

/**
 * Explicit, ordered rule set mapping an NCU metric name (or unit) to a [MetricDirection].
 *
 * Rules are matched case-insensitively in this order:
 * 1. "higher is better" name tokens, so `sm__throughput.avg.pct_of_peak_sustained_elapsed`
 *    is a utilization metric even though it also contains `elapsed`;
 * 2. "lower is better" name tokens;
 * 3. unit fallbacks (`%` is treated as a utilization percentage, time units as durations).
 *
 * Anything that matches no rule stays [MetricDirection.UNKNOWN]; the comparison never guesses.
 */
object MetricDirections {
    private val higherIsBetter = listOf(
        "occupancy", "throughput", "utilization", "utilisation", "hit_rate", "hitrate",
        "bandwidth", "efficiency", "pct_of_peak", "speedup", "flops", "ipc", "achieved"
    )
    private val lowerIsBetter = listOf(
        "duration", "elapsed", "cycles", "latency", "time", "stall", "replay", "overhead", "miss"
    )
    private val durationUnits = setOf(
        "ns", "nsecond", "us", "usecond", "ms", "msecond", "second", "cycle", "cycles"
    )

    fun directionFor(metricName: String, unit: String): MetricDirection {
        val name = metricName.lowercase()
        if (higherIsBetter.any(name::contains)) return MetricDirection.HIGHER_IS_BETTER
        if (lowerIsBetter.any(name::contains)) return MetricDirection.LOWER_IS_BETTER
        val normalizedUnit = unit.trim().lowercase()
        if (normalizedUnit == "%") return MetricDirection.HIGHER_IS_BETTER
        if (normalizedUnit in durationUnits) return MetricDirection.LOWER_IS_BETTER
        return MetricDirection.UNKNOWN
    }
}

/** Matching key for an NCU metric row; kernel-wide aggregates have a null kernel name. */
data class NcuMetricKey(val kernelName: String?, val metricName: String) {
    val kernelLabel: String
        get() = kernelName?.takeIf(String::isNotBlank) ?: "(kernel-wide)"
}

/** How a metric changed between the baseline (A) and the candidate (B) report. */
enum class NcuDeltaVerdict {
    IMPROVEMENT,
    REGRESSION,
    UNCHANGED,
    /** The value changed, but the metric has no known direction, so we do not judge it. */
    UNKNOWN,
    ONLY_IN_BASELINE,
    ONLY_IN_CANDIDATE
}

/** Human-readable verdict, shared by the delta table, its exports and their summaries. */
val NcuDeltaVerdict.label: String
    get() = when (this) {
        NcuDeltaVerdict.IMPROVEMENT -> "Improvement"
        NcuDeltaVerdict.REGRESSION -> "Regression"
        NcuDeltaVerdict.UNCHANGED -> "No change"
        NcuDeltaVerdict.UNKNOWN -> "Change (unknown direction)"
        NcuDeltaVerdict.ONLY_IN_BASELINE -> "Only in A"
        NcuDeltaVerdict.ONLY_IN_CANDIDATE -> "Only in B"
    }

/** One matched (or one-sided) metric row with its A/B values and deltas. */
data class NcuMetricDelta(
    val key: NcuMetricKey,
    val baselineValue: Double?,
    val candidateValue: Double?,
    val unit: String,
    val direction: MetricDirection,
    val verdict: NcuDeltaVerdict
) {
    /** Absolute change `B - A`; null when a side is missing. */
    val absoluteDelta: Double? =
        if (baselineValue != null && candidateValue != null) candidateValue - baselineValue else null

    /** Relative change `(B - A) / |A|`; null when a side is missing or the baseline is zero. */
    val relativeDelta: Double? =
        baselineValue?.takeIf { it != 0.0 }?.let { baseline -> absoluteDelta?.div(abs(baseline)) }

    /** Sorting weight: relative change when computable, 0 for one-sided rows. */
    val impact: Double = relativeDelta?.let(::abs) ?: 0.0
}

/** Per-kernel roll-up of a comparison. */
data class NcuKernelSummary(
    val kernelName: String?,
    val metricCount: Int,
    val improvementCount: Int,
    val regressionCount: Int,
    val onlyInBaselineCount: Int,
    val onlyInCandidateCount: Int
) {
    val kernelLabel: String
        get() = kernelName?.takeIf(String::isNotBlank) ?: "(kernel-wide)"
}

/** Result of comparing two sets of NCU kernel metrics. */
data class NcuComparisonResult(
    val deltas: List<NcuMetricDelta>,
    val baselineLabel: String? = null,
    val candidateLabel: String? = null
) {
    val improvements: List<NcuMetricDelta> = deltas.filter { it.verdict == NcuDeltaVerdict.IMPROVEMENT }
    val regressions: List<NcuMetricDelta> = deltas.filter { it.verdict == NcuDeltaVerdict.REGRESSION }
    val onlyInBaseline: List<NcuMetricDelta> = deltas.filter { it.verdict == NcuDeltaVerdict.ONLY_IN_BASELINE }
    val onlyInCandidate: List<NcuMetricDelta> = deltas.filter { it.verdict == NcuDeltaVerdict.ONLY_IN_CANDIDATE }

    /** Largest changes first; ties fall back to absolute change, then kernel and metric name. */
    val sortedByImpact: List<NcuMetricDelta> = deltas.sortedWith(NcuDeltaOrder.byImpactDescending)

    val kernelSummaries: List<NcuKernelSummary> = deltas.groupBy { it.key.kernelName }
        .map { (kernelName, rows) ->
            NcuKernelSummary(
                kernelName = kernelName,
                metricCount = rows.size,
                improvementCount = rows.count { it.verdict == NcuDeltaVerdict.IMPROVEMENT },
                regressionCount = rows.count { it.verdict == NcuDeltaVerdict.REGRESSION },
                onlyInBaselineCount = rows.count { it.verdict == NcuDeltaVerdict.ONLY_IN_BASELINE },
                onlyInCandidateCount = rows.count { it.verdict == NcuDeltaVerdict.ONLY_IN_CANDIDATE }
            )
        }
        .sortedWith(compareBy<NcuKernelSummary> { it.kernelName.orEmpty() }.thenBy { it.kernelLabel })

    fun summaryLine(): String =
        "${deltas.size} metric(s) · ${regressions.size} regression(s) · ${improvements.size} improvement(s) · " +
            "${onlyInBaseline.size} only in A · ${onlyInCandidate.size} only in B"
}

/** Sort order plus the matching algorithm for two NCU metric sets. */
object NcuComparison {
    fun compare(
        baseline: List<ReportMetric>,
        candidate: List<ReportMetric>,
        baselineLabel: String? = null,
        candidateLabel: String? = null
    ): NcuComparisonResult {
        val baselineIndex = index(baseline)
        val candidateIndex = index(candidate)
        val keys = (baselineIndex.keys + candidateIndex.keys).distinct()
            .sortedWith(compareBy({ it.kernelName.orEmpty() }, NcuMetricKey::metricName))
        val deltas = keys.map { key ->
            val base = baselineIndex[key]
            val cand = candidateIndex[key]
            val unit = cand?.unit ?: base?.unit.orEmpty()
            val direction = MetricDirections.directionFor(key.metricName, unit)
            NcuMetricDelta(
                key = key,
                baselineValue = base?.value,
                candidateValue = cand?.value,
                unit = unit,
                direction = direction,
                verdict = verdictFor(base?.value, cand?.value, direction)
            )
        }
        return NcuComparisonResult(deltas, baselineLabel, candidateLabel)
    }

    /**
     * Duplicate `(kernelName, metricName)` rows (for example repeated launches of the same kernel)
     * collapse into a single value: `.sum`-style metrics are summed, everything else is averaged.
     */
    private fun index(metrics: List<ReportMetric>): Map<NcuMetricKey, IndexedValue> =
        metrics.groupBy { NcuMetricKey(it.kernelName, it.name) }.mapValues { (key, rows) ->
            IndexedValue(
                value = aggregate(key.metricName, rows.map(ReportMetric::value)),
                unit = rows.first().unit
            )
        }

    private fun aggregate(metricName: String, values: List<Double>): Double = when {
        values.size == 1 -> values.single()
        metricName.lowercase().contains(".sum") -> values.sum()
        else -> values.average()
    }

    private fun verdictFor(
        baselineValue: Double?,
        candidateValue: Double?,
        direction: MetricDirection
    ): NcuDeltaVerdict = when {
        baselineValue == null && candidateValue == null -> NcuDeltaVerdict.UNCHANGED
        baselineValue == null -> NcuDeltaVerdict.ONLY_IN_CANDIDATE
        candidateValue == null -> NcuDeltaVerdict.ONLY_IN_BASELINE
        candidateValue == baselineValue -> NcuDeltaVerdict.UNCHANGED
        direction == MetricDirection.UNKNOWN -> NcuDeltaVerdict.UNKNOWN
        (candidateValue > baselineValue) == (direction == MetricDirection.HIGHER_IS_BETTER) ->
            NcuDeltaVerdict.IMPROVEMENT
        else -> NcuDeltaVerdict.REGRESSION
    }

    private data class IndexedValue(val value: Double, val unit: String)
}

/** Delta table sort orders. */
object NcuDeltaOrder {
    val byImpactDescending: Comparator<NcuMetricDelta> =
        compareByDescending<NcuMetricDelta> { it.impact }
            .thenByDescending { it.absoluteDelta?.let(::abs) ?: 0.0 }
            .thenBy { it.key.kernelName.orEmpty() }
            .thenBy { it.key.metricName }
}
