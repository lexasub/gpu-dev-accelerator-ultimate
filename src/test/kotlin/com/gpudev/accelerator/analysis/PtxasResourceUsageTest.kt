/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PtxasResourceUsageTest {

    @Test
    fun `single entry function reports registers, static smem and zero spills`() {
        val output = """
            ptxas info    : 1536 bytes gmem
            ptxas info    : Compiling entry function '_Z6kernelPf' for 'sm_86'
            ptxas info    : Function properties for _Z6kernelPf
                0 bytes stack frame, 0 bytes spill stores, 0 bytes spill loads
            ptxas info    : Used 32 registers, 384 bytes smem, 320 bytes cmem[0]
        """.trimIndent()

        val usage = PtxasResourceUsage.parse(output).single()

        assertEquals("_Z6kernelPf", usage.functionName)
        assertEquals("kernel", usage.kernelName)
        assertEquals(32, usage.registersPerThread)
        assertEquals(384L, usage.staticSharedBytes)
        assertEquals(0L, usage.spillStoresBytes)
        assertEquals(0L, usage.spillLoadsBytes)
        assertEquals(0L, usage.localBytes)
        assertEquals("sm_86", usage.architecture)
        assertNull(usage.dynamicSharedBytes)
    }

    @Test
    fun `multiple kernels in one translation unit are kept apart`() {
        val output = """
            ptxas info    : Compiling entry function _Z3addPiS_ for 'sm_80'
            ptxas info    : Function properties for _Z3addPiS_
               16 bytes stack frame, 8 bytes spill stores, 4 bytes spill loads
            ptxas info    : Used 24 registers, 0 bytes smem, 320 bytes cmem[0]
            ptxas info    : Compiling entry function '_Z3mulPiS_' for 'sm_80'
            ptxas info    : Function properties for _Z3mulPiS_
                0 bytes stack frame, 0 bytes spill stores, 0 bytes spill loads
            ptxas info    : Used 40 registers, 1024 bytes smem, 320 bytes cmem[0], 8 bytes lmem
        """.trimIndent()

        val usages = PtxasResourceUsage.parse(output)

        assertEquals(listOf("add", "mul"), usages.map { it.kernelName })
        val add = usages.first { it.kernelName == "add" }
        assertEquals(24, add.registersPerThread)
        assertEquals(0L, add.staticSharedBytes)
        assertEquals(16L, add.localBytes)
        assertEquals(8L, add.spillStoresBytes)
        assertEquals(4L, add.spillLoadsBytes)
        val mul = usages.first { it.kernelName == "mul" }
        assertEquals(40, mul.registersPerThread)
        assertEquals(1024L, mul.staticSharedBytes)
        assertEquals(8L, mul.localBytes)
    }

    @Test
    fun `function properties without an explicit compiling line still bind to the used line`() {
        val output = """
            ptxas info    : Function properties for _Z6kernelPf
                0 bytes stack frame, 0 bytes spill stores, 0 bytes spill loads
            ptxas info    : Used 16 registers, 0 bytes smem, 320 bytes cmem[0]
        """.trimIndent()

        val usage = PtxasResourceUsage.parse(output).single()
        assertEquals("kernel", usage.kernelName)
        assertEquals(16, usage.registersPerThread)
    }

    @Test
    fun `tab separated and spaced output parses`() {
        val output = "ptxas\tinfo\t:\tCompiling entry function\t'_Z6kernelPf'\tfor\t'sm_90'\n" +
            "\tptxas info\t: Used 64 registers, 2048 bytes smem, 320 bytes cmem[0]\n"

        val usage = PtxasResourceUsage.parse(output).single()
        assertEquals("kernel", usage.kernelName)
        assertEquals(64, usage.registersPerThread)
        assertEquals(2048L, usage.staticSharedBytes)
        assertEquals("sm_90", usage.architecture)
    }

    @Test
    fun `warnings and standalone spill lines do not break the report`() {
        val output = """
            ptxas warning : Stack size for entry function '_Z6kernelPf' cannot be statically determined
            ptxas info    : Compiling entry function '_Z6kernelPf' for 'sm_86'
            12 bytes spill stores: 12
            spill loads: 4
            ptxas info    : Used 255 registers, 0 bytes smem, 320 bytes cmem[0]
        """.trimIndent()

        val usage = PtxasResourceUsage.parse(output).single()
        assertEquals(255, usage.registersPerThread)
        assertEquals(12L, usage.spillStoresBytes)
        assertEquals(4L, usage.spillLoadsBytes)
    }

    @Test
    fun `cuobjdump resource usage block is also supported`() {
        val output = """
            Function _Z6kernelPf:
                    REG:32 STACK:0 SHARED:384 LOCAL:0 CONSTANT[0]:320 TEXTURE:0 SURFACE:0 SAMPLER:0
        """.trimIndent()

        val usage = PtxasResourceUsage.parse(output).single()
        assertEquals("kernel", usage.kernelName)
        assertEquals(32, usage.registersPerThread)
        assertEquals(384L, usage.staticSharedBytes)
        assertEquals(0L, usage.localBytes)
    }

    @Test
    fun `mangled names demangle to the source kernel name`() {
        assertEquals("kernel", PtxasResourceUsage.kernelName("_Z6kernelPf"))
        assertEquals("kernel", PtxasResourceUsage.kernelName("_ZN2ns6kernelEPf"))
        assertEquals("kernel", PtxasResourceUsage.kernelName("_ZNK2ns6kernelIiEEvT_"))
        assertEquals("kernel", PtxasResourceUsage.kernelName("'_Z6kernelPf'"))
        assertEquals("my_kernel", PtxasResourceUsage.kernelName("my_kernel"))
        assertEquals("kernel", PtxasResourceUsage.kernelName("_Z6kernelPf.constprop.0"))
    }

    @Test
    fun `malformed or unrelated input yields no facts`() {
        assertTrue(PtxasResourceUsage.parse("").isEmpty())
        assertTrue(PtxasResourceUsage.parse("random\nptxas noise\nUsed 32 registers").isEmpty())
        assertTrue(PtxasResourceUsage.parse("ptxas info : Used 0 registers, 384 bytes smem").isEmpty())
        assertEquals(emptyList<PtxasResourceUsage.KernelUsage>(), PtxasResourceUsage.parse("\u0000\u0001"))
    }

    @Test
    fun `summary names the numbers per kernel`() {
        val usages = listOf(
            PtxasResourceUsage.KernelUsage("_Z6kernelPf", "kernel", 32, 384, spillStoresBytes = 8)
        )
        assertEquals("kernel: 32 regs, 384 B smem, 8 B spill stores", PtxasResourceUsage.summary(usages))
    }
}
