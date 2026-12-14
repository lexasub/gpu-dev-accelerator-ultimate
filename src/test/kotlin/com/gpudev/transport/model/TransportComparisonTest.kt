/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the A/B transport comparison contract: null-safe deltas never coerce missing values to
 * zero, directions follow the documented lower-is-better and neutral rules, duplicate ids are
 * matched by occurrence with a warning, and the summary line stays stable.
 */
class TransportComparisonTest {

    @Test
    fun `identical reports produce no changes or warnings`() {
        val singleRequest = request("r1").copy(
            kvBytes = 100,
            credits = 2,
            importedTokens = 10,
            retransmits = 1,
            retransmittedChunks = listOf(1),
            chunksTotal = 4,
            importMs = 50,
            logLine = 7,
            firstTokenMs = 20
        )
        val baseline = report(
            source = "log.txt",
            requests = listOf(singleRequest),
            phases = listOf(TransportPhase("prefill", 100), TransportPhase("import", 50)),
            timestamp = TimestampMode.ISO
        )
        val result = TransportComparison.compare(baseline, baseline, "A", "B")

        assertEquals("A", result.baselineLabel)
        assertEquals("B", result.candidateLabel)
        assertTrue(result.warnings.isEmpty())
        assertTrue(result.countDeltas.all { it.delta == 0L && it.verdict == TransportDeltaVerdict.UNCHANGED })
        assertTrue(result.durationDeltas.all { it.delta == 0.0 && it.verdict == TransportDeltaVerdict.UNCHANGED })
        assertTrue(result.phaseDeltas.all { it.msDelta == 0L && it.percentDelta == 0.0 })
        val requestDelta = result.requestDeltaByKey.getValue(TransportRequestKey("r1"))
        assertEquals(TransportDeltaVerdict.UNCHANGED, requestDelta.verdict)
        assertEquals(0L, requestDelta.importMsDelta)
        assertEquals(0L, requestDelta.kvBytesDelta)
        assertEquals(
            "10 delta(s) · 0 regression(s) · 0 improvement(s) · " +
                "0 only in A · 0 only in B · 0 warning(s)",
            result.summaryLine()
        )
    }

    @Test
    fun `empty reports keep nullable totals null`() {
        val result = TransportComparison.compare(report(), report())

        assertTrue(result.phaseDeltas.isEmpty())
        assertTrue(result.requestDeltas.isEmpty())
        assertTrue(result.warnings.isEmpty())
        val requests = result.countDeltaByName.getValue("requests")
        assertEquals(0L, requests.baseline)
        assertEquals(0L, requests.candidate)
        assertEquals(0L, requests.delta)
        assertEquals(TransportDirection.NEUTRAL, requests.direction)
        val kv = result.countDeltaByName.getValue("total_kv_bytes")
        assertNull(kv.baseline)
        assertNull(kv.candidate)
        assertNull(kv.delta)
        assertEquals(TransportDeltaVerdict.UNCHANGED, kv.verdict)
        for (name in listOf("max_import_ms", "avg_import_ms")) {
            val timing = result.durationDeltaByName.getValue(name)
            assertNull(timing.baseline)
            assertNull(timing.candidate)
            assertNull(timing.delta)
            assertEquals(TransportDeltaVerdict.UNCHANGED, timing.verdict)
        }
        assertEquals(
            "7 delta(s) · 0 regression(s) · 0 improvement(s) · " +
                "0 only in A · 0 only in B · 0 warning(s)",
            result.summaryLine()
        )
    }

    @Test
    fun `lower import_ms is an improvement`() {
        val baseline = report(requests = listOf(request("r1").copy(importMs = 100)))
        val candidate = report(requests = listOf(request("r1").copy(importMs = 60)))
        val result = TransportComparison.compare(baseline, candidate)

        for (name in listOf("max_import_ms", "avg_import_ms")) {
            val delta = result.durationDeltaByName.getValue(name)
            assertEquals(100.0, delta.baseline!!, 1e-9)
            assertEquals(60.0, delta.candidate!!, 1e-9)
            assertEquals(-40.0, delta.delta!!, 1e-9)
            assertEquals(TransportDeltaVerdict.IMPROVEMENT, delta.verdict)
        }
        val requestDelta = result.requestDeltaByKey.getValue(TransportRequestKey("r1"))
        assertEquals(-40L, requestDelta.importMsDelta)
        assertEquals(TransportDeltaVerdict.IMPROVEMENT, requestDelta.verdict)
    }

    @Test
    fun `higher import_ms is a regression`() {
        val baseline = report(requests = listOf(request("r1").copy(importMs = 100)))
        val candidate = report(requests = listOf(request("r1").copy(importMs = 140)))
        val result = TransportComparison.compare(baseline, candidate)

        for (name in listOf("max_import_ms", "avg_import_ms")) {
            val delta = result.durationDeltaByName.getValue(name)
            assertEquals(40.0, delta.delta!!, 1e-9)
            assertEquals(TransportDeltaVerdict.REGRESSION, delta.verdict)
        }
        val requestDelta = result.requestDeltaByKey.getValue(TransportRequestKey("r1"))
        assertEquals(40L, requestDelta.importMsDelta)
        assertEquals(TransportDeltaVerdict.REGRESSION, requestDelta.verdict)
    }

    @Test
    fun `requests only in baseline or candidate stay one-sided`() {
        val baseline = report(requests = listOf(request("r1"), request("r2")))
        val candidate = report(requests = listOf(request("r1"), request("r3")))
        val result = TransportComparison.compare(baseline, candidate)

        assertEquals(
            listOf("r1", "r2", "r3"),
            result.requestDeltas.map { it.key.label }
        )
        val onlyBaseline = result.requestDeltaByKey.getValue(TransportRequestKey("r2"))
        assertEquals(TransportDeltaVerdict.ONLY_IN_BASELINE, onlyBaseline.verdict)
        assertNull(onlyBaseline.candidate)
        assertNull(onlyBaseline.kvBytesDelta)
        assertNull(onlyBaseline.importMsDelta)
        assertNull(onlyBaseline.firstTokenMsDelta)
        val onlyCandidate = result.requestDeltaByKey.getValue(TransportRequestKey("r3"))
        assertEquals(TransportDeltaVerdict.ONLY_IN_CANDIDATE, onlyCandidate.verdict)
        assertNull(onlyCandidate.baseline)
        assertNull(onlyCandidate.kvBytesDelta)
        assertNull(onlyCandidate.importMsDelta)
        assertEquals(
            TransportDeltaVerdict.UNCHANGED,
            result.requestDeltaByKey.getValue(TransportRequestKey("r1")).verdict
        )
    }

    @Test
    fun `duplicate request ids match by occurrence and emit warnings`() {
        val baseline = report(
            requests = listOf(
                request("r1").copy(importMs = 10),
                request("r1").copy(importMs = 20)
            )
        )
        val candidate = report(
            requests = listOf(
                request("r1").copy(importMs = 15),
                request("r1").copy(importMs = 25)
            )
        )
        val result = TransportComparison.compare(baseline, candidate)

        assertEquals(
            listOf(
                "duplicate request id 'r1' in A (2 occurrences)",
                "duplicate request id 'r1' in B (2 occurrences)"
            ),
            result.warnings
        )
        assertEquals(
            listOf("r1", "r1#2"),
            result.requestDeltas.map { it.key.label }
        )
        assertEquals(5L, result.requestDeltaByKey.getValue(TransportRequestKey("r1", 1)).importMsDelta)
        assertEquals(5L, result.requestDeltaByKey.getValue(TransportRequestKey("r1", 2)).importMsDelta)
        assertEquals(
            TransportDeltaVerdict.REGRESSION,
            result.requestDeltaByKey.getValue(TransportRequestKey("r1", 2)).verdict
        )
    }

    @Test
    fun `timestamp mode mismatch emits a warning`() {
        val baseline = report(timestamp = TimestampMode.ISO)
        val candidate = report(timestamp = TimestampMode.MONOTONIC)
        val result = TransportComparison.compare(baseline, candidate)

        assertEquals(
            listOf("timestamp mode differs (A=ISO, B=MONOTONIC)"),
            result.warnings
        )
    }

    @Test
    fun `source mismatch emits a warning`() {
        val different = TransportComparison.compare(
            report(source = "a.log"),
            report(source = "b.log")
        )
        assertEquals(listOf("source differs (A=a.log, B=b.log)"), different.warnings)

        val missing = TransportComparison.compare(report(source = null), report(source = "b.log"))
        assertEquals(listOf("source differs (A=(none), B=b.log)"), missing.warnings)
    }

    @Test
    fun `nullable request fields are never coerced to zero`() {
        val baseline = report(requests = listOf(request("r1")))
        val candidate = report(
            requests = listOf(
                request("r1").copy(
                    kvBytes = 2048,
                    credits = 4,
                    importedTokens = 8,
                    chunksTotal = 2,
                    importMs = 120,
                    firstTokenMs = 30
                )
            )
        )
        val result = TransportComparison.compare(baseline, candidate)

        val kv = result.countDeltaByName.getValue("total_kv_bytes")
        assertNull(kv.baseline)
        assertEquals(2048L, kv.candidate)
        assertNull(kv.delta)
        assertEquals(TransportDeltaVerdict.ONLY_IN_CANDIDATE, kv.verdict)
        val maxImport = result.durationDeltaByName.getValue("max_import_ms")
        assertNull(maxImport.baseline)
        assertEquals(120.0, maxImport.candidate!!, 1e-9)
        assertNull(maxImport.delta)
        assertEquals(TransportDeltaVerdict.ONLY_IN_CANDIDATE, maxImport.verdict)

        val requestDelta = result.requestDeltaByKey.getValue(TransportRequestKey("r1"))
        assertNull(requestDelta.kvBytesDelta)
        assertNull(requestDelta.creditsDelta)
        assertNull(requestDelta.importedTokensDelta)
        assertNull(requestDelta.chunksTotalDelta)
        assertNull(requestDelta.importMsDelta)
        assertNull(requestDelta.firstTokenMsDelta)
        assertEquals(0L, requestDelta.retransmitsDelta)
        assertEquals(TransportDeltaVerdict.UNKNOWN, requestDelta.verdict)
    }

    @Test
    fun `phase deltas use budget slices and keep one-sided phases null`() {
        val baseline = report(
            phases = listOf(
                TransportPhase("prefill", 100),
                TransportPhase("import", 100)
            )
        )
        val candidate = report(
            phases = listOf(
                TransportPhase("prefill", 200),
                TransportPhase("decode", 200)
            )
        )
        val result = TransportComparison.compare(baseline, candidate)

        assertEquals(listOf("decode", "import", "prefill"), result.phaseDeltas.map { it.name })
        val prefill = result.phaseDeltaByName.getValue("prefill")
        assertEquals(100L, prefill.baselineMs)
        assertEquals(200L, prefill.candidateMs)
        assertEquals(100L, prefill.msDelta)
        assertEquals(50.0, prefill.baselinePercent!!, 1e-9)
        assertEquals(50.0, prefill.candidatePercent!!, 1e-9)
        assertEquals(0.0, prefill.percentDelta!!, 1e-9)
        assertEquals(TransportDeltaVerdict.REGRESSION, prefill.verdict)

        val onlyBaseline = result.phaseDeltaByName.getValue("import")
        assertEquals(TransportDeltaVerdict.ONLY_IN_BASELINE, onlyBaseline.verdict)
        assertNull(onlyBaseline.candidateMs)
        assertNull(onlyBaseline.msDelta)
        assertNull(onlyBaseline.candidatePercent)
        assertNull(onlyBaseline.percentDelta)

        val onlyCandidate = result.phaseDeltaByName.getValue("decode")
        assertEquals(TransportDeltaVerdict.ONLY_IN_CANDIDATE, onlyCandidate.verdict)
        assertNull(onlyCandidate.baselineMs)
        assertNull(onlyCandidate.msDelta)
        assertNull(onlyCandidate.baselinePercent)
        assertNull(onlyCandidate.percentDelta)
    }

    @Test
    fun `workload counts are neutral while unmatched lines and retransmits are lower is better`() {
        val baseline = report(
            requests = listOf(request("r1").copy(kvBytes = 10, retransmits = 0)),
            counters = TransportCounters(120, 100, 1, 5, emptyMap())
        )
        val candidate = report(
            requests = listOf(request("r1").copy(kvBytes = 20, retransmits = 2)),
            counters = TransportCounters(120, 100, 3, 8, emptyMap())
        )
        val result = TransportComparison.compare(baseline, candidate)

        val requests = result.countDeltaByName.getValue("requests")
        assertEquals(3L, requests.delta)
        assertEquals(TransportDirection.NEUTRAL, requests.direction)
        assertEquals(TransportDeltaVerdict.UNKNOWN, requests.verdict)
        val matched = result.countDeltaByName.getValue("lines_matched")
        assertEquals(0L, matched.delta)
        assertEquals(TransportDeltaVerdict.UNCHANGED, matched.verdict)
        val unmatched = result.countDeltaByName.getValue("lines_unmatched")
        assertEquals(2L, unmatched.delta)
        assertEquals(TransportDirection.LOWER_IS_BETTER, unmatched.direction)
        assertEquals(TransportDeltaVerdict.REGRESSION, unmatched.verdict)
        val kv = result.countDeltaByName.getValue("total_kv_bytes")
        assertEquals(10L, kv.delta)
        assertEquals(TransportDeltaVerdict.UNKNOWN, kv.verdict)
        val retransmits = result.countDeltaByName.getValue("total_retransmits")
        assertEquals(2L, retransmits.delta)
        assertEquals(TransportDeltaVerdict.REGRESSION, retransmits.verdict)
        val requestDelta = result.requestDeltaByKey.getValue(TransportRequestKey("r1"))
        assertEquals(10L, requestDelta.kvBytesDelta)
        assertEquals(2L, requestDelta.retransmitsDelta)
        assertEquals(TransportDeltaVerdict.REGRESSION, requestDelta.verdict)
    }

    private fun request(id: String): TransportRequest = TransportRequest(
        id = id,
        kvBytes = null,
        credits = null,
        importedTokens = null,
        retransmits = 0,
        retransmittedChunks = emptyList(),
        chunksTotal = null,
        importMs = null,
        logLine = null
    )

    @Suppress("LongParameterList")
    private fun report(
        source: String? = null,
        requests: List<TransportRequest> = emptyList(),
        counters: TransportCounters = TransportCounters(0, 0, 0, requests.size, emptyMap()),
        phases: List<TransportPhase> = emptyList(),
        timestamp: TimestampMode = TimestampMode.NONE,
        warnings: List<String> = emptyList()
    ): TransportReport = TransportReport(
        schema = TransportReportParser.SCHEMA,
        source = source,
        requests = requests,
        counters = counters,
        phases = phases,
        evidence = TransportEvidence(timestamp, emptyMap()),
        warnings = warnings
    )
}
