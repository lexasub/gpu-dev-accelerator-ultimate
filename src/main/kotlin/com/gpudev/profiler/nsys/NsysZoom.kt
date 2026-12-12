/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.nsys

/**
 * Visible time window of the NSYS timeline, in nanoseconds. Half-open: `[fromNs, toNs)`.
 *
 * All timeline geometry (painting, tooltips, hit-testing) works against one of these, so zooming
 * to a range only needs to replace the window; nothing else has to know about zoom state.
 */
data class NsysTimeWindow(val fromNs: Long, val toNs: Long) {
    val spanNs: Long get() = toNs - fromNs

    fun contains(timeNs: Long): Boolean = timeNs >= fromNs && timeNs < toNs

    companion object {
        /** The whole report, i.e. what "reset zoom" restores. */
        fun full(durationNs: Long): NsysTimeWindow =
            NsysTimeWindow(0L, durationNs.coerceAtLeast(NsysZoom.MIN_SPAN_NS))
    }
}

/**
 * Pure zoom-window math for the NSYS timeline. No Swing types, so every transition (zoom to a
 * selected range, wheel zoom, pan, clamp, reset) is unit-tested without a canvas.
 *
 * Invariants of every returned window:
 * - `0 <= fromNs < toNs <= durationNs`
 * - `spanNs >= minSpanNs` (default [MIN_SPAN_NS]), so a window can never collapse to zero width
 *   and make the mapping `time -> x` divide by zero.
 */
object NsysZoom {

    /** Smallest visible span; one nanosecond still maps a single x pixel to a time. */
    const val MIN_SPAN_NS: Long = 1L

    /** Whole-report window; the "Reset zoom" state. */
    fun full(durationNs: Long): NsysTimeWindow = NsysTimeWindow.full(durationNs)

    /**
     * Window covering `[fromNs, toNs)`, normalised and clamped to the report. Returns `null` when
     * the range has no width (or covers no part of the report), so callers can keep the old zoom.
     */
    fun zoomTo(
        durationNs: Long,
        fromNs: Long,
        toNs: Long,
        minSpanNs: Long = MIN_SPAN_NS
    ): NsysTimeWindow? {
        if (durationNs < MIN_SPAN_NS) return null
        val low = minOf(fromNs, toNs).coerceIn(0L, durationNs)
        val high = maxOf(fromNs, toNs).coerceIn(0L, durationNs)
        if (low >= high) return null
        return enforceMinSpan(durationNs, low, high, minSpanNs)
    }

    /**
     * Keeps the time under [anchorFraction] (0 = left edge, 1 = right edge) fixed while the span
     * changes. [factor] > 1 zooms in, < 1 zooms out; the range is clamped to the report.
     */
    fun zoomAround(
        durationNs: Long,
        window: NsysTimeWindow,
        factor: Double,
        anchorFraction: Double = 0.5
    ): NsysTimeWindow {
        val anchor = anchorFraction.coerceIn(0.0, 1.0)
        val span = window.spanNs.toDouble()
        val safeFactor = factor.coerceAtLeast(1e-6)
        val newSpan = (span / safeFactor).toLong()
            .coerceIn(MIN_SPAN_NS, durationNs.coerceAtLeast(MIN_SPAN_NS))
        val anchorTime = window.fromNs + (span * anchor).toLong()
        val start = anchorTime - (newSpan * anchor).toLong()
        return clamp(durationNs, NsysTimeWindow(start, start + newSpan))
    }

    /** Shifts the window by [deltaFraction] of its own span and clamps it to the report. */
    fun pan(durationNs: Long, window: NsysTimeWindow, deltaFraction: Double): NsysTimeWindow {
        val delta = (window.spanNs * deltaFraction).toLong()
        return clamp(durationNs, NsysTimeWindow(window.fromNs + delta, window.toNs + delta))
    }

    /** Coerces any window into the report bounds without changing it when already valid. */
    fun clamp(durationNs: Long, window: NsysTimeWindow): NsysTimeWindow {
        val maxSpan = durationNs.coerceAtLeast(MIN_SPAN_NS)
        val span = (window.toNs - window.fromNs).coerceIn(MIN_SPAN_NS, maxSpan)
        val start = window.fromNs.coerceIn(0L, maxSpan - span)
        return NsysTimeWindow(start, start + span)
    }

    private fun enforceMinSpan(
        durationNs: Long,
        low: Long,
        high: Long,
        minSpanNs: Long
    ): NsysTimeWindow {
        val maxSpan = durationNs.coerceAtLeast(MIN_SPAN_NS)
        val minSpan = minSpanNs.coerceIn(MIN_SPAN_NS, maxSpan)
        val span = high - low
        if (span >= minSpan) return NsysTimeWindow(low, high)
        val center = low + span / 2
        val start = (center - minSpan / 2).coerceIn(0L, maxSpan - minSpan)
        return NsysTimeWindow(start, start + minSpan)
    }
}
