/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

private const val FULL_DOCUMENT = """
{
  "schema": 1,
  "source": "/path/decode.log",
  "requests": [
    {
      "request": "1",
      "kv_bytes": 8388608,
      "credits": 4,
      "imported_tokens": 32,
      "retransmits": 2,
      "retransmitted_chunks": [3, 5],
      "chunks_total": 6,
      "import_ms": 26,
      "log_line": 129,
      "first_token_ms": 42,
      "first_token_line": 131
    }
  ],
  "counters": {
    "lines_scanned": 1452,
    "lines_matched": 27,
    "lines_unmatched": 1425,
    "requests": 1,
    "patterns": { "admitted": 9 }
  },
  "phases": [
    { "name": "prefill", "ms": 1240 },
    { "name": "import", "ms": 26 }
  ],
  "evidence": {
    "timestamp": "epoch-ms",
    "patterns": { "admitted": "line 129: admitted request 1" }
  },
  "warnings": ["budget pattern 'retransmit' matched no log line"]
}
"""

class TransportReportParserTest {

    private fun reportOf(text: String): TransportReport =
        assertInstanceOf(TransportParseResult.Ok::class.java, TransportReportParser.parse(text)).report

    private fun failureOf(text: String): String =
        assertInstanceOf(TransportParseResult.Failed::class.java, TransportReportParser.parse(text)).message

    @Nested
    inner class Documents {

        @Test
        fun `parses a full report`() {
            val report = reportOf(FULL_DOCUMENT)

            assertEquals(1, report.schema)
            assertEquals("/path/decode.log", report.source)

            val request = report.requests.single()
            assertEquals("1", request.id)
            assertEquals(8_388_608L, request.kvBytes)
            assertEquals(4, request.credits)
            assertEquals(32, request.importedTokens)
            assertEquals(2, request.retransmits)
            assertEquals(listOf(3, 5), request.retransmittedChunks)
            assertEquals(6, request.chunksTotal)
            assertEquals(26L, request.importMs)
            assertEquals(129, request.logLine)
            assertEquals(42L, request.firstTokenMs)
            assertEquals(131, request.firstTokenLine)

            assertEquals(1452L, report.counters.linesScanned)
            assertEquals(27L, report.counters.linesMatched)
            assertEquals(1425L, report.counters.linesUnmatched)
            assertEquals(1, report.counters.requests)
            assertEquals(mapOf("admitted" to 9), report.counters.patterns)

            assertEquals(listOf(TransportPhase("prefill", 1240), TransportPhase("import", 26)), report.phases)
            assertEquals(TimestampMode.EPOCH_MS, report.evidence.timestamp)
            assertEquals(mapOf("admitted" to "line 129: admitted request 1"), report.evidence.patterns)
            assertEquals(listOf("budget pattern 'retransmit' matched no log line"), report.warnings)
        }

        @Test
        fun `accepts a document with only a schema`() {
            val report = reportOf("""{"schema": 1}""")

            assertNull(report.source)
            assertNull(report.transport)
            assertTrue(report.requests.isEmpty())
            assertEquals(TransportCounters(0, 0, 0, 0, emptyMap()), report.counters)
            assertTrue(report.phases.isEmpty())
            assertEquals(TransportEvidence(TimestampMode.NONE, emptyMap()), report.evidence)
            assertTrue(report.warnings.isEmpty())
        }

        @Test
        fun `reads optional transport metadata and ignores blanks`() {
            val report = reportOf(
                """{"schema": 1, "transport": {"kind": "ram->vram", "source": "cpu", "destination": " "}}"""
            )

            assertEquals(TransportMeta("ram->vram", source = "cpu", destination = null), report.transport)
        }

        @Test
        fun `rejects a non-object transport metadata value`() {
            assertTrue(failureOf("""{"schema": 1, "transport": "ram->vram"}""").contains("transport"))
        }

        @Test
        fun `accepts an empty requests array`() {
            val report = reportOf("""{"schema": 1, "requests": [], "counters": {"lines_scanned": 12}}""")

            assertTrue(report.requests.isEmpty())
            assertEquals(12L, report.counters.linesScanned)
            assertEquals(0L, report.counters.linesMatched)
        }

        @Test
        fun `rejects a document without a schema`() {
            assertTrue(failureOf("""{"source": "/tmp/decode.log"}""").contains("schema"))
        }

        @Test
        fun `rejects another schema version`() {
            assertTrue(failureOf("""{"schema": 2}""").contains("schema"))
        }

        @Test
        fun `rejects malformed JSON`() {
            assertTrue(failureOf("{\"schema\": 1").contains("JSON"))
        }

        @Test
        fun `ignores unknown top-level keys`() {
            val report = reportOf("""{"schema": 1, "budget": ["ignored"], "extra": {"nested": true}}""")

            assertEquals(1, report.schema)
            assertTrue(report.warnings.isEmpty())
        }

        @Test
        fun `accepts explicit nulls as absent fields`() {
            val report = reportOf(
                """
                {
                  "schema": 1,
                  "source": null,
                  "requests": [{
                    "request": "7",
                    "kv_bytes": null,
                    "retransmitted_chunks": null,
                    "first_token_ms": null,
                    "first_token_line": null
                  }],
                  "counters": null,
                  "phases": null,
                  "evidence": null,
                  "warnings": null
                }
                """.trimIndent()
            )

            assertNull(report.source)
            val request = report.requests.single()
            assertEquals("7", request.id)
            assertNull(request.kvBytes)
            assertNull(request.firstTokenMs)
            assertNull(request.firstTokenLine)
            assertTrue(request.retransmittedChunks.isEmpty())
            assertEquals(0, request.retransmits)
            assertEquals(0L, report.counters.linesScanned)
            assertTrue(report.counters.patterns.isEmpty())
            assertTrue(report.phases.isEmpty())
            assertEquals(TimestampMode.NONE, report.evidence.timestamp)
            assertTrue(report.warnings.isEmpty())
        }
    }

    @Nested
    inner class Requests {

        @Test
        fun `rejects a string where a byte count belongs`() {
            val message = failureOf("""{"schema": 1, "requests": [{"request": "1", "kv_bytes": "8388608"}]}""")
            assertTrue(message.contains("kv_bytes"), message)
        }

        @Test
        fun `rejects an object where the requests array belongs`() {
            assertTrue(failureOf("""{"schema": 1, "requests": {}}""").contains("requests"))
        }

        @Test
        fun `rejects a fractional millisecond value`() {
            val message = failureOf("""{"schema": 1, "requests": [{"request": "1", "import_ms": 26.5}]}""")
            assertTrue(message.contains("import_ms"), message)
        }

        @Test
        fun `accepts an integral floating-point number`() {
            val report = reportOf("""{"schema": 1, "requests": [{"request": "1", "import_ms": 26.0}]}""")
            assertEquals(26L, report.requests.single().importMs)
        }

        @Test
        fun `rejects a request without an id`() {
            val message = failureOf("""{"schema": 1, "requests": [{"kv_bytes": 1024}]}""")
            assertTrue(message.contains("requests[0].request"), message)
        }

        @Test
        fun `rejects a non-numeric retransmitted chunk by index`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "retransmitted_chunks": [3, "5"]}]}"""
            )
            assertTrue(message.contains("retransmitted_chunks[1]"), message)
        }

        @Test
        fun `keeps duplicate request ids and warns`() {
            val report = reportOf("""{"schema": 1, "requests": [{"request": "1"}, {"request": "1"}]}""")

            assertEquals(listOf("1", "1"), report.requests.map { it.id })
            assertEquals(1, report.warnings.count { it.contains("duplicate") })
        }
    }

    @Nested
    inner class FirstToken {

        @Test
        fun `leaves first-token fields null when absent`() {
            val request = reportOf("""{"schema": 1, "requests": [{"request": "1"}]}""").requests.single()

            assertNull(request.firstTokenMs)
            assertNull(request.firstTokenLine)
        }

        @Test
        fun `parses first-token fields independently`() {
            val report = reportOf(
                """
                {
                  "schema": 1,
                  "requests": [
                    {"request": "1", "first_token_ms": 42},
                    {"request": "2", "first_token_line": 131},
                    {"request": "3", "first_token_ms": 0, "first_token_line": 0}
                  ]
                }
                """.trimIndent()
            )

            val (first, second, third) = report.requests
            assertEquals(42L, first.firstTokenMs)
            assertNull(first.firstTokenLine)
            assertNull(second.firstTokenMs)
            assertEquals(131, second.firstTokenLine)
            assertEquals(0L, third.firstTokenMs)
            assertEquals(0, third.firstTokenLine)
        }

        @Test
        fun `rejects a negative first-token latency`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "first_token_ms": -1}]}"""
            )
            assertTrue(message.contains("requests[0].first_token_ms"), message)
        }

        @Test
        fun `rejects a negative first-token line`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "first_token_line": -5}]}"""
            )
            assertTrue(message.contains("requests[0].first_token_line"), message)
        }

        @Test
        fun `rejects a fractional first-token value`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "first_token_ms": 12.5}]}"""
            )
            assertTrue(message.contains("requests[0].first_token_ms"), message)
        }

        @Test
        fun `rejects a fractional first-token line`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "first_token_line": 12.5}]}"""
            )
            assertTrue(message.contains("requests[0].first_token_line"), message)
        }

        @Test
        fun `rejects a string first-token value`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "first_token_ms": "42"}]}"""
            )
            assertTrue(message.contains("requests[0].first_token_ms"), message)
        }

        @Test
        fun `rejects a string first-token line`() {
            val message = failureOf(
                """{"schema": 1, "requests": [{"request": "1", "first_token_line": "131"}]}"""
            )
            assertTrue(message.contains("requests[0].first_token_line"), message)
        }
    }

    @Nested
    inner class Evidence {

        @Test
        fun `warns about an unknown timestamp mode`() {
            val report = reportOf("""{"schema": 1, "evidence": {"timestamp": "wall-clock"}}""")

            assertEquals(TimestampMode.NONE, report.evidence.timestamp)
            assertEquals(1, report.warnings.size)
            assertTrue(report.warnings.single().contains("wall-clock"))
        }
    }

    @Test
    fun `every parsed field equals the source document`() {
        val source = JsonParser.parseString(FULL_DOCUMENT).asJsonObject
        val report = reportOf(FULL_DOCUMENT)

        assertEquals(source.get("schema").asInt, report.schema)
        assertEquals(source.get("source").asString, report.source)

        val requestJson = source.getAsJsonArray("requests")[0].asJsonObject
        val request = report.requests.single()
        assertEquals(requestJson.get("request").asString, request.id)
        assertEquals(requestJson.get("kv_bytes").asLong, request.kvBytes)
        assertEquals(requestJson.get("credits").asInt, request.credits)
        assertEquals(requestJson.get("imported_tokens").asInt, request.importedTokens)
        assertEquals(requestJson.get("retransmits").asInt, request.retransmits)
        assertEquals(requestJson.getAsJsonArray("retransmitted_chunks").map { it.asInt }, request.retransmittedChunks)
        assertEquals(requestJson.get("chunks_total").asInt, request.chunksTotal)
        assertEquals(requestJson.get("import_ms").asLong, request.importMs)
        assertEquals(requestJson.get("log_line").asInt, request.logLine)
        assertEquals(requestJson.get("first_token_ms").asLong, request.firstTokenMs)
        assertEquals(requestJson.get("first_token_line").asInt, request.firstTokenLine)

        val countersJson = source.getAsJsonObject("counters")
        assertEquals(countersJson.get("lines_scanned").asLong, report.counters.linesScanned)
        assertEquals(countersJson.get("lines_matched").asLong, report.counters.linesMatched)
        assertEquals(countersJson.get("lines_unmatched").asLong, report.counters.linesUnmatched)
        assertEquals(countersJson.get("requests").asInt, report.counters.requests)
        val patternsJson = countersJson.getAsJsonObject("patterns")
        assertEquals(
            patternsJson.entrySet().associate { (key, value) -> key to value.asInt },
            report.counters.patterns
        )

        val phases = source.getAsJsonArray("phases").map { element ->
            val phase = element.asJsonObject
            TransportPhase(phase.get("name").asString, phase.get("ms").asLong)
        }
        assertEquals(phases, report.phases)

        val evidenceJson = source.getAsJsonObject("evidence")
        assertEquals(evidenceJson.get("timestamp").asString, "epoch-ms")
        assertEquals(TimestampMode.EPOCH_MS, report.evidence.timestamp)
        val evidencePatterns = evidenceJson.getAsJsonObject("patterns")
        assertEquals(
            evidencePatterns.entrySet().associate { (key, value) -> key to value.asString },
            report.evidence.patterns
        )

        assertEquals(source.getAsJsonArray("warnings").map { it.asString }, report.warnings)
    }
}
