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

    private fun measuredFindings(
        text: String,
        usages: Map<String, PtxasResourceUsage.KernelUsage>,
        arch: String? = "sm_86"
    ) = CudaLaunchValidationLogic.sharedMemoryFindings(CudaLaunchFacts.parse(text), cc86, arch, usages)

    private fun boundsFindings(
        text: String,
        usages: Map<String, PtxasResourceUsage.KernelUsage> = emptyMap(),
        arch: String? = "sm_86"
    ) = CudaLaunchValidationLogic.launchBoundsFindings(CudaLaunchFacts.parse(text), cc86, arch, usages)

    private fun usage(name: String, registers: Int, staticSharedBytes: Long) =
        PtxasResourceUsage.KernelUsage(
            functionName = "_Z1${name}Pf",
            kernelName = name,
            registersPerThread = registers,
            staticSharedBytes = staticSharedBytes
        )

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

    @Test
    fun `measured static shared memory over the limit is reported with the ptxas number`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float scratch[1024];
                a[0] = scratch[0];
            }
        """.trimIndent()

        val finding = measuredFindings(text, mapOf("tile" to usage("tile", 24, 65536))).single()

        assertTrue(finding.message.contains("65536 B"))
        assertTrue(finding.message.contains("(ptxas)"))
        assertTrue(finding.message.contains("48 KiB static shared-memory limit on sm_86"))
        assertEquals("__shared__", text.substring(finding.startOffset, finding.endOffset))
    }

    @Test
    fun `measured static shared memory under the limit overrides an oversized declaration`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float scratch[16384];
                a[0] = scratch[0];
            }
        """.trimIndent()

        // The declaration is 64 KiB, but the compiler actually allocated 32 KiB.
        assertTrue(measuredFindings(text, mapOf("tile" to usage("tile", 24, 32768))).isEmpty())
    }

    @Test
    fun `measured static plus dynamic shared memory is checked against the device limit`() {
        val text = """
            __global__ void tile(float* a) { a[0] = 1.0f; }
            void run() { tile<<<1, 256, 100000>>>(); }
        """.trimIndent()

        val finding = measuredFindings(text, mapOf("tile" to usage("tile", 24, 4096))).single()

        assertTrue(finding.message.contains("104096 B"))
        assertTrue(finding.message.contains("limit (101376 B)"))
        assertEquals("__global__", text.substring(finding.startOffset, finding.endOffset))
    }

    @Test
    fun `measured static plus unknown dynamic shared memory is not reported`() {
        val text = """
            __global__ void tile(float* a) { a[0] = 1.0f; }
            void run() { tile<<<1, 256, n>>>(nullptr, n); }
        """.trimIndent()

        assertTrue(measuredFindings(text, mapOf("tile" to usage("tile", 24, 4096))).isEmpty())
    }

    @Test
    fun `launch larger than the declared maxThreads is a warning at the block size`() {
        val text = """
            __global__ void __launch_bounds__(256) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 512>>>(nullptr); }
        """.trimIndent()

        val finding = boundsFindings(text).single()

        assertEquals(CudaLaunchValidationLogic.Severity.WARNING, finding.severity)
        assertEquals("512", text.substring(finding.startOffset, finding.endOffset))
        assertEquals(
            "512 threads/block exceeds __launch_bounds__(256) of kernel 'k'; the launch would fail",
            finding.message
        )
    }

    @Test
    fun `launch within the declared maxThreads is not reported`() {
        val text = """
            __global__ void __launch_bounds__(256) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); k<<<1, dim3(16, 16)>>>(nullptr); }
        """.trimIndent()

        assertTrue(boundsFindings(text).isEmpty())
    }

    @Test
    fun `every over-sized launch of the same kernel is flagged`() {
        val text = """
            __global__ void __launch_bounds__(128) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); k<<<1, 1024>>>(nullptr); }
        """.trimIndent()

        val findings = boundsFindings(text)
        assertEquals(listOf("256", "1024"), findings.map { text.substring(it.startOffset, it.endOffset) })
    }

    @Test
    fun `launch bounds from a define are constant-folded`() {
        val text = """
            #define BLOCK 256
            #define BLOCKS 2
            __global__ void __launch_bounds__(BLOCK, BLOCKS) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, BLOCK * 2>>>(nullptr); }
        """.trimIndent()

        val finding = boundsFindings(text).single()

        assertEquals(CudaLaunchValidationLogic.Severity.WARNING, finding.severity)
        assertTrue(finding.message.contains("512 threads/block exceeds __launch_bounds__(256)"))
    }

    @Test
    fun `runtime launch size and unknown bounds stay silent`() {
        val runtimeLaunch = """
            __global__ void __launch_bounds__(256) k(float* a) { a[0] = 1.0f; }
            void run(int threads) { k<<<1, threads>>>(nullptr); }
        """.trimIndent()
        assertTrue(boundsFindings(runtimeLaunch).isEmpty())

        val unknownBounds = """
            __global__ void __launch_bounds__(MAX_THREADS) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 512>>>(nullptr); }
        """.trimIndent()
        assertTrue(boundsFindings(unknownBounds).isEmpty())
    }

    @Test
    fun `measured registers over the launch-bounds budget is a weak warning`() {
        // 65536 / (256 * 2) = 128 registers per thread; ptxas measured 130.
        val text = """
            __global__ void __launch_bounds__(256, 2) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()

        val finding = boundsFindings(text, mapOf("k" to usage("k", 130, 0))).single()

        assertEquals(CudaLaunchValidationLogic.Severity.WEAK_WARNING, finding.severity)
        assertEquals("__launch_bounds__", text.substring(finding.startOffset, finding.endOffset))
        assertTrue(finding.message.contains("130 regs/thread (ptxas)"))
        assertTrue(finding.message.contains("128 implied by __launch_bounds__(256, 2)"))
        assertTrue(finding.message.contains("65536 regs/SM on sm_86"))
    }

    @Test
    fun `measured registers at or under the launch-bounds budget are not reported`() {
        val text = """
            __global__ void __launch_bounds__(256, 2) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()

        assertTrue(boundsFindings(text, mapOf("k" to usage("k", 128, 0))).isEmpty())
        assertTrue(boundsFindings(text, mapOf("k" to usage("k", 64, 0))).isEmpty())
    }

    @Test
    fun `the register budget needs both a two-argument bound and a ptxas capture`() {
        val oneArgument = """
            __global__ void __launch_bounds__(256) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()
        assertTrue(boundsFindings(oneArgument, mapOf("k" to usage("k", 255, 0))).isEmpty())

        val noCapture = """
            __global__ void __launch_bounds__(256, 2) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()
        assertTrue(boundsFindings(noCapture).isEmpty())
    }

    @Test
    fun `a kernel without launch bounds is never reported`() {
        val text = """
            __global__ void k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 1024>>>(nullptr); }
        """.trimIndent()

        assertTrue(boundsFindings(text, mapOf("k" to usage("k", 255, 0))).isEmpty())
    }
}
