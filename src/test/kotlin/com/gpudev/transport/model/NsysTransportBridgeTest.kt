/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.model.NsysMetadata
import com.gpudev.profiler.model.NsysReportModel
import com.gpudev.profiler.model.NsysTrack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins NSYS-to-transport bubble derivation. Only real GPU work kinds (KERNEL/MEMCPY/GPU_WORK)
 * contribute; API rows are ignored. No fake data: empty reports yield an empty/zero summary.
 */
class NsysTransportBridgeTest {

    @Test
    fun `busy ranges include only GPU work kinds and gaps are computed`() {
        val report = report(
            events = listOf(
                event("kernel-a", NsysEventKind.KERNEL, startNs = 0L, endNs = 10_000_000L),      // 10 ms
                event("api-launch", NsysEventKind.CUDA_API, startNs = 0L, endNs = 1_000_000L),    // ignored
                event("memcpy", NsysEventKind.MEMCPY, startNs = 20_000_000L, endNs = 25_000_000L), // 5 ms
                event("runtime-api", NsysEventKind.API, startNs = 20_000_000L, endNs = 30_000_000L), // ignored
                event("gpu-work", NsysEventKind.GPU_WORK, startNs = 25_000_000L, endNs = 30_000_000L) // touches memcpy
            )
        )

        val summary = NsysTransportBridge.summarize(report)

        // Window is min(start) to max(end) of GPU work only: 0 .. 30_000_000 ns (exclusive end -> inclusive 29_999_999)
        assertEquals(0L..29_999_999L, summary.windowNs)
        // memcpy and gpu-work touch at 25ms boundary -> merged
        assertEquals(listOf(0L..9_999_999L, 20_000_000L..29_999_999L), summary.busyRangesNs)
        assertEquals(listOf(10_000_000L..19_999_999L), summary.gapRangesNs)
        assertEquals(20.0, summary.gpuBusyMs, 1e-9)
        assertEquals(10.0, summary.gpuGapMs, 1e-9)
        assertEquals(10.0 / 30.0, summary.bubbleRatio, 1e-9)
    }

    @Test
    fun `api-only report yields empty zero summary with null window`() {
        val report = report(
            events = listOf(
                event("cudaMalloc", NsysEventKind.CUDA_API, startNs = 100L, endNs = 200L),
                event("vkQueueSubmit", NsysEventKind.API, startNs = 300L, endNs = 400L)
            )
        )

        val summary = NsysTransportBridge.summarize(report)

        assertNull(summary.windowNs)
        assertTrue(summary.busyRangesNs.isEmpty())
        assertTrue(summary.gapRangesNs.isEmpty())
        assertEquals(0.0, summary.gpuBusyMs, 0.0)
        assertEquals(0.0, summary.gpuGapMs, 0.0)
        assertEquals(0.0, summary.bubbleRatio, 0.0)
    }

    @Test
    fun `empty report yields empty zero summary`() {
        val summary = NsysTransportBridge.summarize(report(events = emptyList()))

        assertNull(summary.windowNs)
        assertTrue(summary.busyRangesNs.isEmpty())
        assertTrue(summary.gapRangesNs.isEmpty())
        assertEquals(0.0, summary.gpuBusyMs, 0.0)
        assertEquals(0.0, summary.gpuGapMs, 0.0)
        assertEquals(0.0, summary.bubbleRatio, 0.0)
    }

    @Test
    fun `window is derived from considered GPU events not report duration`() {
        val report = NsysReportModel(
            reportName = "r",
            tracks = listOf(NsysTrack("GPU")),
            events = listOf(
                event("kernel", NsysEventKind.KERNEL, startNs = 5_000_000L, endNs = 7_000_000L)
            ),
            durationNs = 999_000_000L, // much larger than actual GPU work window
            metadata = NsysMetadata(emptyMap())
        )

        val summary = NsysTransportBridge.summarize(report)

        assertEquals(5_000_000L..6_999_999L, summary.windowNs)
        assertEquals(2.0, summary.gpuBusyMs, 1e-9)
        assertEquals(0.0, summary.gpuGapMs, 1e-9)
        assertEquals(0.0, summary.bubbleRatio, 1e-9)
    }

    @Test
    fun `explicit window clips busy ranges and computes gaps inside it`() {
        val report = report(
            events = listOf(
                event("k1", NsysEventKind.KERNEL, startNs = 0L, endNs = 10_000_000L),
                event("k2", NsysEventKind.KERNEL, startNs = 20_000_000L, endNs = 30_000_000L)
            )
        )

        // Window covers only the middle, clipping both busy ranges.
        val summary = NsysTransportBridge.summarize(report, window = 5_000_000L..24_999_999L)

        assertEquals(5_000_000L..24_999_999L, summary.windowNs)
        assertEquals(listOf(5_000_000L..9_999_999L, 20_000_000L..24_999_999L), summary.busyRangesNs)
        assertEquals(listOf(10_000_000L..19_999_999L), summary.gapRangesNs)
        assertEquals(10.0, summary.gpuBusyMs, 1e-9)
        assertEquals(10.0, summary.gpuGapMs, 1e-9)
        assertEquals(0.5, summary.bubbleRatio, 1e-9)
    }

    @Test
    fun `overlapping busy ranges are merged`() {
        val report = report(
            events = listOf(
                event("k1", NsysEventKind.KERNEL, startNs = 0L, endNs = 10_000_000L),
                event("k2", NsysEventKind.GPU_WORK, startNs = 5_000_000L, endNs = 15_000_000L)
            )
        )

        val busy = NsysTransportBridge.busyRangesNs(report)

        assertEquals(listOf(0L..14_999_999L), busy)
    }

    @Test
    fun `zero duration events are ignored`() {
        val report = report(
            events = listOf(
                event("instant", NsysEventKind.KERNEL, startNs = 100L, endNs = 100L),
                event("real", NsysEventKind.MEMCPY, startNs = 1_000_000L, endNs = 2_000_000L)
            )
        )

        val summary = NsysTransportBridge.summarize(report)

        assertEquals(1_000_000L..1_999_999L, summary.windowNs)
        assertEquals(listOf(1_000_000L..1_999_999L), summary.busyRangesNs)
    }

    private fun report(events: List<NsysEvent>): NsysReportModel = NsysReportModel(
        reportName = "test-report",
        tracks = listOf(NsysTrack("GPU")),
        events = events,
        durationNs = events.maxOfOrNull { it.endNs } ?: 0L,
        metadata = NsysMetadata(emptyMap())
    )

    private fun event(name: String, kind: NsysEventKind, startNs: Long, endNs: Long): NsysEvent =
        NsysEvent(
            name = name,
            kind = kind,
            startNs = startNs,
            endNs = endNs,
            lane = "GPU",
            details = emptyMap()
        )
}
