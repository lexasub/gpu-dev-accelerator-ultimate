/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TransportProvenanceTest {
    private fun report(
        source: String? = "/path/decode.log",
        timestamp: TimestampMode = TimestampMode.ISO,
        requests: List<TransportRequest> = listOf(request()),
        phases: List<TransportPhase> = listOf(TransportPhase("prefill", 1240), TransportPhase("import", 26)),
        warnings: List<String> = emptyList()
    ): TransportReport = TransportReport(
        schema = 1,
        source = source,
        requests = requests,
        counters = TransportCounters(1452, 27, 1425, requests.size, mapOf("admitted" to 9)),
        phases = phases,
        evidence = TransportEvidence(timestamp, emptyMap()),
        warnings = warnings
    )

    private fun request(id: String = "1"): TransportRequest = TransportRequest(
        id = id,
        kvBytes = 8_388_608L,
        credits = 4,
        importedTokens = 32,
        retransmits = 2,
        retransmittedChunks = listOf(3, 5),
        chunksTotal = 6,
        importMs = 26L,
        logLine = 129
    )

    @Test
    fun `full report yields source timestamp counts dominant phase and a compact line`() {
        val summary = TransportProvenance.summary(report(requests = listOf(request("1"), request("2"))))

        assertEquals("/path/decode.log", summary.source)
        assertEquals("ISO 8601", summary.timestamp)
        assertEquals(2, summary.requestCount)
        assertEquals(0, summary.warningCount)
        assertNull(summary.unattributedCredits)
        assertNull(summary.unattributedTokens)
        assertEquals(DominantPhase("prefill", 1240L, 1240.0 * 100.0 / 1266.0), summary.dominantPhase)
        assertEquals(
            "source: /path/decode.log · timestamps: ISO 8601 · requests: 2 · warnings: 0 · " +
                "unattributed: — · dominant: prefill 1240 ms (97.9%)",
            TransportProvenance.line(summary)
        )
    }

    @Test
    fun `missing or blank source reports source not reported`() {
        for (source in listOf(null, "", "   ")) {
            val summary = TransportProvenance.summary(report(source = source))

            assertEquals("source not reported", summary.source)
            assertEquals(true, TransportProvenance.line(summary).startsWith("source: source not reported · "))
        }
    }

    @Test
    fun `no phases leaves dominant phase null and renders a dash`() {
        val summary = TransportProvenance.summary(report(phases = emptyList()))

        assertNull(summary.dominantPhase)
        assertEquals(
            "source: /path/decode.log · timestamps: ISO 8601 · requests: 1 · warnings: 0 · " +
                "unattributed: — · dominant: —",
            TransportProvenance.line(summary)
        )
    }

    @Test
    fun `warnings are counted and unattributed mentions are flagged without negation false positives`() {
        val summary = TransportProvenance.summary(
            report(
                warnings = listOf(
                    "budget pattern 'retransmit' matched no log line",
                    "Unattributed credits on line 17",
                    "no unattributed tokens reported"
                )
            )
        )

        assertEquals(3, summary.warningCount)
        assertEquals(true, summary.unattributedCredits)
        assertNull(summary.unattributedTokens)
        assertEquals(
            "source: /path/decode.log · timestamps: ISO 8601 · requests: 1 · warnings: 3 · " +
                "unattributed: credits · dominant: prefill 1240 ms (97.9%)",
            TransportProvenance.line(summary)
        )
    }

    @Test
    fun `a single warning mentioning both metrics flags both`() {
        val summary = TransportProvenance.summary(report(warnings = listOf("2 unattributed tokens and credits")))

        assertEquals(true, summary.unattributedCredits)
        assertEquals(true, summary.unattributedTokens)
        assertEquals(true, TransportProvenance.line(summary).contains("unattributed: credits, tokens"))
    }

    @Test
    fun `timestamp none stays explicitly none`() {
        val summary = TransportProvenance.summary(report(timestamp = TimestampMode.NONE))

        assertEquals("none", summary.timestamp)
        assertEquals(true, TransportProvenance.line(summary).contains("timestamps: none"))
    }
}
