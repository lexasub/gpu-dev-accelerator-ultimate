/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.gpu.analysis.PtxasUsageCache
import com.gpudev.gpu.analysis.PtxasUsageStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.hostkit.remote.ToolStepOutput

class PtxasUsageCaptureTest {

    private val sourcePath = "/repo/kernel.cu"
    private val snapshot = PtxasUsageStore.Snapshot(1000, 42)
    private val ptxasReport = """
        ptxas info    : Compiling entry function '_Z6kernelPf' for 'sm_86'
        ptxas info    : Function properties for _Z6kernelPf
            0 bytes stack frame, 8 bytes spill stores, 4 bytes spill loads
        ptxas info    : Used 32 registers, 384 bytes smem, 320 bytes cmem[0]
    """.trimIndent()

    @Test
    fun `stores facts from the cubin step even when the visible output comes from nvdisasm`() {
        val cache = PtxasUsageCache()
        val result = ToolResult.fromSteps(
            listOf(
                ToolStepOutput(
                    listOf("nvcc", "-cubin", "kernel.cu", "-Xptxas=-v", "-o", "kernel.cubin"),
                    0,
                    ptxasReport,
                    "",
                    false
                ),
                ToolStepOutput(listOf("nvdisasm", "--print-line-info", "kernel.cubin"), 0, "/* SASS */", "", false)
            )
        )

        val stored = PtxasUsageCapture.record(cache, sourcePath, "sm_86", snapshot, result)

        assertEquals(listOf("kernel"), stored.map { it.kernelName })
        assertEquals(
            32,
            cache.lookup(sourcePath, "sm_86", snapshot)["kernel"]?.registersPerThread
        )
        assertEquals("/* SASS */", result.combined)
    }

    @Test
    fun `arch identity still keys the captured facts`() {
        val cache = PtxasUsageCache()
        val result = ToolResult.fromSteps(listOf(cubinStep(ptxasReport)))

        PtxasUsageCapture.record(cache, sourcePath, "sm_86", snapshot, result)

        assertTrue(cache.lookup(sourcePath, "sm_120", snapshot).isEmpty())
        assertEquals(1, cache.lookup(sourcePath, "8.6", snapshot).size)
    }

    @Test
    fun `a failed ptxas step stores nothing`() {
        val cache = PtxasUsageCache()
        val failed = ToolStepOutput(
            listOf("nvcc", "-cubin", "kernel.cu", "-Xptxas=-v", "-o", "kernel.cubin"),
            1,
            ptxasReport,
            "nvcc: fatal error: unknown option",
            false
        )

        val stored = PtxasUsageCapture.record(cache, sourcePath, "sm_86", snapshot, ToolResult.fromSteps(listOf(failed)))

        assertTrue(stored.isEmpty())
        assertEquals(0, cache.size())
    }

    @Test
    fun `steps without a ptxas report contribute nothing`() {
        val result = ToolResult.fromSteps(
            listOf(
                ToolStepOutput(listOf("nvcc", "-ptx", "kernel.cu", "-o", "kernel.ptx"), 0, "ptx text", "", false),
                ToolStepOutput(listOf("nvdisasm", "kernel.cubin"), 0, "/* SASS */", "", false)
            )
        )

        assertTrue(PtxasUsageCapture.usages(result).isEmpty())
    }

    @Test
    fun `single command results keep parsing their own output`() {
        val legacy = ToolResult(0, ptxasReport, "", false)

        assertEquals(listOf("kernel"), PtxasUsageCapture.usages(legacy).map { it.kernelName })
    }

    @Test
    fun `an nvcc cubin step without the verbose flag is recognised as a report carrier`() {
        assertTrue(PtxasUsageCapture.carriesPtxasReport(cubinStep("").copy(command = listOf("nvcc", "-cubin", "k.cu"))))
        assertFalse(PtxasUsageCapture.carriesPtxasReport(cubinStep("").copy(command = listOf("nvcc", "-c", "k.cu"))))
        assertTrue(
            PtxasUsageCapture.carriesPtxasReport(
                cubinStep("").copy(command = listOf("/usr/local/cuda/bin/nvcc.exe", "-c", "k.cu", "-Xptxas=-v"))
            )
        )
        assertFalse(PtxasUsageCapture.carriesPtxasReport(cubinStep("").copy(command = listOf("nvdisasm", "-cubin"))))
    }

    private fun cubinStep(output: String) = ToolStepOutput(
        listOf("nvcc", "-cubin", "kernel.cu", "-Xptxas=-v", "-o", "kernel.cubin"),
        0,
        output,
        "",
        false
    )
}
