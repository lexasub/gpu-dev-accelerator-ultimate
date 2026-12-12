/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SanitizerOutputParserTest {

    @Test
    fun `parses error summary and findings`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Invalid __global__ write of size 4 bytes
            =========     at 0x70 in kernel(float*)
            ========= Leaked 1024 bytes at 0x7f0042000000
            ========= ERROR SUMMARY: 2 errors
        """.trimIndent()
        val summary = SanitizerOutputParser.parse(output)
        assertEquals(2, summary.errorCount)
        assertEquals(2, summary.findings.size)
        assertTrue(summary.findings[0].startsWith("Invalid __global__ write"))
    }

    @Test
    fun `clean run reports zero errors`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= ERROR SUMMARY: 0 errors
        """.trimIndent()
        val summary = SanitizerOutputParser.parse(output)
        assertEquals(0, summary.errorCount)
        assertTrue(summary.findings.isEmpty())
        assertTrue(summary.isClean)
    }

    @Test
    fun `missing summary yields minus one`() {
        val summary = SanitizerOutputParser.parse("garbage output")
        assertEquals(-1, summary.errorCount)
        assertFalse(summary.hasErrors)
        assertFalse(summary.isClean)
    }

    @Test
    fun `memcheck blocks carry type counts source location and function`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Invalid __global__ write of size 4 bytes
            =========     at unaligned_kernel():0x160 in /home/dev/app/src/app.cu:6
            =========     by thread (0,0,0) in block (0,0,0)
            =========     Address 0x7f6510c00001 is misaligned
            ========= Leaked 1,024 bytes at 0x7879c0800000
            ========= ERROR SUMMARY: 2 errors
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(2, summary.errorCount)
        assertEquals(2, summary.occurrences.size)
        val invalid = summary.occurrences[0]
        assertEquals(SanitizerOutputParser.ErrorType.INVALID_ACCESS, invalid.type)
        assertEquals("/home/dev/app/src/app.cu:6", invalid.location)
        assertEquals("unaligned_kernel", invalid.function)
        assertEquals(
            mapOf(
                SanitizerOutputParser.ErrorType.INVALID_ACCESS to 1,
                SanitizerOutputParser.ErrorType.LEAK to 1
            ),
            summary.typeCounts
        )
        assertEquals("2 error(s)", summary.headline)
    }

    @Test
    fun `device backtrace frames are attributed to the first finding`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Invalid __global__ read of size 8 bytes
            =========     at 0x90 in out_of_bounds_kernel(float*, int)
            =========     by thread (32,0,0) in block (0,0,0)
            =========     Saved host backtrace up to driver entry point at kernel launch time
            =========         Host Frame: run_out_of_bounds() [0xadb6] in /home/dev/app/src/main.cu:44
            ========= ERROR SUMMARY: 1 error
        """.trimIndent()

        val occurrence = SanitizerOutputParser.parse(output).occurrences.single()

        assertEquals(SanitizerOutputParser.ErrorType.INVALID_ACCESS, occurrence.type)
        assertEquals("/home/dev/app/src/main.cu:44", occurrence.location)
        assertEquals("out_of_bounds_kernel", occurrence.function)
    }

    @Test
    fun `racecheck hazard reports a race and the racecheck summary count`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= ERROR: Potential WAW hazard detected at __shared__ 0x0 in block (0,0,0) :
            =========     Write Thread (0,0,0) at WAW()+0x2f0 in raceWAW.cu:20
            =========     Write Thread (1,0,0) at WAW()+0x2f0 in raceWAW.cu:20
            =========     Current Value : 1, Incoming Value : 2
            ========= RACECHECK SUMMARY: 1 hazard displayed (1 error, 0 warnings)
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(1, summary.errorCount)
        val occurrence = summary.occurrences.single()
        assertEquals(SanitizerOutputParser.ErrorType.RACE, occurrence.type)
        assertEquals("raceWAW.cu:20", occurrence.location)
        assertEquals("WAW", occurrence.function)
    }

    @Test
    fun `racecheck analysis warnings are counted as race hazards`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= WARNING: Race reported between Write access at RAW()+0xf0 in raceGroupBasic.cu:40
            =========     and Read access at RAW()+0x280 in raceGroupBasic:46 [4 hazards]
            ========= RACECHECK SUMMARY: 4 hazards displayed (4 errors, 0 warnings)
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(4, summary.errorCount)
        assertEquals(1, summary.occurrences.size)
        assertEquals(SanitizerOutputParser.ErrorType.RACE, summary.occurrences.single().type)
        assertEquals("raceGroupBasic.cu:40", summary.occurrences.single().location)
    }

    @Test
    fun `synccheck barrier errors and initcheck uninitialized reads are classified`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Barrier error detected. Divergent thread(s) in warp
            =========     at ThreadDivergence(int *, int)+0xf0 in divergence.cu:79
            =========     by thread (37,0,0) in block (0,0,0)
            ========= Uninitialized __global__ memory read of size 4 bytes
            =========     at mult(int *, int *, int)+0x60
            ========= ERROR SUMMARY: 2 errors
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(
            mapOf(
                SanitizerOutputParser.ErrorType.SYNC to 1,
                SanitizerOutputParser.ErrorType.UNINITIALIZED to 1
            ),
            summary.typeCounts
        )
        assertEquals("divergence.cu:79", summary.occurrences[0].location)
        assertEquals("ThreadDivergence", summary.occurrences[0].function)
        assertNull(summary.occurrences[1].location)
    }

    @Test
    fun `api errors and leak summary are parsed`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Program hit cudaErrorInvalidValue (error 1) due to cudaMemcpy on CUDA API call
            =========     Host Frame: main [0xae61] in /home/dev/app/src/main.cu:12
            ========= LEAK SUMMARY: 2,048 bytes leaked in 2 allocations
            ========= ERROR SUMMARY: 3 errors
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(3, summary.errorCount)
        assertEquals(2048L, summary.leakedBytes)
        assertEquals(2, summary.leakAllocations)
        assertEquals(SanitizerOutputParser.ErrorType.API, summary.occurrences.single().type)
        assertEquals("/home/dev/app/src/main.cu:12", summary.occurrences.single().location)
        assertEquals("main", summary.occurrences.single().function)
    }

    @Test
    fun `program stdout without the sanitizer prefix is not treated as a finding`() {
        val output = """
            ========= COMPUTE-SANITIZER
            Invalid input, but this is application output
            ========= ERROR SUMMARY: 0 errors
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(0, summary.errorCount)
        assertTrue(summary.occurrences.isEmpty())
    }

    @Test
    fun `truncated output keeps parsed findings and reports no summary`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Invalid __shared__ write of size 4 bytes
            =========     at kernel()+0x40 in kernel.cu:12
            =========     by thread (0,0,0) in block (0,0,
        """.trimIndent()

        val summary = SanitizerOutputParser.parse(output)

        assertEquals(-1, summary.errorCount)
        assertEquals(1, summary.occurrences.size)
        assertEquals("kernel.cu:12", summary.occurrences.single().location)
        assertTrue(summary.headline.contains("No ERROR SUMMARY"))
    }

    @Test
    fun `console report states the verdict counts and clickable locations`() {
        val output = """
            ========= COMPUTE-SANITIZER
            ========= Invalid __global__ write of size 4 bytes
            =========     at kernel():0x160 in /home/dev/app/src/app.cu:6
            ========= Leaked 1,024 bytes at 0x7879c0800000
            ========= ERROR SUMMARY: 2 errors
        """.trimIndent()
        val summary = SanitizerOutputParser.parse(output)

        val report = SanitizerOutputParser.consoleReport(summary, SanitizerCheck.MEMCHECK)

        assertTrue(report.startsWith("compute-sanitizer · Memcheck: 2 error(s)"))
        assertTrue(report.contains("1 × invalid access"))
        assertTrue(report.contains("1 × memory leak"))
        assertTrue(report.contains("/home/dev/app/src/app.cu:6"))
        assertTrue(report.contains("(kernel)"))
    }

    @Test
    fun `console report for a clean run says no errors`() {
        val summary = SanitizerOutputParser.parse("========= ERROR SUMMARY: 0 errors")

        val report = SanitizerOutputParser.consoleReport(summary, SanitizerCheck.RACECHECK)

        assertTrue(report.contains("Racecheck: No errors"))
        assertFalse(report.contains("First occurrences"))
    }
}
