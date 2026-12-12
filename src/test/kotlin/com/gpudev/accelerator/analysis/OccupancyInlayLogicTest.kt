/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OccupancyInlayLogicTest {

    private val cc86 = OccupancyCalculator.PRESETS.first { it.computeCapability == "8.6" }

    private fun hints(text: String) = OccupancyInlayLogic.hints(CudaLaunchFacts.parse(text), cc86)

    @Test
    fun `register-limited launch shows a percentage and the register limit`() {
        val text = """
            __global__ void __launch_bounds__(256, 2) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()
        // 128 regs/thread -> 2 blocks of 8 warps on CC 8.6 (48 warps/SM) -> 33%.
        assertEquals(listOf("~33% occ · regs limit"), hints(text).map { it.text })
    }

    @Test
    fun `shared-memory-limited launch names shared memory`() {
        val text = """
            __global__ void __launch_bounds__(128, 8) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 128>>>(nullptr); }
        """.trimIndent()
        assertEquals(listOf("~67% occ · regs limit"), hints(text).map { it.text })

        val withShared = """
            __global__ void __launch_bounds__(128, 8) k(float* a) {
                __shared__ float tile[6144];
                a[0] = tile[0];
            }
            void run() { k<<<1, 128>>>(nullptr); }
        """.trimIndent()
        // 24 KiB per block -> 4 blocks of 4 warps = 16/48 warps = 33%, shared memory is the limit.
        assertEquals(listOf("~33% occ · smem limit"), hints(withShared).map { it.text })
    }

    @Test
    fun `constant dynamic shared memory participates in the estimate`() {
        val text = """
            __global__ void __launch_bounds__(128, 8) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 128, 48 * 1024>>>(nullptr); }
        """.trimIndent()
        // 48 KiB per block -> 2 blocks of 4 warps = 8/48 warps = 17%, shared memory is the limit.
        assertEquals(listOf("~17% occ · smem limit"), hints(text).map { it.text })
    }

    @Test
    fun `without launch bounds the hint asks for registers instead of inventing a number`() {
        val text = """
            __global__ void k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()
        assertEquals(listOf(OccupancyInlayLogic.NEEDS_REGISTERS), hints(text).map { it.text })
    }

    @Test
    fun `unsizable shared memory asks for the shared memory size`() {
        val text = """
            __global__ void __launch_bounds__(128, 8) k(float* a, int n) {
                __shared__ float tile[n];
                a[0] = tile[0];
            }
            void run() { k<<<1, 128>>>(nullptr, 128); }
        """.trimIndent()
        assertEquals(listOf(OccupancyInlayLogic.NEEDS_SHARED_MEMORY), hints(text).map { it.text })
    }

    @Test
    fun `runtime block size produces no hint`() {
        val text = """
            __global__ void k(float* a) { a[0] = 1.0f; }
            void run() { k<<<grid, threads>>>(nullptr); }
        """.trimIndent()
        assertTrue(hints(text).isEmpty())
    }

    @Test
    fun `hints are anchored after each launch`() {
        val text = """
            __global__ void k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 256>>>(nullptr); }
        """.trimIndent()
        val hint = hints(text).single()
        assertEquals(text.indexOf(">>>") + 3, hint.offset)
    }

    @Test
    fun `oversized block reports zero occupancy and the block size limit`() {
        val text = """
            __global__ void __launch_bounds__(1024, 1) k(float* a) { a[0] = 1.0f; }
            void run() { k<<<1, 2048>>>(nullptr); }
        """.trimIndent()
        assertEquals(listOf("0% occ · block size limit"), hints(text).map { it.text })
    }

    @Test
    fun `limit labels are stable`() {
        assertEquals("regs", OccupancyInlayLogic.limitLabel("registers"))
        assertEquals("smem", OccupancyInlayLogic.limitLabel("shared memory"))
        assertEquals("smem", OccupancyInlayLogic.limitLabel("shared memory per block exceeds device limit (101376)"))
        assertEquals("warp", OccupancyInlayLogic.limitLabel("max warps per SM"))
        assertEquals("block", OccupancyInlayLogic.limitLabel("max blocks per SM"))
    }
}
