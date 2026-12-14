/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.transport.model.NsysBubbleSummary
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.util.Locale
import javax.swing.JComponent
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure pixel mapping for NSYS busy/gap ranges. All ranges are inclusive nanosecond ranges; the
 * returned spans are `startX..endX` with `endX` exclusive, clipped to `0..width`.
 */
object GpuBubbleGeometry {

    /** Pixel spans for [busy] ranges inside [window], merged and clipped to the window. */
    fun busySpans(window: LongRange, busy: List<LongRange>, width: Int): List<Pair<Int, Int>> =
        spans(window, busy, width)

    /** Pixel spans for [gaps] ranges inside [window], merged and clipped to the window. */
    fun gapSpans(window: LongRange, gaps: List<LongRange>, width: Int): List<Pair<Int, Int>> =
        spans(window, gaps, width)

    /** Formats a `0.0..1.0` bubble ratio as a clamped percentage, e.g. `30.0%`. */
    fun bubbleRatioText(ratio: Double): String {
        val safe = if (ratio.isFinite()) ratio.coerceIn(0.0, 1.0) else 0.0
        return String.format(Locale.ROOT, "%.1f%%", safe * 100.0)
    }

    private fun spans(window: LongRange, ranges: List<LongRange>, width: Int): List<Pair<Int, Int>> {
        if (width <= 0 || window.isEmpty()) return emptyList()
        val clipped = ranges.mapNotNull { clip(it, window) }.sortedBy { it.first }
        if (clipped.isEmpty()) return emptyList()
        val merged = merge(clipped)
        val origin = window.first
        val length = windowLength(window)
        if (!(length > 0.0)) return emptyList()
        val result = mutableListOf<Pair<Int, Int>>()
        for (range in merged) {
            val startX = pixelStart(offsetOf(range.first, origin), length, width)
            val endX = pixelEnd(offsetOf(range.last, origin) + 1.0, length, width, startX)
            val last = result.lastOrNull()
            if (last != null && startX <= last.second) {
                result[result.lastIndex] = last.first to maxOf(last.second, endX)
            } else {
                result += startX to endX
            }
        }
        return result
    }

    private fun pixelStart(offset: Double, length: Double, width: Int): Int =
        floor(offset / length * width.toDouble()).toInt().coerceIn(0, width - 1)

    private fun pixelEnd(offset: Double, length: Double, width: Int, startX: Int): Int {
        val raw = ceil(offset / length * width.toDouble()).toInt().coerceIn(1, width)
        return maxOf(raw, startX + 1).coerceAtMost(width)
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

    private fun windowLength(window: LongRange): Double {
        val diff = window.last - window.first
        val overflowed = ((window.last xor window.first) and (window.last xor diff)) < 0
        return if (!overflowed) diff.toDouble() + 1.0
        else window.last.toDouble() - window.first.toDouble() + 1.0
    }

    private fun offsetOf(value: Long, origin: Long): Double {
        val diff = value - origin
        val overflowed = ((value xor origin) and (value xor diff)) < 0
        return if (!overflowed) diff.toDouble() else value.toDouble() - origin.toDouble()
    }
}

/**
 * Honest label for the GPU bubble strip. Never invents numbers: without a real NSYS window it
 * explains why there is nothing to show.
 */
internal fun summaryLabel(summary: NsysBubbleSummary?): String {
    if (summary == null) return "No NSYS report"
    val window = summary.windowNs
    if (window == null || window.isEmpty()) return "No GPU work events in NSYS report"
    val msText: (Double) -> String = { value ->
        if (value.isFinite()) String.format(Locale.ROOT, "%.3f", value) else DASH
    }
    val ratio = GpuBubbleGeometry.bubbleRatioText(summary.bubbleRatio)
    return "GPU bubbles (from NSYS): busy ${msText(summary.gpuBusyMs)} ms · " +
        "idle ${msText(summary.gpuGapMs)} ms · $ratio"
}

/**
 * Horizontal strip showing real NSYS GPU busy and gap ranges.
 *
 * Without a summary window it paints nothing. [showSummary] must be called on the EDT.
 */
class GpuBubbleStrip : JComponent() {
    private var summary: NsysBubbleSummary? = null

    init {
        preferredSize = Dimension(JBUI.scale(360), JBUI.scale(18))
    }

    /** Replaces the displayed summary; call from the EDT. `null` clears the strip. */
    fun showSummary(summary: NsysBubbleSummary?) {
        this.summary = summary
        toolTipText = summaryLabel(summary)
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val data = summary ?: return
        val window = data.windowNs ?: return
        if (window.isEmpty() || width <= 0 || height <= 0) return
        val g2 = g.create() as Graphics2D
        try {
            g2.color = TRACK_COLOR
            g2.fillRect(0, 0, width, height)
            paintSpans(g2, GpuBubbleGeometry.gapSpans(window, data.gapRangesNs, width), GAP_COLOR)
            paintSpans(g2, GpuBubbleGeometry.busySpans(window, data.busyRangesNs, width), BUSY_COLOR)
        } finally {
            g2.dispose()
        }
    }

    private fun paintSpans(g2: Graphics2D, spans: List<Pair<Int, Int>>, color: Color) {
        g2.color = color
        for ((start, end) in spans) {
            g2.fillRect(start, 0, end - start, height)
        }
    }

    private companion object {
        val TRACK_COLOR: Color = JBColor(0xE3E3E3, 0x3A3D3F)
        val BUSY_COLOR: Color = JBColor(0x4C78A8, 0x6A9BD1)
        val GAP_COLOR: Color = JBColor(0xF2A03D, 0xE9B96E)
    }
}
