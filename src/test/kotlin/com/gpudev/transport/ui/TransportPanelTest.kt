/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.transport.model.BudgetSlice
import com.gpudev.transport.model.NsysBubbleSummary
import com.gpudev.transport.model.TimestampMode
import com.gpudev.transport.model.TransportRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Contract tests for the pure helpers behind [TransportPanel].
 *
 * The panel itself is Swing, but every string it renders comes from a helper in the same file, so
 * these tests pin the formatting rules without constructing a single widget: missing values are
 * [DASH] and never `0`, bars clamp to `0.0..1.0`, and a zero/negative maximum draws nothing.
 */
class TransportPanelTest {
    @Test
    fun `formatBytes renders unknown and negative byte counts as a dash`() {
        assertEquals(DASH, formatBytes(null))
        assertEquals(DASH, formatBytes(-1L))
        assertEquals(DASH, formatBytes(-1024L))
    }

    @Test
    fun `formatBytes renders zero bytes as a real zero`() {
        assertEquals("0 B", formatBytes(0L))
    }

    @Test
    fun `formatBytes steps to binary units at exact powers`() {
        assertEquals("1 KiB", formatBytes(1024L))
        assertEquals("1 MiB", formatBytes(1024L * 1024))
        assertEquals("8 MiB", formatBytes(8L * 1024 * 1024))
        assertEquals("1 GiB", formatBytes(1024L * 1024 * 1024))
    }

    @Test
    fun `formatBytes keeps one fractional digit for inexact powers`() {
        assertEquals("1.5 KiB", formatBytes(1536L))
        assertEquals("2.5 MiB", formatBytes(5L * 1024 * 1024 / 2))
    }

    @Test
    fun `barFraction draws nothing for unknown or non-positive input`() {
        assertEquals(0.0, barFraction(null, 100L), EPSILON)
        assertEquals(0.0, barFraction(100L, null), EPSILON)
        assertEquals(0.0, barFraction(10L, 0L), EPSILON)
        assertEquals(0.0, barFraction(0L, 100L), EPSILON)
        assertEquals(0.0, barFraction(-10L, 100L), EPSILON)
        assertEquals(0.0, barFraction(10L, -100L), EPSILON)
    }

    @Test
    fun `barFraction maps value over max and clamps to the unit interval`() {
        assertEquals(0.5, barFraction(50L, 100L), EPSILON)
        assertEquals(1.0, barFraction(100L, 100L), EPSILON)
        assertEquals(1.0, barFraction(250L, 100L), EPSILON)
        assertEquals(0.25, barFraction(1L, 4L), EPSILON)
    }

    @Test
    fun `rowValues maps a complete request without changing any value`() {
        val request = TransportRequest(
            id = "1",
            kvBytes = 8_388_608L,
            credits = 4,
            importedTokens = 32,
            retransmits = 0,
            retransmittedChunks = emptyList(),
            chunksTotal = 1,
            importMs = 26L,
            logLine = 129,
            firstTokenMs = 42L
        )

        assertEquals(listOf("1", "8 MiB", "1", "0", "26", "4", "129"), rowValues(request).cells())
        assertEquals("first token 42 ms", rowValues(request).firstToken)
    }

    @Test
    fun `rowValues renders missing values as a dash but keeps a real zero`() {
        val request = TransportRequest(
            id = "7",
            kvBytes = null,
            credits = null,
            importedTokens = null,
            retransmits = 0,
            retransmittedChunks = emptyList(),
            chunksTotal = null,
            importMs = null,
            logLine = null
        )

        assertEquals(listOf("7", DASH, DASH, "0", DASH, DASH, DASH), rowValues(request).cells())
    }

    @Test
    fun `rowValues renders a missing first token as a dash and keeps a real zero`() {
        assertEquals("first token $DASH", rowValues(request(firstTokenMs = null)).firstToken)
        assertEquals("first token 0 ms", rowValues(request(firstTokenMs = 0L)).firstToken)
    }

    @Test
    fun `firstTokenText formats present and null latencies`() {
        assertEquals("first token 42 ms", firstTokenText(42L))
        assertEquals("first token 0 ms", firstTokenText(0L))
        assertEquals("first token $DASH", firstTokenText(null))
    }

    @Test
    fun `rowValues renders a blank request id as a dash`() {
        val request = TransportRequest(
            id = "  ",
            kvBytes = 1024L,
            credits = 1,
            importedTokens = 2,
            retransmits = 1,
            retransmittedChunks = listOf(3),
            chunksTotal = 2,
            importMs = 5L,
            logLine = 4
        )

        assertEquals(DASH, rowValues(request).request)
        assertEquals("1 KiB", rowValues(request).kvBytes)
    }

    @Test
    fun `budgetLegend prints name, milliseconds and percent and stays honest when empty`() {
        val slices = listOf(BudgetSlice("prefill", 1240L, 98.0), BudgetSlice("import", 26L, 2.0))

        assertEquals("prefill 1240 ms (98.0%) · import 26 ms (2.0%)", budgetLegend(slices))
        assertEquals("no phase budget recorded", budgetLegend(emptyList()))
    }

    @Test
    fun `percentText rounds to one digit and clamps out-of-range input`() {
        assertEquals("0.0", percentText(0.0))
        assertEquals("33.3", percentText(33.333))
        assertEquals("66.7", percentText(66.66))
        assertEquals("100.0", percentText(100.0))
        assertEquals("100.0", percentText(250.0))
        assertEquals("0.0", percentText(-7.0))
        assertEquals("0.0", percentText(Double.NaN))
    }

    @Test
    fun `warningsSummary lists every warning and says so when there are none`() {
        assertEquals("Warnings: none", warningsSummary(emptyList()))
        assertEquals("Warnings (2): a · b", warningsSummary(listOf("a", "b")))
    }

    @Test
    fun `headerMetaLine shows counts and adds the dominant phase only when a budget exists`() {
        assertEquals(
            "timestamps: ISO 8601 · requests: 2 · warnings: 0",
            headerMetaLine(TimestampMode.ISO, requestCount = 2, warningCount = 0, slices = emptyList())
        )
        assertEquals(
            "timestamps: none · requests: 0 · warnings: 1",
            headerMetaLine(TimestampMode.NONE, requestCount = 0, warningCount = 1, slices = emptyList())
        )
        val slices = listOf(BudgetSlice("prefill", 1240L, 98.0), BudgetSlice("import", 26L, 2.0))
        assertEquals(
            "timestamps: ISO 8601 · requests: 2 · warnings: 0 · dominant: prefill 1240 ms (98.0%)",
            headerMetaLine(TimestampMode.ISO, requestCount = 2, warningCount = 0, slices = slices)
        )
    }

    @Test
    fun `barNote explains an empty report and counts rows beyond the bar limit`() {
        assertEquals(EMPTY_REPORT_NOTE, barNote(0))
        assertEquals("Report loaded, but it contains 0 requests.", barNote(0))
        assertEquals("", barNote(1))
        assertEquals("", barNote(MAX_BAR_ROWS_FOR_TEST))
        assertEquals(
            "+1 more request(s) listed in the table below",
            barNote(MAX_BAR_ROWS_FOR_TEST + 1)
        )
    }

    @Test
    fun `maxImportMs ignores requests without an import time`() {
        val requests = listOf(
            request(importMs = null),
            request(importMs = 26L),
            request(importMs = 40L)
        )

        assertNull(maxImportMs(emptyList()))
        assertEquals(40L, maxImportMs(requests))
    }

    @Test
    fun `timestampModeLabel names every mode the parser can report`() {
        assertEquals("none", timestampModeLabel(TimestampMode.NONE))
        assertEquals("ISO 8601", timestampModeLabel(TimestampMode.ISO))
        assertEquals("monotonic", timestampModeLabel(TimestampMode.MONOTONIC))
        assertEquals("epoch ms", timestampModeLabel(TimestampMode.EPOCH_MS))
    }

    @Test
    fun `table columns match the row helper one to one`() {
        assertEquals(
            listOf("Request", "KV bytes", "Segments", "Retx", "Transfer (ms)", "Credits", "Log line"),
            TransportTableColumns.names
        )
        assertEquals(TransportTableColumns.names.size, rowValues(request()).cells().size)
    }

    @Test
    fun `header meta line shows a transport kind only when the report carries one`() {
        assertEquals(
            "timestamps: ISO 8601 · requests: 1 · warnings: 0",
            headerMetaLine(TimestampMode.ISO, requestCount = 1, warningCount = 0, slices = emptyList())
        )
        assertEquals(
            "transport: ram->vram · timestamps: ISO 8601 · requests: 1 · warnings: 0",
            headerMetaLine(
                TimestampMode.ISO,
                requestCount = 1,
                warningCount = 0,
                slices = emptyList(),
                transportKind = "ram->vram"
            )
        )
    }

    @Test
    fun `reportView shows credits only when at least one request carries them`() {
        fun reportOf(credits: Int?) = com.gpudev.transport.model.TransportReport(
            schema = 1,
            source = "log",
            requests = listOf(request().copy(credits = credits)),
            counters = com.gpudev.transport.model.TransportCounters(0, 0, 0, 1, emptyMap()),
            phases = emptyList(),
            evidence = com.gpudev.transport.model.TransportEvidence(TimestampMode.NONE, emptyMap()),
            warnings = emptyList()
        )
        assertEquals(false, reportView(reportOf(credits = null)).showCredits)
        assertEquals(true, reportView(reportOf(credits = 3)).showCredits)
    }

    @Test
    fun `table sort keys order numeric columns by value and missing as minimum`() {
        val low = rowValues(
            request(kvBytes = 512L, chunksTotal = 2, retransmits = 1, importMs = 5L).copy(credits = 2, logLine = 9)
        )
        val high = rowValues(
            request(
                kvBytes = 2L * 1024 * 1024,
                chunksTotal = 10,
                retransmits = 2,
                importMs = 100L
            ).copy(credits = 10, logLine = 100)
        )
        assertEquals("512 B", low.kvBytes)
        assertEquals("2 MiB", high.kvBytes)
        assertEquals("1", TransportTableColumns.sortValue(low, 0))
        for (column in 1 until TransportTableColumns.names.size) {
            assertEquals(true, TransportTableColumns.isNumeric(column))
            val sorted = listOf(high, low).sortedBy {
                TransportTableColumns.sortValue(it, column) as Long
            }
            assertEquals(listOf(low, high), sorted)
        }

        val missing = rowValues(
            request(kvBytes = null, chunksTotal = null, importMs = null).copy(credits = null, logLine = null)
        )
        assertEquals(DASH, missing.kvBytes)
        for (column in listOf(1, 2, 4, 5, 6)) {
            assertEquals(
                TransportTableColumns.MISSING_SORT_KEY,
                TransportTableColumns.sortValue(missing, column) as Long
            )
        }
        assertEquals(0L, TransportTableColumns.sortValue(missing, 3))
        assertEquals(
            listOf(missing, high),
            listOf(high, missing).sortedBy { TransportTableColumns.sortValue(it, 1) as Long }
        )
        val negative = rowValues(request(kvBytes = -1L))
        assertEquals(DASH, negative.kvBytes)
        assertEquals(
            TransportTableColumns.MISSING_SORT_KEY,
            TransportTableColumns.sortValue(negative, 1) as Long
        )
    }

    @Test
    fun `gpuBubbleView stays honest without a summary or without a GPU work window`() {
        assertEquals(GpuBubbleView(GPU_NOTE_NO_REPORT, emptyList()), gpuBubbleView(null))

        val noGpuWork = NsysBubbleSummary(
            windowNs = null,
            busyRangesNs = emptyList(),
            gapRangesNs = emptyList(),
            gpuBusyMs = 0.0,
            gpuGapMs = 0.0,
            bubbleRatio = 0.0
        )
        assertEquals(GpuBubbleView(GPU_NOTE_NO_WORK, emptyList()), gpuBubbleView(noGpuWork))

        // Stray numbers must not be shown when there is no real window.
        val strayNumbers = noGpuWork.copy(gpuBusyMs = 99.0, gpuGapMs = 99.0, bubbleRatio = 0.9)
        assertEquals(GpuBubbleView(GPU_NOTE_NO_WORK, emptyList()), gpuBubbleView(strayNumbers))
        assertEquals(false, gpuBubbleView(strayNumbers).hasWindow)
    }

    @Test
    fun `gpuBubbleView prints only real nsys numbers when a window exists`() {
        val summary = NsysBubbleSummary(
            windowNs = 1_000_000L..2_000_000L,
            busyRangesNs = listOf(1_000_000L..1_500_000L, 1_800_000L..2_000_000L),
            gapRangesNs = listOf(1_500_001L..1_799_999L),
            gpuBusyMs = 0.7,
            gpuGapMs = 0.3,
            bubbleRatio = 0.3
        )

        val view = gpuBubbleView(summary)
        assertEquals(GPU_NOTE_TITLE, view.note)
        assertEquals(true, view.hasWindow)
        assertEquals(
            listOf(
                "window: 1,000,000–2,000,000 ns",
                "GPU busy: 0.700 ms · GPU gap: 0.300 ms",
                "bubble ratio: 30.0%",
                "ranges: 2 busy · 1 gap"
            ),
            view.details
        )
    }

    @Test
    fun `gpuBubbleView dashes non-finite durations and clamps a stray bubble ratio`() {
        val summary = NsysBubbleSummary(
            windowNs = 0L..999L,
            busyRangesNs = emptyList(),
            gapRangesNs = emptyList(),
            gpuBusyMs = Double.NaN,
            gpuGapMs = Double.POSITIVE_INFINITY,
            bubbleRatio = Double.NaN
        )

        assertEquals(
            listOf(
                "window: 0–999 ns",
                "GPU busy: — ms · GPU gap: — ms",
                "bubble ratio: 0.0%",
                "ranges: 0 busy · 0 gap"
            ),
            gpuBubbleView(summary).details
        )
    }

    private companion object {
        const val EPSILON = 1e-9
        const val MAX_BAR_ROWS_FOR_TEST = 8

        fun request(
            importMs: Long? = 26L,
            firstTokenMs: Long? = null,
            kvBytes: Long? = 8_388_608L,
            chunksTotal: Int? = 1,
            retransmits: Int = 0
        ): TransportRequest = TransportRequest(
            id = "1",
            kvBytes = kvBytes,
            credits = 4,
            importedTokens = 32,
            retransmits = retransmits,
            retransmittedChunks = emptyList(),
            chunksTotal = chunksTotal,
            importMs = importMs,
            logLine = 129,
            firstTokenMs = firstTokenMs
        )
    }
}
