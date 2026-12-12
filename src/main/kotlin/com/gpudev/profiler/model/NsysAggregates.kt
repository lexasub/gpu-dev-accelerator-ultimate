package com.gpudev.profiler.model

import java.util.Locale
import kotlin.math.abs

/**
 * One row of the NSYS kernel aggregate table.
 *
 * Events are grouped by [name] only, as NSYS kernel names are the stable identity users reason
 * about. A name can appear with more than one [NsysEventKind] (for example a CUDA kernel and a
 * Vulkan GPU-work entry sharing a label); [kinds] then lists every kind that contributed and the
 * table renders all of them instead of silently picking one.
 */
data class NsysKernelAggregate(
    val name: String,
    val kinds: List<NsysEventKind>,
    val count: Int,
    val totalNs: Long,
    val averageNs: Double,
    val minNs: Long,
    val maxNs: Long
)

/**
 * Stats for a time range selected on the timeline.
 *
 * An interval counts as selected when `fromNs < toNs` after normalisation; the range is
 * half-open, so an event is included when its **start** time lies in `[fromNs, toNs)`.
 * Full event durations are used, never clipped, so the total stays a sum of real events.
 */
data class NsysSelectionStats(
    val fromNs: Long,
    val toNs: Long,
    val eventCount: Int,
    val totalNs: Long,
    val averageNs: Double,
    val minNs: Long?,
    val maxNs: Long?
) {
    val isEmpty: Boolean get() = eventCount == 0

    companion object {
        fun empty(fromNs: Long, toNs: Long): NsysSelectionStats = NsysSelectionStats(
            fromNs = fromNs,
            toNs = toNs,
            eventCount = 0,
            totalNs = 0,
            averageNs = 0.0,
            minNs = null,
            maxNs = null
        )
    }
}

/**
 * Pure aggregation over [NsysReportModel.events]; no IDE types, so it is unit-testable.
 */
object NsysAggregates {
    /**
     * Kinds treated as GPU work by default: launched kernels and generic GPU queue work
     * (Vulkan compute, queue submissions). API calls and memcpys are excluded unless the
     * caller passes a wider [kinds] set, which keeps "GPU work totals" honest.
     */
    val defaultKinds: Set<NsysEventKind> = setOf(NsysEventKind.KERNEL, NsysEventKind.GPU_WORK)

    /** Every kind present in the model; the default scope of [selectionStats]. */
    val allKinds: Set<NsysEventKind> = NsysEventKind.values().toSet()

    /**
     * Aggregates [events] by name, keeping only [kinds].
     *
     * Ordering: total duration descending, ties broken by name, so the table always leads with
     * whatever consumed the most GPU time. [kinds] defaults to [defaultKinds]; pass
     * `NsysEventKind.values().toSet()` to aggregate every kind.
     */
    fun byName(
        events: List<NsysEvent>,
        kinds: Set<NsysEventKind> = defaultKinds
    ): List<NsysKernelAggregate> =
        events.asSequence()
            .filter { it.kind in kinds }
            .groupBy { it.name }
            .map { (name, rows) ->
                val durations = rows.map(NsysEvent::durationNs)
                NsysKernelAggregate(
                    name = name,
                    kinds = rows.map(NsysEvent::kind).distinct().sortedBy(NsysEventKind::ordinal),
                    count = rows.size,
                    totalNs = durations.sum(),
                    averageNs = durations.average(),
                    minNs = durations.min(),
                    maxNs = durations.max()
                )
            }
            .sortedWith(compareByDescending<NsysKernelAggregate> { it.totalNs }.thenBy { it.name })
            .toList()

    /**
     * Stats for the time range `[fromNs, toNs)` over [events] whose kind is in [kinds].
     *
     * The bounds are normalised (swapped if reversed); a zero-width range selects nothing.
     * Event start, not overlap, decides inclusion, so the numbers are reproducible from the
     * exported rows without a clipping policy. [kinds] defaults to every kind, which preserves
     * the historical "all events" behaviour; pass the active table filter to keep the footer
     * consistent with the aggregate table.
     */
    fun selectionStats(
        events: List<NsysEvent>,
        fromNs: Long,
        toNs: Long,
        kinds: Set<NsysEventKind> = allKinds
    ): NsysSelectionStats {
        val start = minOf(fromNs, toNs)
        val end = maxOf(fromNs, toNs)
        if (start >= end) return NsysSelectionStats.empty(start, end)
        val selected = events.filter { it.kind in kinds && it.startNs in start until end }
        if (selected.isEmpty()) return NsysSelectionStats.empty(start, end)
        val durations = selected.map(NsysEvent::durationNs)
        return NsysSelectionStats(
            fromNs = start,
            toNs = end,
            eventCount = selected.size,
            totalNs = durations.sum(),
            averageNs = durations.average(),
            minNs = durations.min(),
            maxNs = durations.max()
        )
    }

    /**
     * Short description of a kind scope for the table and selection footer: the shared default
     * filter gets a stable phrase, a full scope says so, and anything else is listed explicitly.
     */
    fun scopeLabel(kinds: Set<NsysEventKind>): String = when {
        kinds.containsAll(allKinds) -> "all event kinds"
        kinds == defaultKinds -> "kernel/GPU-work events only"
        kinds.isEmpty() -> "no event kinds"
        else -> kinds.sortedBy(NsysEventKind::ordinal)
            .joinToString(", ") { it.displayName.lowercase() } + " events only"
    }
}

/** Seven-column projection for the NSYS aggregate table. */
object NsysAggregateTableProjection {
    private val columns = listOf("Name", "Kind", "Count", "Total (ns)", "Avg (ns)", "Min (ns)", "Max (ns)")

    val columnCount: Int
        get() = columns.size

    fun columnName(index: Int): String = columns[index]

    fun isNumeric(index: Int): Boolean = index >= 2

    fun valueAt(row: NsysKernelAggregate, column: Int): Any = when (column) {
        0 -> row.name
        1 -> row.kinds.joinToString(", ") { it.displayName }
        2 -> row.count
        3 -> row.totalNs
        4 -> row.averageNs
        5 -> row.minNs
        6 -> row.maxNs
        else -> throw IndexOutOfBoundsException("Unknown NSYS aggregate column: $column")
    }
}

/** Human-readable nanosecond formatting shared by timeline stats and tables. */
object NsysDurationFormat {
    fun humanNs(ns: Long): String {
        val magnitude = abs(ns)
        return when {
            magnitude < 1_000L -> "$ns ns"
            magnitude < 1_000_000L -> String.format(Locale.ROOT, "%.3f μs", ns / 1e3)
            magnitude < 1_000_000_000L -> String.format(Locale.ROOT, "%.3f ms", ns / 1e6)
            else -> String.format(Locale.ROOT, "%.3f s", ns / 1e9)
        }
    }
}
