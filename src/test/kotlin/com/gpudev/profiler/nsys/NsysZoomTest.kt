/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.nsys

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NsysZoomTest {

    @Test
    fun `reset window is the whole report`() {
        assertEquals(NsysTimeWindow(0, 1_000), NsysZoom.full(1_000))
        assertEquals(1_000L, NsysZoom.full(1_000).spanNs)
        assertTrue(NsysZoom.full(1_000).contains(999))
        assertFalse(NsysZoom.full(1_000).contains(1_000))
    }

    @Test
    fun `zoom to range shrinks the window to the selection`() {
        val window = NsysZoom.zoomTo(1_000, 200, 400)

        assertEquals(NsysTimeWindow(200, 400), window)
        assertEquals(200L, window?.spanNs)
    }

    @Test
    fun `zoom to range normalises reversed bounds and clamps to the report`() {
        assertEquals(NsysTimeWindow(300, 400), NsysZoom.zoomTo(1_000, 400, 300))
        assertEquals(NsysTimeWindow(900, 1_000), NsysZoom.zoomTo(1_000, 900, 2_000))
        assertEquals(NsysTimeWindow(0, 100), NsysZoom.zoomTo(1_000, -50, 100))
    }

    @Test
    fun `zoom to empty, out-of-report or zero-duration ranges yields no window`() {
        assertNull(NsysZoom.zoomTo(1_000, 300, 300))
        assertNull(NsysZoom.zoomTo(1_000, 2_000, 3_000))
        assertNull(NsysZoom.zoomTo(0, 0, 0))
    }

    @Test
    fun `zoom to range enforces a minimal span around the selection centre`() {
        val window = NsysZoom.zoomTo(1_000, 200, 203, minSpanNs = 10)

        assertEquals(10L, window?.spanNs)
        assertTrue(window!!.contains(201))
    }

    @Test
    fun `minimal span is clamped to the report duration`() {
        val window = NsysZoom.zoomTo(5, 1, 2, minSpanNs = 100)

        assertEquals(NsysTimeWindow(0, 5), window)
    }

    @Test
    fun `zoom around keeps the anchor time stable`() {
        val window = NsysZoom.zoomAround(1_000, NsysTimeWindow(0, 1_000), factor = 2.0, anchorFraction = 0.25)

        assertEquals(NsysTimeWindow(125, 625), window)
        assertTrue(window.contains(250))
    }

    @Test
    fun `zoom around clamps at the report start and end`() {
        val atStart = NsysZoom.zoomAround(1_000, NsysTimeWindow(0, 1_000), factor = 2.0, anchorFraction = 0.0)
        assertEquals(NsysTimeWindow(0, 500), atStart)

        val atEnd = NsysZoom.zoomAround(1_000, NsysTimeWindow(0, 1_000), factor = 2.0, anchorFraction = 1.0)
        assertEquals(NsysTimeWindow(500, 1_000), atEnd)
    }

    @Test
    fun `zoom in never collapses below the minimal span`() {
        val window = NsysZoom.zoomAround(1_000, NsysTimeWindow(400, 600), factor = 10_000.0)

        assertEquals(NsysZoom.MIN_SPAN_NS, window.spanNs)
        assertTrue(window.contains(500))
    }

    @Test
    fun `zoom out clamps to the whole report`() {
        val window = NsysZoom.zoomAround(1_000, NsysTimeWindow(400, 600), factor = 0.1)

        assertEquals(NsysTimeWindow(0, 1_000), window)
    }

    @Test
    fun `pan shifts by a fraction of the span and clamps`() {
        val shifted = NsysZoom.pan(1_000, NsysTimeWindow(100, 200), 0.5)
        assertEquals(NsysTimeWindow(150, 250), shifted)

        val clampedLeft = NsysZoom.pan(1_000, NsysTimeWindow(100, 200), -10.0)
        assertEquals(NsysTimeWindow(0, 100), clampedLeft)

        val clampedRight = NsysZoom.pan(1_000, NsysTimeWindow(800, 900), 10.0)
        assertEquals(NsysTimeWindow(900, 1_000), clampedRight)
    }

    @Test
    fun `clamp repairs windows outside the report`() {
        assertEquals(NsysTimeWindow(0, 1_000), NsysZoom.clamp(1_000, NsysTimeWindow(-100, 2_000)))
        assertEquals(NsysTimeWindow(450, 1_000), NsysZoom.clamp(1_000, NsysTimeWindow(950, 1_500)))
        assertEquals(NsysTimeWindow(500, 501), NsysZoom.clamp(1_000, NsysTimeWindow(500, 500)))
    }
}
