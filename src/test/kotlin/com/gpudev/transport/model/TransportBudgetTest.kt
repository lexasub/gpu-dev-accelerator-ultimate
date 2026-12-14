/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the transport budget math: percent shares, the dominant phase, the exact duration strings
 * and the gap arithmetic. The rules asserted here are documented on [TransportBudget] and
 * [TransportBubbles]; if a test needs changing, the KDoc needs changing too.
 */
class TransportBudgetTest {

    private fun phase(name: String, ms: Long) = TransportPhase(name, ms)

    // ---- slices -----------------------------------------------------------------------------

    @Test
    fun `empty phases produce no slices`() {
        assertTrue(TransportBudget.slices(emptyList()).isEmpty())
    }

    @Test
    fun `single phase owns the whole budget`() {
        val slices = TransportBudget.slices(listOf(phase("prefill", 1240)))
        assertEquals(1, slices.size)
        assertEquals("prefill", slices[0].name)
        assertEquals(1240L, slices[0].ms)
        assertEquals(100.0, slices[0].percent, 1e-9)
    }

    @Test
    fun `uneven split keeps every slice and their shares add up to one hundred`() {
        val slices = TransportBudget.slices(
            listOf(phase("prefill", 1240), phase("import", 26), phase("decode", 4))
        )
        assertEquals(listOf("prefill", "import", "decode"), slices.map { it.name })
        assertEquals(97.63779527559055, slices[0].percent, 1e-9)
        assertEquals(2.047244094488189, slices[1].percent, 1e-9)
        assertEquals(0.31496062992125984, slices[2].percent, 1e-9)
        assertEquals(100.0, slices.sumOf { it.percent }, 1e-9)
        assertEquals(1270L, slices.sumOf { it.ms })
    }

    @Test
    fun `order is preserved even when the first phase is not dominant`() {
        val slices = TransportBudget.slices(listOf(phase("import", 26), phase("prefill", 1240)))
        assertEquals(listOf("import", "prefill"), slices.map { it.name })
        assertTrue(slices[1].percent > slices[0].percent)
    }

    @Test
    fun `zero-ms phase is zero percent and never NaN`() {
        val slices = TransportBudget.slices(listOf(phase("prefill", 1240), phase("idle", 0)))
        assertEquals(0L, slices[1].ms)
        assertEquals(0.0, slices[1].percent, 0.0)
        assertFalse(slices[1].percent.isNaN())
    }

    @Test
    fun `all zero phases yield zero percent instead of a division by zero`() {
        val slices = TransportBudget.slices(listOf(phase("a", 0), phase("b", 0)))
        assertEquals(listOf(0.0, 0.0), slices.map { it.percent })
        assertTrue(slices.none { it.percent.isNaN() || it.percent.isInfinite() })
    }

    @Test
    fun `negative phase is clamped to zero so the view never shows a negative or NaN slice`() {
        val slices = TransportBudget.slices(listOf(phase("prefill", 1240), phase("bogus", -40)))
        assertEquals(0L, slices[1].ms)
        assertEquals(0.0, slices[1].percent, 0.0)
        // The clamped total is 1240, so the healthy phase owns the whole budget.
        assertEquals(100.0, slices[0].percent, 1e-9)
        assertTrue(slices.none { it.percent.isNaN() || it.percent < 0.0 })
    }

    @Test
    fun `all negative phases stay finite because the clamped total is zero`() {
        val slices = TransportBudget.slices(listOf(phase("a", -10), phase("b", -20)))
        assertEquals(listOf(0L, 0L), slices.map { it.ms })
        assertEquals(listOf(0.0, 0.0), slices.map { it.percent })
        assertTrue(slices.none { it.percent.isNaN() })
    }

    @Test
    fun `slices with Long MAX phases saturate the total and keep percents finite in range`() {
        val slices = TransportBudget.slices(
            listOf(phase("a", Long.MAX_VALUE), phase("b", Long.MAX_VALUE))
        )
        assertEquals(listOf(Long.MAX_VALUE, Long.MAX_VALUE), slices.map { it.ms })
        assertEquals(listOf(100.0, 100.0), slices.map { it.percent })
        assertTrue(slices.all { it.percent.isFinite() && it.percent in 0.0..100.0 })
    }

    @Test
    fun `single Long MAX phase is the whole budget and Long MIN clamps to zero`() {
        val slices = TransportBudget.slices(
            listOf(phase("max", Long.MAX_VALUE), phase("min", Long.MIN_VALUE))
        )
        assertEquals(listOf(Long.MAX_VALUE, 0L), slices.map { it.ms })
        assertEquals(100.0, slices[0].percent, 1e-9)
        assertEquals(0.0, slices[1].percent, 0.0)
        assertTrue(slices.none { it.percent.isNaN() || it.percent.isInfinite() })
        assertTrue(slices.all { it.percent in 0.0..100.0 })
    }

    // ---- dominant ---------------------------------------------------------------------------

    @Test
    fun `dominant is null for an empty list`() {
        assertNull(TransportBudget.dominant(emptyList()))
    }

    @Test
    fun `dominant is the single phase of a one-element list`() {
        assertEquals("prefill", TransportBudget.dominant(listOf(phase("prefill", 7)))?.name)
    }

    @Test
    fun `dominant picks the largest phase regardless of position`() {
        val phases = listOf(phase("import", 26), phase("prefill", 1240), phase("decode", 4))
        assertEquals("prefill", TransportBudget.dominant(phases)?.name)
    }

    @Test
    fun `dominant keeps the first phase on ties`() {
        val phases = listOf(phase("import", 26), phase("prefill", 26), phase("decode", 4))
        assertEquals("import", TransportBudget.dominant(phases)?.name)
    }

    // ---- formatMs ---------------------------------------------------------------------------

    @Test
    fun `formatMs keeps sub-second values in whole milliseconds`() {
        assertEquals("0 ms", TransportBudget.formatMs(0))
        assertEquals("1 ms", TransportBudget.formatMs(1))
        assertEquals("999 ms", TransportBudget.formatMs(999))
    }

    @Test
    fun `formatMs truncates seconds to two decimals and trims trailing zeros`() {
        assertEquals("1 s", TransportBudget.formatMs(1000))
        assertEquals("1 s", TransportBudget.formatMs(1005))
        assertEquals("1.21 s", TransportBudget.formatMs(1210))
        assertEquals("1.24 s", TransportBudget.formatMs(1240))
        assertEquals("1.25 s", TransportBudget.formatMs(1250))
    }

    @Test
    fun `formatMs never rounds the seconds band up to a full minute`() {
        assertEquals("59.99 s", TransportBudget.formatMs(59999))
    }

    @Test
    fun `formatMs renders minutes with zero-padded seconds`() {
        assertEquals("1 m 00 s", TransportBudget.formatMs(60000))
        assertEquals("1 m 01 s", TransportBudget.formatMs(61000))
        assertEquals("2 m 05 s", TransportBudget.formatMs(125000))
    }

    @Test
    fun `formatMs does not roll minutes into hours`() {
        assertEquals("60 m 00 s", TransportBudget.formatMs(3_600_000))
    }

    @Test
    fun `formatMs renders negative durations in raw milliseconds`() {
        assertEquals("-1 ms", TransportBudget.formatMs(-1))
        assertEquals("-5 ms", TransportBudget.formatMs(-5))
        assertEquals("-1240 ms", TransportBudget.formatMs(-1240))
    }

    @Test
    fun `formatMs survives the smallest long`() {
        assertEquals("-9223372036854775808 ms", TransportBudget.formatMs(Long.MIN_VALUE))
    }

    // ---- gaps -------------------------------------------------------------------------------

    @Test
    fun `gaps returns the whole window when nothing is busy`() {
        assertEquals(listOf(0L..99L), TransportBubbles.gaps(0L..99L, emptyList()))
    }

    @Test
    fun `gaps is empty when busy covers the whole window`() {
        assertTrue(TransportBubbles.gaps(0L..99L, listOf(0L..99L)).isEmpty())
    }

    @Test
    fun `gaps reports one uncovered range at each end`() {
        assertEquals(
            listOf(0L..39L, 50L..99L),
            TransportBubbles.gaps(0L..99L, listOf(40L..49L))
        )
    }

    @Test
    fun `gaps merges overlapping busy ranges`() {
        assertEquals(
            listOf(0L..9L, 40L..99L),
            TransportBubbles.gaps(0L..99L, listOf(10L..29L, 20L..39L))
        )
    }

    @Test
    fun `gaps merges adjacent busy ranges and leaves no one-millisecond hole`() {
        assertEquals(
            listOf(0L..9L, 30L..99L),
            TransportBubbles.gaps(0L..99L, listOf(10L..19L, 20L..29L))
        )
    }

    @Test
    fun `gaps accepts unsorted busy input`() {
        assertEquals(
            listOf(0L..9L, 20L..59L, 70L..99L),
            TransportBubbles.gaps(0L..99L, listOf(60L..69L, 10L..19L))
        )
    }

    @Test
    fun `gaps is empty when the window sits fully inside one busy range`() {
        assertTrue(TransportBubbles.gaps(20L..29L, listOf(0L..99L)).isEmpty())
    }

    @Test
    fun `gaps clips busy ranges that stick out of the window`() {
        assertEquals(
            listOf(20L..69L),
            TransportBubbles.gaps(10L..79L, listOf(0L..19L, 70L..120L))
        )
    }

    @Test
    fun `gaps ignores busy ranges outside the window and empty busy ranges`() {
        assertEquals(
            listOf(0L..99L),
            TransportBubbles.gaps(0L..99L, listOf(-50L..-1L, 100L..200L, 5L..4L))
        )
    }

    @Test
    fun `gaps of an empty window is empty even when the window has no busy range`() {
        assertTrue(TransportBubbles.gaps(5L..4L, emptyList()).isEmpty())
        assertTrue(TransportBubbles.gaps(5L..4L, listOf(0L..99L)).isEmpty())
    }

    @Test
    fun `gaps of a single-point window is that point unless busy covers it`() {
        assertEquals(listOf(5L..5L), TransportBubbles.gaps(5L..5L, emptyList()))
        assertTrue(TransportBubbles.gaps(5L..5L, listOf(5L..5L)).isEmpty())
    }

    @Test
    fun `gaps handles a window ending at Long MAX`() {
        assertEquals(
            listOf(0L..9L, 20L..Long.MAX_VALUE),
            TransportBubbles.gaps(0L..Long.MAX_VALUE, listOf(10L..19L))
        )
        assertTrue(
            TransportBubbles.gaps(0L..Long.MAX_VALUE, listOf(0L..Long.MAX_VALUE)).isEmpty()
        )
        assertEquals(
            listOf(Long.MAX_VALUE..Long.MAX_VALUE),
            TransportBubbles.gaps(Long.MAX_VALUE..Long.MAX_VALUE, emptyList())
        )
    }

    @Test
    fun `gaps handles busy range ending at Long MAX without cursor overflow`() {
        val window = (Long.MAX_VALUE - 5L)..Long.MAX_VALUE
        assertEquals(
            listOf((Long.MAX_VALUE - 5L)..(Long.MAX_VALUE - 1L)),
            TransportBubbles.gaps(window, listOf(Long.MAX_VALUE..Long.MAX_VALUE))
        )
        assertEquals(
            listOf((Long.MAX_VALUE - 5L)..(Long.MAX_VALUE - 2L)),
            TransportBubbles.gaps(
                window,
                listOf((Long.MAX_VALUE - 1L)..Long.MAX_VALUE, Long.MAX_VALUE..Long.MAX_VALUE)
            )
        )
    }

    @Test
    fun `gaps of a full Long range window is the whole range when nothing is busy`() {
        assertEquals(
            listOf(Long.MIN_VALUE..Long.MAX_VALUE),
            TransportBubbles.gaps(Long.MIN_VALUE..Long.MAX_VALUE, emptyList())
        )
    }

    // ---- totalMs ----------------------------------------------------------------------------

    @Test
    fun `totalMs sums inclusive lengths`() {
        assertEquals(20L, TransportBubbles.totalMs(listOf(0L..9L, 20L..29L)))
        assertEquals(1L, TransportBubbles.totalMs(listOf(0L..0L)))
    }

    @Test
    fun `totalMs is zero for an empty list or empty ranges`() {
        assertEquals(0L, TransportBubbles.totalMs(emptyList()))
        assertEquals(0L, TransportBubbles.totalMs(listOf(5L..4L)))
    }

    @Test
    fun `totalMs saturates for ranges spanning Long MAX`() {
        assertEquals(Long.MAX_VALUE, TransportBubbles.totalMs(listOf(0L..Long.MAX_VALUE)))
        assertEquals(Long.MAX_VALUE, TransportBubbles.totalMs(listOf(0L..(Long.MAX_VALUE - 1L))))
    }

    @Test
    fun `totalMs saturates for a range spanning from Long MIN to Long MAX`() {
        assertEquals(
            Long.MAX_VALUE,
            TransportBubbles.totalMs(listOf(Long.MIN_VALUE..Long.MAX_VALUE))
        )
        assertEquals(
            Long.MAX_VALUE,
            TransportBubbles.totalMs(listOf(Long.MIN_VALUE..(-1L)))
        )
    }

    @Test
    fun `totalMs saturates instead of wrapping when lengths add past Long MAX`() {
        val half = 0L..(Long.MAX_VALUE / 2L)
        assertEquals(Long.MAX_VALUE, TransportBubbles.totalMs(listOf(half, half)))
        assertEquals(
            Long.MAX_VALUE,
            TransportBubbles.totalMs(listOf(half, half, 0L..0L))
        )
    }
}
