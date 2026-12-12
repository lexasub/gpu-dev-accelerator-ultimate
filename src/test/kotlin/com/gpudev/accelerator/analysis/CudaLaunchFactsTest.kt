/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaLaunchFactsTest {

    private val cc86 = OccupancyCalculator.PRESETS.first { it.computeCapability == "8.6" }

    @Test
    fun `block arguments from literals dim3 and macros`() {
        val text = """
            #define TILE 16
            constexpr int THREADS = 256;
            void run(float* d) {
                kernel<<<1, 512>>>(d);
                kernel<<<1, dim3(TILE, TILE)>>>(d);
                kernel<<<1, THREADS>>>(d);
                kernel<<<1, THREADS / 2>>>(d);
            }
        """.trimIndent()
        val launches = CudaLaunchFacts.parse(text).launches
        assertEquals(listOf(512, 256, 256, 128), launches.map { it.blockThreads })
        assertTrue(launches.all { it.kernelName == "kernel" })
    }

    @Test
    fun `grid dims do not leak into the block size`() {
        val text = "kernel<<<dim3(4, 4), dim3(8, 8, 2)>>>();"
        val launch = CudaLaunchFacts.parse(text).launches.single()
        assertEquals(128, launch.blockThreads)
        assertEquals("kernel", launch.kernelName)
    }

    @Test
    fun `runtime values stay unknown instead of guessing`() {
        val text = "kernel<<<grid, threads, sharedBytes>>>();"
        val launch = CudaLaunchFacts.parse(text).launches.single()
        assertNull(launch.blockThreads)
        assertTrue(launch.hasDynamicArgument)
        assertNull(launch.dynamicSharedBytes)
    }

    @Test
    fun `the third launch argument is dynamic shared memory`() {
        val text = "kernel<<<1, 128, 48 * 1024>>>();"
        val launch = CudaLaunchFacts.parse(text).launches.single()
        assertEquals(128, launch.blockThreads)
        assertEquals(49152L, launch.dynamicSharedBytes)
    }

    @Test
    fun `launch end offset points right after the closing brackets`() {
        val text = "kernel<<<1, 256>>>(d);"
        val launch = CudaLaunchFacts.parse(text).launches.single()
        assertEquals(text.indexOf(">>>") + 3, launch.launchEnd)
    }

    @Test
    fun `launches inside comments and strings are ignored`() {
        val text = """
            // kernel<<<1, 100>>>();
            /* kernel<<<1, 200>>>(); */
            const char* s = "kernel<<<1, 300>>>()";
            real<<<1, 256>>>();
        """.trimIndent()
        val launches = CudaLaunchFacts.parse(text).launches
        assertEquals(1, launches.size)
        assertEquals(256, launches.single().blockThreads)
    }

    @Test
    fun `static shared memory sums declarations of the kernel`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float lhs[32][32];
                __shared__ int rhs[64];
                a[threadIdx.x] = lhs[0][0] + rhs[0];
            }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)
        val kernel = parsed.kernels.single()
        assertEquals("tile", kernel.name)
        val usage = parsed.sharedMemory(kernel)
        assertTrue(usage.complete)
        assertEquals(32L * 32 * 4 + 64L * 4, usage.bytes)
    }

    @Test
    fun `multiple declarators in one shared statement are all counted`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float left[16], right[16];
            }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)
        val usage = parsed.sharedMemory(parsed.kernels.single())
        assertTrue(usage.complete)
        assertEquals(128L, usage.bytes)
    }

    @Test
    fun `static shared memory with a runtime bound is incomplete`() {
        val text = """
            __global__ void tile(float* a, int n) {
                __shared__ float scratch[n];
            }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)
        val usage = parsed.sharedMemory(parsed.kernels.single())
        assertFalse(usage.complete)
    }

    @Test
    fun `extern shared memory is dynamic and does not count as static`() {
        val text = """
            __global__ void tile(float* a) {
                extern __shared__ float scratch[];
                scratch[0] = 1.0f;
            }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)
        val usage = parsed.sharedMemory(parsed.kernels.single())
        assertTrue(usage.complete)
        assertEquals(0L, usage.bytes)
    }

    @Test
    fun `nested shared declarations are ignored to avoid double counting`() {
        val text = """
            __global__ void tile(float* a) {
                __shared__ float top[8];
                if (a) {
                    __shared__ float nested[1024];
                }
            }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)
        val usage = parsed.sharedMemory(parsed.kernels.single())
        assertTrue(usage.complete)
        assertEquals(32L, usage.bytes)
    }

    @Test
    fun `each kernel reports its own shared memory`() {
        val text = """
            __global__ void a() { __shared__ float tile[8]; }
            __global__ void b() { __shared__ float tile[16]; }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)
        assertEquals(2, parsed.kernels.size)
        assertEquals(32L, parsed.sharedMemory(parsed.findKernel("a")!!).bytes)
        assertEquals(64L, parsed.sharedMemory(parsed.findKernel("b")!!).bytes)
    }

    @Test
    fun `launch bounds give a register budget`() {
        val text = "__global__ void __launch_bounds__(256, 2) k(float* a) { a[0] = 1.0f; }"
        val parsed = CudaLaunchFacts.parse(text)
        assertNotNull(parsed.findKernel("k"))
        // 65536 registers / (256 threads * 2 blocks) = 128 registers per thread.
        assertEquals(128, parsed.registerBudget("k", cc86))
    }

    @Test
    fun `missing launch bounds leave the register count unknown`() {
        val text = "__global__ void k(float* a) { a[0] = 1.0f; }"
        val parsed = CudaLaunchFacts.parse(text)
        assertNull(parsed.registerBudget("k", cc86))
    }

    @Test
    fun `launch bounds keep the one-argument form and point at the token`() {
        val text = "__global__ void __launch_bounds__(512) k(float* a) { a[0] = 1.0f; }"
        val parsed = CudaLaunchFacts.parse(text)

        val bounds = parsed.launchBounds("k")!!
        assertEquals(512, bounds.maxThreadsPerBlock)
        assertNull(bounds.minBlocksPerSm)
        assertEquals("__launch_bounds__", text.substring(bounds.range.first, bounds.range.last + 1))
        assertNull(parsed.registerBudget("k", cc86))
    }

    @Test
    fun `launch bounds accept defines and ignore a third cluster argument`() {
        val text = """
            #define BLOCK 256
            __global__ void __launch_bounds__(BLOCK, 2, 8) k(float* a) { a[0] = 1.0f; }
        """.trimIndent()
        val parsed = CudaLaunchFacts.parse(text)

        val bounds = parsed.launchBounds("k")!!
        assertEquals(256, bounds.maxThreadsPerBlock)
        assertEquals(2, bounds.minBlocksPerSm)
    }

    @Test
    fun `non-constant launch bounds stay unknown`() {
        val text = "__global__ void __launch_bounds__(MAX_THREADS, 2) k(float* a) { a[0] = 1.0f; }"
        val parsed = CudaLaunchFacts.parse(text)

        assertNull(parsed.launchBounds("k"))
    }

    @Test
    fun `expression evaluator handles arithmetic and unknown names`() {
        val constants = mapOf("BLOCK" to 256L)
        assertEquals(512L, CudaLaunchFacts.evaluate("BLOCK * 2", constants))
        assertEquals(256L, CudaLaunchFacts.evaluate("0x100", constants))
        assertEquals(3L, CudaLaunchFacts.evaluate("16 / 4 - 1", constants))
        assertNull(CudaLaunchFacts.evaluate("BLOCK * n", constants))
        assertNull(CudaLaunchFacts.evaluate("16 / 0", constants))
    }
}
