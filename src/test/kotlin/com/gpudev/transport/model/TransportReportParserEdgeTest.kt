/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TransportReportParserEdgeTest {

    private fun reportOf(text: String): TransportReport =
        assertInstanceOf(TransportParseResult.Ok::class.java, TransportReportParser.parse(text)).report

    private fun failureOf(text: String): String =
        assertInstanceOf(TransportParseResult.Failed::class.java, TransportReportParser.parse(text)).message

    @Test
    fun `rejects blank and whitespace-only input`() {
        assertEquals("the report is empty", failureOf(""))
        assertEquals("the report is empty", failureOf(" \n\t\r "))
    }

    @Test
    fun `rejects a non-object root`() {
        assertEquals("the report must be a JSON object", failureOf("[]"))
        assertEquals("the report must be a JSON object", failureOf("\"text\""))
        assertEquals("the report must be a JSON object", failureOf("null"))
        assertEquals("the report must be a JSON object", failureOf("1"))
    }

    @Test
    fun `rejects an explicit null schema`() {
        assertEquals("schema must be an integer", failureOf("""{"schema": null}"""))
    }

    @Test
    fun `rejects a wrong-typed schema`() {
        assertEquals("schema must be an integer", failureOf("""{"schema": "1"}"""))
        assertEquals("schema must be an integer", failureOf("""{"schema": 1.5}"""))
    }

    @Test
    fun `rejects deeply nested JSON without crashing`() {
        val depth = 50_000
        val text = "{\"schema\": 1, \"unknown\": " + "[".repeat(depth) + "0" + "]".repeat(depth) + "}"

        assertEquals("not valid JSON", failureOf(text))
    }

    @Test
    fun `ignores unknown top-level keys with nested values`() {
        val report = reportOf("""{"schema": 1, "budget": ["a"], "extra": {"nested": [1, 2]}}""")

        assertEquals(1, report.schema)
        assertTrue(report.requests.isEmpty())
        assertTrue(report.warnings.isEmpty())
    }

    @Test
    fun `warns for each duplicate request id beyond the first`() {
        val report = reportOf(
            """{"schema": 1, "requests": [{"request": "a"}, {"request": "a"}, {"request": "a"}]}"""
        )

        assertEquals(listOf("a", "a", "a"), report.requests.map { it.id })
        assertEquals(2, report.warnings.size)
        assertTrue(report.warnings.any { it.contains("requests[1]") }, report.warnings.toString())
        assertTrue(report.warnings.any { it.contains("requests[2]") }, report.warnings.toString())
    }

    @Test
    fun `tolerates explicit null requests counters phases and warnings`() {
        val report = reportOf(
            """{"schema": 1, "requests": null, "counters": null, "phases": null, "warnings": null}"""
        )

        assertTrue(report.requests.isEmpty())
        assertEquals(TransportCounters(0, 0, 0, 0, emptyMap()), report.counters)
        assertTrue(report.phases.isEmpty())
        assertTrue(report.warnings.isEmpty())
        assertNull(report.source)
    }

    @Test
    fun `rejects a non-object request entry`() {
        val message = failureOf("""{"schema": 1, "requests": [{"request": "1"}, "bad"]}""")

        assertEquals("requests[1] must be an object", message)
    }

    @Test
    fun `rejects wrong-typed counters fields`() {
        assertEquals(
            "counters.lines_scanned must be an integer",
            failureOf("""{"schema": 1, "counters": {"lines_scanned": "12"}}""")
        )
        assertEquals(
            "counters.requests must be an integer",
            failureOf("""{"schema": 1, "counters": {"requests": 1.5}}""")
        )
        assertEquals(
            "counters.patterns.admitted must be an integer",
            failureOf("""{"schema": 1, "counters": {"patterns": {"admitted": "9"}}}""")
        )
    }

    @Test
    fun `rejects a non-object phase entry`() {
        assertEquals(
            "phases[0] must be an object",
            failureOf("""{"schema": 1, "phases": ["prefill"]}""")
        )
    }

    @Test
    fun `rejects a phase missing its name`() {
        assertEquals(
            "phases[0].name is required",
            failureOf("""{"schema": 1, "phases": [{"ms": 10}]}""")
        )
    }

    @Test
    fun `rejects a phase missing its duration`() {
        assertEquals(
            "phases[0].ms is required",
            failureOf("""{"schema": 1, "phases": [{"name": "prefill"}]}""")
        )
        assertEquals(
            "phases[0].ms is required",
            failureOf("""{"schema": 1, "phases": [{"name": "prefill", "ms": null}]}""")
        )
    }

    @Test
    fun `rejects a fractional value for an int field`() {
        val message = failureOf("""{"schema": 1, "requests": [{"request": "1", "credits": 4.5}]}""")

        assertEquals("requests[0].credits must be an integer", message)
    }
}
