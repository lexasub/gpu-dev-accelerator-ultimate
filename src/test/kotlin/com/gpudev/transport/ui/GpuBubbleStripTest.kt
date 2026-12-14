/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.transport.model.NsysBubbleSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Pins the pure geometry behind [GpuBubbleStrip]. No Swing widget is constructed here; only
 * nanosecond-to-pixel mapping and ratio formatting are exercised.
 */
class GpuBubbleStripTest {

    @Test
    fun `simple ranges map proportionally to pixel spans`() {
        val window = 0L..99L

        assertEquals(listOf(0 to 50), GpuBubbleGeometry.busySpans(window, listOf(0L..49L), 100))
        assertEquals(listOf(25 to 75), GpuBubbleGeometry.busySpans(window, listOf(25L..74L), 100))
        assertEquals(
            listOf(0 to 20, 30 to 50),
            GpuBubbleGeometry.busySpans(window, listOf(0L..19L, 30L..49L), 100)
        )
    }

    @Test
    fun `gap spans use the same mapping as busy spans`() {
        val window = 0L..99L
        val gaps = listOf(20L..39L, 70L..99L)

        assertEquals(listOf(20 to 40, 70 to 100), GpuBubbleGeometry.gapSpans(window, gaps, 100))
    }

    @Test
    fun `ranges are clipped to the window and outside ranges are ignored`() {
        val window = 10L..109L
        val busy = listOf(0L..19L, 90L..200L, 500L..600L, 5L..4L)

        // 0..19 clips to 10..19 (pixels 0..10); 90..200 clips to 90..109 (pixels 80..100).
        assertEquals(
            listOf(0 to 10, 80 to 100),
            GpuBubbleGeometry.busySpans(window, busy, 100)
        )
    }

    @Test
    fun `adjacent and overlapping ranges merge into one span`() {
        val window = 0L..99L
        val busy = listOf(10L..19L, 0L..9L, 5L..14L, 20L..29L)

        assertEquals(listOf(0 to 30), GpuBubbleGeometry.busySpans(window, busy, 100))
    }

    @Test
    fun `adjacent ranges that land in the same pixel merge`() {
        val window = 0L..9L
        val busy = listOf(0L..0L, 1L..1L, 5L..5L)

        assertEquals(listOf(0 to 1, 2 to 3), GpuBubbleGeometry.busySpans(window, busy, 5))
    }

    @Test
    fun `tiny ranges still occupy at least one pixel`() {
        val window = 0L..999L

        assertEquals(listOf(0 to 1), GpuBubbleGeometry.busySpans(window, listOf(0L..0L), 10))
        assertEquals(listOf(5 to 6), GpuBubbleGeometry.busySpans(window, listOf(500L..500L), 10))
    }

    @Test
    fun `empty window or non-positive width yields no spans`() {
        val busy = listOf(0L..19L)

        assertEquals(emptyList<Pair<Int, Int>>(), GpuBubbleGeometry.busySpans(10L..9L, busy, 100))
        assertEquals(emptyList<Pair<Int, Int>>(), GpuBubbleGeometry.busySpans(0L..99L, busy, 0))
        assertEquals(emptyList<Pair<Int, Int>>(), GpuBubbleGeometry.busySpans(0L..99L, busy, -10))
    }

    @Test
    fun `empty busy list or empty ranges yield no spans`() {
        val window = 10L..109L

        assertEquals(emptyList<Pair<Int, Int>>(), GpuBubbleGeometry.busySpans(window, emptyList(), 100))
        assertEquals(emptyList<Pair<Int, Int>>(), GpuBubbleGeometry.busySpans(window, listOf(20L..19L), 100))
    }

    @Test
    fun `negative ranges map without overflow`() {
        val window = -100L..-1L

        assertEquals(listOf(0 to 50), GpuBubbleGeometry.busySpans(window, listOf(-100L..-51L), 100))
    }

    @Test
    fun `extreme values near Long bounds stay safe`() {
        val nearMax = (Long.MAX_VALUE - 9L)..Long.MAX_VALUE
        assertEquals(
            listOf(9 to 10),
            GpuBubbleGeometry.busySpans(nearMax, listOf(Long.MAX_VALUE..Long.MAX_VALUE), 10)
        )
        val nearMin = Long.MIN_VALUE..(Long.MIN_VALUE + 9L)
        assertEquals(
            listOf(0 to 10),
            GpuBubbleGeometry.busySpans(nearMin, listOf(nearMin), 10)
        )
        assertEquals(
            listOf(0 to 8),
            GpuBubbleGeometry.busySpans(Long.MIN_VALUE..Long.MAX_VALUE, listOf(Long.MIN_VALUE..Long.MAX_VALUE), 8)
        )
    }

    @Test
    fun `bubble ratio text clamps and handles non-finite input`() {
        assertEquals("30.0%", GpuBubbleGeometry.bubbleRatioText(0.3))
        assertEquals("0.0%", GpuBubbleGeometry.bubbleRatioText(0.0))
        assertEquals("100.0%", GpuBubbleGeometry.bubbleRatioText(1.0))
        assertEquals("100.0%", GpuBubbleGeometry.bubbleRatioText(2.5))
        assertEquals("0.0%", GpuBubbleGeometry.bubbleRatioText(-0.5))
        assertEquals("0.0%", GpuBubbleGeometry.bubbleRatioText(Double.NaN))
        assertEquals("0.0%", GpuBubbleGeometry.bubbleRatioText(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `summary label is honest for missing report or missing GPU work window`() {
        assertEquals("No NSYS report", summaryLabel(null))

        val noWork = NsysBubbleSummary(
            windowNs = null,
            busyRangesNs = emptyList(),
            gapRangesNs = emptyList(),
            gpuBusyMs = 0.0,
            gpuGapMs = 0.0,
            bubbleRatio = 0.0
        )
        assertEquals("No GPU work events in NSYS report", summaryLabel(noWork))
        assertEquals("No GPU work events in NSYS report", summaryLabel(noWork.copy(gpuBusyMs = 99.0, gpuGapMs = 99.0)))
    }

    @Test
    fun `summary label prints real nsys numbers for a real window`() {
        val summary = NsysBubbleSummary(
            windowNs = 1_000_000L..2_000_000L,
            busyRangesNs = listOf(1_000_000L..1_500_000L, 1_800_000L..2_000_000L),
            gapRangesNs = listOf(1_500_001L..1_799_999L),
            gpuBusyMs = 0.7,
            gpuGapMs = 0.3,
            bubbleRatio = 0.3
        )

        assertEquals(
            "GPU bubbles (from NSYS): busy 0.700 ms · idle 0.300 ms · 30.0%",
            summaryLabel(summary)
        )
    }

    @Test
    fun `summary label clamps non-finite ratio and dashes non-finite durations`() {
        val summary = NsysBubbleSummary(
            windowNs = 0L..999L,
            busyRangesNs = emptyList(),
            gapRangesNs = emptyList(),
            gpuBusyMs = Double.NaN,
            gpuGapMs = Double.POSITIVE_INFINITY,
            bubbleRatio = Double.NaN
        )

        assertEquals(
            "GPU bubbles (from NSYS): busy — ms · idle — ms · 0.0%",
            summaryLabel(summary)
        )
    }
}
