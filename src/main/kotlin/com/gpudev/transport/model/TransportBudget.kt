/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

/** One phase of the transport budget with its share of the total. */
data class BudgetSlice(val name: String, val ms: Long, val percent: Double)

/**
 * Pure arithmetic behind the transport budget view: no Swing, no services, no I/O.
 *
 * Negative durations are treated as `0` in [slices] (clamped, not kept): a log that reports a
 * nonsense negative phase must not paint a negative slice, and a negative total must never leak
 * into a division. [BudgetSlice.ms] is therefore the *effective* contribution, which can differ
 * from the raw [TransportPhase.ms]; the slices always sum to the total used for [BudgetSlice.percent].
 * When that clamped total is `0`, every percent is `0.0` (never `NaN`, never a division by zero).
 *
 * Percentages are unrounded shares in the `0.0..100.0` band; formatting is the view's job.
 * The total saturates at [Long.MAX_VALUE] instead of overflowing.
 *
 * [dominant] deliberately compares the raw durations (it answers "which phase is largest in the
 * report"), so a negative phase can only win when every phase is negative; ties keep the first.
 */
object TransportBudget {

    /** Percent is share of the sum of phases; empty input -> empty list, never a division by zero. */
    fun slices(phases: List<TransportPhase>): List<BudgetSlice> {
        if (phases.isEmpty()) return emptyList()
        val effective = phases.map { it.ms.coerceAtLeast(0L) }
        val total = saturatingSum(effective)
        return phases.mapIndexed { index, phase ->
            val ms = effective[index]
            val percent = if (total == 0L) 0.0 else ms * 100.0 / total.toDouble()
            BudgetSlice(phase.name, ms, percent)
        }
    }

    /** Highest single phase, or null for an empty list. */
    fun dominant(phases: List<TransportPhase>): TransportPhase? {
        var best: TransportPhase? = null
        for (phase in phases) {
            if (best == null || phase.ms > best.ms) best = phase
        }
        return best
    }

    /**
     * Human-readable duration.
     *
     * Exact rules:
     * - negative -> `"-X ms"` (raw magnitude in milliseconds, e.g. `-5 ms`, `-1240 ms`);
     * - `0..999` -> `"N ms"`;
     * - `1000..59999` -> seconds, truncated (never rounded) to two decimals with trailing zeros
     *   and a trailing dot trimmed: `1000 -> "1 s"`, `1240 -> "1.24 s"`, `59999 -> "59.99 s"`;
     * - `>= 60000` -> `"M m SS s"` with seconds zero-padded to two digits; minutes are not rolled
     *   into hours: `60000 -> "1 m 00 s"`, `61000 -> "1 m 01 s"`, `3600000 -> "60 m 00 s"`.
     */
    fun formatMs(ms: Long): String {
        if (ms < 0L) return "-" + ms.toString().removePrefix("-") + " ms"
        if (ms < 1000L) return "$ms ms"
        if (ms < 60_000L) return formatSeconds(ms)
        return formatMinutes(ms)
    }

    private fun formatSeconds(ms: Long): String {
        val hundredths = ms / 10L
        val whole = hundredths / 100L
        val fraction = (hundredths % 100L).toInt()
        return when {
            fraction == 0 -> "$whole s"
            fraction % 10 == 0 -> "$whole.${fraction / 10} s"
            else -> "$whole.${fraction.toString().padStart(2, '0')} s"
        }
    }

    private fun formatMinutes(ms: Long): String {
        val totalSeconds = ms / 1000L
        val minutes = totalSeconds / 60L
        val seconds = (totalSeconds % 60L).toInt()
        return "$minutes m ${seconds.toString().padStart(2, '0')} s"
    }

    /** Non-negative sum that stops at [Long.MAX_VALUE] instead of wrapping negative. */
    private fun saturatingSum(values: List<Long>): Long {
        var total = 0L
        for (value in values) {
            if (value > Long.MAX_VALUE - total) return Long.MAX_VALUE
            total += value
        }
        return total
    }
}

/**
 * Gap arithmetic for the bubble strip: a [LongRange] is inclusive, so `5..5` is one millisecond
 * and `5..4` is empty.
 *
 * Busy ranges are clipped to the window, empty busy ranges are dropped, and overlapping or
 * merely adjacent ranges (`10..19` and `20..29` touch, they do not leave a one-millisecond hole)
 * are merged before the uncovered parts are computed. Input order is irrelevant; gaps come back
 * ascending and a gap of zero length is omitted, so `gaps` never returns an empty range.
 */
object TransportBubbles {

    /** Parts of [window] not covered by [busy] ranges; unordered input allowed, overlaps merged. */
    fun gaps(window: LongRange, busy: List<LongRange>): List<LongRange> {
        if (window.isEmpty()) return emptyList()
        val covered = merge(busy.mapNotNull { clip(it, window) }.sortedBy { it.first })
        val result = mutableListOf<LongRange>()
        var cursor: Long? = window.first
        for (range in covered) {
            val start = cursor ?: break
            if (start < range.first) result += start until range.first
            cursor = if (range.last == Long.MAX_VALUE) null else range.last + 1
        }
        cursor?.let { if (it <= window.last) result += it..window.last }
        return result
    }

    /**
     * Sum of inclusive lengths (`last - first + 1`), `0` for an empty list. The total saturates at
     * [Long.MAX_VALUE] instead of overflowing, including for ranges spanning more than
     * `Long.MAX_VALUE` milliseconds (`Long.MIN_VALUE..Long.MAX_VALUE`).
     *
     * Ranges are summed exactly as given: an empty range contributes `0`, and overlapping ranges
     * are counted twice, so feed this the output of [gaps].
     */
    fun totalMs(gaps: List<LongRange>): Long {
        var total = 0L
        for (gap in gaps) {
            if (gap.isEmpty()) continue
            val length = saturatingLength(gap)
            if (length > Long.MAX_VALUE - total) return Long.MAX_VALUE
            total += length
        }
        return total
    }

    private fun saturatingLength(gap: LongRange): Long {
        val span = gap.last - gap.first
        return if (span < 0L || span == Long.MAX_VALUE) Long.MAX_VALUE else span + 1L
    }

    private fun clip(range: LongRange, window: LongRange): LongRange? {
        if (range.isEmpty()) return null
        val start = maxOf(range.first, window.first)
        val end = minOf(range.last, window.last)
        return if (start <= end) start..end else null
    }

    private fun merge(ranges: List<LongRange>): List<LongRange> {
        val merged = mutableListOf<LongRange>()
        for (range in ranges) {
            val last = merged.lastOrNull()
            if (last == null || !touches(last, range)) {
                merged += range
            } else if (range.last > last.last) {
                merged[merged.lastIndex] = last.first..range.last
            }
        }
        return merged
    }

    /** Overlapping or exactly adjacent, so `10..19` and `20..29` leave no one-millisecond hole. */
    private fun touches(earlier: LongRange, later: LongRange): Boolean =
        later.first <= earlier.last || later.first == earlier.last + 1
}
