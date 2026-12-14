/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.model.NsysReportModel

/**
 * Busy/idle GPU summary derived from real NSYS report events.
 *
 * This is pure model-layer arithmetic (no Swing, no IDE services). It never invents data: when the
 * report has no GPU work events, the summary is empty/zero and [windowNs] is `null`.
 */
data class NsysBubbleSummary(
    /** Inclusive nanosecond window spanning all considered GPU work, or `null` when none exists. */
    val windowNs: LongRange?,
    /** Merged inclusive busy nanosecond ranges (GPU work only), clipped to [windowNs]. */
    val busyRangesNs: List<LongRange>,
    /** Inclusive idle nanosecond gaps inside [windowNs], as computed by [TransportBubbles.gaps]. */
    val gapRangesNs: List<LongRange>,
    /** Total busy time in milliseconds, derived from [busyRangesNs]. */
    val gpuBusyMs: Double,
    /** Total gap time in milliseconds, derived from [gapRangesNs]. */
    val gpuGapMs: Double,
    /**
     * Fraction of the window that is idle: `gpuGapMs / windowMs`.
     *
     * `0.0` when there is no window (no GPU work events) so callers never see NaN.
     */
    val bubbleRatio: Double
)

/**
 * Derives GPU-busy "bubbles" from an [NsysReportModel].
 *
 * Window definition (explicit): the inclusive nanosecond range from the minimum [NsysEvent.startNs]
 * to `max(endNs) - 1` across considered GPU work events. Considered events are those whose kind is
 * [NsysEventKind.GPU_WORK], [NsysEventKind.KERNEL], or [NsysEventKind.MEMCPY] and that have a
 * positive duration (`endNs > startNs`). API-only rows, zero-duration rows, and negative-duration
 * rows (`endNs < startNs`) are excluded because they are not valid GPU execution.
 *
 * Extreme-value semantics: inclusive lengths and their totals saturate at [Long.MAX_VALUE] instead
 * of wrapping negative. Inverted or empty windows are treated as absent (`null` in summaries), and
 * all reported milliseconds/ratios stay finite and non-negative.
 */
object NsysTransportBridge {

    private val GPU_WORK_KINDS: Set<NsysEventKind> = setOf(
        NsysEventKind.GPU_WORK,
        NsysEventKind.KERNEL,
        NsysEventKind.MEMCPY
    )

    /** True when the event represents actual GPU work (not an API launch row). */
    fun isGpuWork(event: NsysEvent): Boolean = event.kind in GPU_WORK_KINDS && event.endNs > event.startNs

    /**
     * Inclusive busy nanosecond ranges for GPU work events, merged and sorted.
     *
     * Returns an empty list when the report contains no considered GPU work.
     */
    fun busyRangesNs(report: NsysReportModel): List<LongRange> {
        val ranges = report.events.mapNotNull { event -> toInclusiveRange(event) }
        return mergeRanges(ranges)
    }

    /**
     * Explicit window: min start to max end (inclusive) of considered GPU work events.
     *
     * Returns `null` when there are no considered GPU work events.
     */
    fun windowNs(report: NsysReportModel): LongRange? {
        var minStart: Long? = null
        var maxEndExclusive: Long? = null
        for (event in report.events) {
            if (!isGpuWork(event)) continue
            minStart = minStart?.coerceAtMost(event.startNs) ?: event.startNs
            maxEndExclusive = maxEndExclusive?.coerceAtLeast(event.endNs) ?: event.endNs
        }
        val start = minStart
        val endExclusive = maxEndExclusive
        if (start == null || endExclusive == null || endExclusive <= start) return null
        val inclusiveLast = inclusiveLastFromExclusive(endExclusive)
        if (inclusiveLast == null || inclusiveLast < start) return null
        return start..inclusiveLast
    }

    /**
     * Computes idle gaps inside [window] not covered by [busyRangesNs].
     *
     * Delegates to [TransportBubbles.gaps], which merges overlaps/adjacent ranges and clips to the
     * window. Returns an empty list for a `null` or empty window.
     */
    fun gapRangesNs(window: LongRange?, busyRangesNs: List<LongRange>): List<LongRange> {
        if (window == null || window.isEmpty()) return emptyList()
        return TransportBubbles.gaps(window, busyRangesNs)
    }

    /**
     * Builds a [NsysBubbleSummary] from real report data.
     *
     * If [window] is omitted, it is derived with [windowNs] (min..max of considered GPU work). When
     * there are no GPU work events the result has `windowNs == null`, empty ranges, and zero totals.
     */
    fun summarize(report: NsysReportModel, window: LongRange? = windowNs(report)): NsysBubbleSummary {
        val effectiveWindow = window?.takeUnless { it.isEmpty() }
        val busy = if (effectiveWindow == null) emptyList() else mergeRanges(
            report.events.mapNotNull { event -> toInclusiveRange(event) }
                .mapNotNull { clip(it, effectiveWindow) }
        )
        val gaps = gapRangesNs(effectiveWindow, busy)
        val busyNs = totalInclusiveNs(busy)
        val gapNs = totalInclusiveNs(gaps)
        val windowNsValue = effectiveWindow
        val windowMs = if (windowNsValue == null) 0.0 else inclusiveLengthNs(windowNsValue) / NS_PER_MS
        val busyMs = busyNs / NS_PER_MS
        val gapMs = gapNs / NS_PER_MS
        val ratio = if (windowMs == 0.0) 0.0 else gapMs / windowMs
        return NsysBubbleSummary(
            windowNs = windowNsValue,
            busyRangesNs = busy,
            gapRangesNs = gaps,
            gpuBusyMs = busyMs,
            gpuGapMs = gapMs,
            bubbleRatio = ratio
        )
    }

    /**
     * Inclusive length in nanoseconds; empty range contributes 0.
     *
     * Saturates at [Long.MAX_VALUE] when the span exceeds it (`Long.MIN_VALUE..Long.MAX_VALUE`),
     * so callers never observe a wrapped negative length.
     */
    fun inclusiveLengthNs(range: LongRange): Long {
        if (range.isEmpty()) return 0L
        val spanMinusOne = range.last - range.first
        if (spanMinusOne < 0L || spanMinusOne == Long.MAX_VALUE) return Long.MAX_VALUE
        return spanMinusOne + 1L
    }

    /**
     * Sum of inclusive nanosecond lengths (ranges are expected non-overlapping, e.g. gaps/merged
     * busy). Saturates at [Long.MAX_VALUE] instead of overflowing negative.
     */
    fun totalInclusiveNs(ranges: List<LongRange>): Long {
        var total = 0L
        for (range in ranges) {
            val length = inclusiveLengthNs(range)
            if (length > Long.MAX_VALUE - total) return Long.MAX_VALUE
            total += length
        }
        return total
    }

    private fun toInclusiveRange(event: NsysEvent): LongRange? {
        if (!isGpuWork(event)) return null
        // endNs is exclusive in effect (duration = end-start); convert to inclusive nanoseconds.
        val inclusiveLast = inclusiveLastFromExclusive(event.endNs) ?: return null
        return if (inclusiveLast >= event.startNs) event.startNs..inclusiveLast else null
    }

    private fun inclusiveLastFromExclusive(endExclusive: Long): Long? =
        if (endExclusive == Long.MIN_VALUE) null else endExclusive - 1L

    private fun clip(range: LongRange, window: LongRange): LongRange? {
        if (range.isEmpty()) return null
        val start = maxOf(range.first, window.first)
        val end = minOf(range.last, window.last)
        return if (start <= end) start..end else null
    }

    private fun mergeRanges(ranges: List<LongRange>): List<LongRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.filterNot { it.isEmpty() }.sortedBy { it.first }
        if (sorted.isEmpty()) return emptyList()
        val merged = mutableListOf<LongRange>()
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last == null || !touchesOrOverlaps(last, range)) {
                merged += range
            } else if (range.last > last.last) {
                merged[merged.lastIndex] = last.first..range.last
            }
        }
        return merged
    }

    private fun touchesOrOverlaps(earlier: LongRange, later: LongRange): Boolean =
        later.first <= earlier.last ||
            (earlier.last != Long.MAX_VALUE && later.first == earlier.last + 1L)

    private const val NS_PER_MS: Double = 1_000_000.0
}
