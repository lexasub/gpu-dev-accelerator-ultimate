/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaLaunchValidationLogicTest {

    private val cc86 = OccupancyCalculator.PRESETS.first { it.computeCapability == "8.6" }

    private fun blockFindings(text: String, arch: String? = "sm_86") =
        CudaLaunchValidationLogic.blockSizeFindings(CudaLaunchFacts.parse(text), cc86, arch)

    private fun sharedFindings(text: String, arch: String? = "sm_86") =
        CudaLaunchValidationLogic.sharedMemoryFindings(CudaLaunchFacts.parse(text), cc86, arch)

    @Test
    fun `block size that is not a warp multiple is a weak warning`() {
        val findings = blockFindings("kernel<<<1, 100>>>();")
        assertEquals(1, findings.size)
        assertEquals(CudaLaunchValidationLogic.Severity.WEAK_WARNING, findings.single().severity)
        assertEquals(
            "Block size 100 is not a multiple of the warp size (32)",
            findings.single().message
        )
    }

    @Test
    fun `block size over the arch limit names the configured sm`() {
        val findings = blockFindings("kernel<<<1, 2048>>>();", arch = "sm_86")
        assertEquals(1, findings.size)
        assertEquals(CudaLaunchValidationLogic.Severity.WARNING, findings.single().severity)
        assertEquals("2048 threads/block exceeds sm_86 limit (1024)", findings.single().message)
    }

    @Test
    fun `over-limit message falls back to the device wording without a configured arch`() {
        val findings = blockFindings("kernel<<<1, 2048>>>();", arch = null)
        assertEquals("2048 threads/block exceeds the device limit (1024)", findings.single().message)
    }

    @Test
    fun `zero threads is reported`() {
        val findings = blockFindings("kernel<<<1, dim3(0, 32)>>>();")
        assertEquals("Block size 0 launches no threads", findings.single().message)
        assertEquals(CudaLaunchValidationLogic.Severity.WARNING, findings.single().severity)
    }

    @Test
    fun `valid block sizes produce no findings`() {
        assertTrue(blockFindings("kernel<<<1, 256>>>();").isEmpty())
        assertTrue(blockFindings("kernel<<<1, dim3(16, 16)>>>();").isEmpty())
        // 1024 is the hardware maximum, not over it.
        assertTrue(blockFindings("kernel<<<1, 1024>>>();").isEmpty())
    }

    @Test
    fun `runtime block sizes are never reported`() {
        assertTrue(blockFindings("kernel<<<grid, threads>>>();").isEmpty())
        assertTrue(blockFindings("kernel<<<grid, n * 32>>>();").isEmpty())
    }

    @Test
    fun `static shared memory over 48 KiB is reported at the declaration`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float scratch[128][128];
                a[0] = scratch[0][0];
            }
        """.trimIndent()
        val findings = sharedFindings(text)
        assertEquals(1, findings.size)
        assertTrue(findings.single().message.contains("65536 B"))
        assertTrue(findings.single().message.contains("48 KiB static shared-memory limit on sm_86"))
        assertEquals("__shared__", text.substring(findings.single().startOffset, findings.single().endOffset))
    }

    @Test
    fun `shared memory at exactly 48 KiB is allowed`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float scratch[12288];
            }
        """.trimIndent()
        assertTrue(sharedFindings(text).isEmpty())
    }

    @Test
    fun `unsizable shared memory is not reported`() {
        val text = "__global__ void tile(float* a, int n) { __shared__ float scratch[n]; }"
        assertTrue(sharedFindings(text).isEmpty())
    }

    @Test
    fun `dynamic shared memory in the launch is not a static declaration finding`() {
        val text = "__global__ void tile(float* a) { a[0] = 1.0f; }\nvoid run() { tile<<<1, 256, 100000>>>(); }"
        assertTrue(sharedFindings(text).isEmpty())
    }
}
