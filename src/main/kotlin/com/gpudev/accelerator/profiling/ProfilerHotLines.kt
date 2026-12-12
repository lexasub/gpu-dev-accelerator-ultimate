package com.gpudev.accelerator.profiling

/**
 * How repeated values of the *same* metric on one source line are combined.
 *
 * A source line can carry several mapped metrics with the same name, e.g. when the
 * line is shared by more than one kernel or by several NCU launch instances. The
 * choice is explicit (see [ProfilerHotLines.aggregationRule]) so "hotness" has one
 * well-defined meaning per metric instead of an accidental one.
 */
enum class HotLineAggregation {
    /** Total work attributed to the line; used for counters and `.sum` metrics. */
    SUM,

    /** Typical per-sample value; used for ratios, percentages and everything else. */
    AVERAGE
}

/**
 * One ranked source line.
 *
 * [value] is already aggregated with the [HotLineAggregation] rule for [metricName];
 * [sampleCount] records how many mapped metric rows fed that value so callers can
 * tell an average over many kernels from a single observation.
 */
data class HotLineEntry(
    val sourceLine: Int,
    val metricName: String,
    val value: Double,
    val unit: String,
    val kernels: List<String>,
    val sampleCount: Int
)

/**
 * Pure, IDE-free aggregation of mapped NCU metrics into a ranked hot-line list.
 *
 * Only rows with a positive [MappedProfilerMetric.sourceLine] participate: a metric that
 * was never mapped to a source line cannot be ranked per line. Rows are grouped by exactly
 * one metric name, chosen by the caller, so the ranking answers "which lines carry the most
 * of *this* metric?" rather than mixing incompatible units.
 */
object ProfilerHotLines {
    /** Default number of lines shown by the UI. */
    const val DEFAULT_LIMIT: Int = 50

    /**
     * Units that describe accumulated counts. Values in these units are summed when the same
     * metric repeats on one line, matching how NCU reports per-launch counters.
     */
    private val counterUnits = setOf(
        "byte", "bytes", "b", "kb", "mb", "gb",
        "inst", "instruction", "instructions",
        "count", "counts", "sector", "sectors", "request", "requests"
    )

    /**
     * Aggregation rule per metric name, matched case-insensitively:
     * 1. names containing `.sum` are [HotLineAggregation.SUM] (NCU's canonical counter suffix);
     * 2. names whose unit is a counter unit are [HotLineAggregation.SUM];
     * 3. everything else is [HotLineAggregation.AVERAGE].
     *
     * The `.sum` check comes first so `dram__bytes.sum` stays a sum even if the unit is unusual.
     */
    fun aggregationRule(metricName: String, unit: String): HotLineAggregation = when {
        metricName.lowercase().contains(".sum") -> HotLineAggregation.SUM
        unit.trim().lowercase() in counterUnits -> HotLineAggregation.SUM
        else -> HotLineAggregation.AVERAGE
    }

    /** Distinct metric names that have at least one mapped source line, sorted for stable UI order. */
    fun availableMetrics(metrics: List<MappedProfilerMetric>): List<String> =
        metrics.asSequence()
            .filter { it.hasRankableLine() }
            .map { it.metric.metricName }
            .distinct()
            .sorted()
            .toList()

    /**
     * Ranks source lines for [metricName], descending by aggregated value.
     *
     * Ties are broken by ascending source line so equal values produce a deterministic order.
     * A blank/absent [metricName], an empty input or a non-positive [limit] yields an empty list.
     */
    fun rank(
        metrics: List<MappedProfilerMetric>,
        metricName: String?,
        limit: Int = DEFAULT_LIMIT
    ): List<HotLineEntry> {
        val name = metricName?.takeIf(String::isNotBlank) ?: return emptyList()
        val max = limit.coerceAtLeast(0)
        if (max == 0) return emptyList()
        val selected = metrics.filter { it.hasRankableLine() && it.metric.metricName == name }
        if (selected.isEmpty()) return emptyList()
        val rule = aggregationRule(name, selected.first().metric.unit)
        val entries = selected.groupBy { it.sourceLine!! }.map { (line, rows) ->
            val values = rows.map { it.metric.value }
            HotLineEntry(
                sourceLine = line,
                metricName = name,
                value = when (rule) {
                    HotLineAggregation.SUM -> values.sum()
                    HotLineAggregation.AVERAGE -> values.average()
                },
                unit = rows.firstNotNullOfOrNull { it.metric.unit.takeIf(String::isNotBlank) }.orEmpty(),
                kernels = rows.mapNotNull { it.metric.kernelName?.takeIf(String::isNotBlank) }
                    .distinct()
                    .sorted(),
                sampleCount = rows.size
            )
        }
        return entries.sortedWith(
            compareByDescending<HotLineEntry> { it.value }.thenBy { it.sourceLine }
        ).take(max)
    }

    private fun MappedProfilerMetric.hasRankableLine(): Boolean = (sourceLine ?: 0) > 0
}

/** Shared four-column projection used by the hot-line table so column order stays testable. */
object HotLineTableProjection {
    private val columns = listOf("Line", "Metric", "Value", "Kernel")

    val columnCount: Int
        get() = columns.size

    fun columnName(index: Int): String = columns[index]

    fun valueAt(entry: HotLineEntry, column: Int): Any = when (column) {
        0 -> entry.sourceLine
        1 -> entry.metricName
        2 -> entry.value
        3 -> entry.kernels.joinToString(", ")
        else -> throw IndexOutOfBoundsException("Unknown hot-line column: $column")
    }
}
