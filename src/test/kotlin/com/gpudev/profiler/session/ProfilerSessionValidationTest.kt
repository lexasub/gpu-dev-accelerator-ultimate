/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ProfilerSessionValidationTest {

    private val output = File("/home/dev/project/.gpudev/profiler/stamp-ncu")

    @Test
    fun `valid ncu request has no errors`() {
        assertTrue(ncuRequest().validationErrors().isEmpty())
    }

    @Test
    fun `blank executable is rejected`() {
        assertEquals(
            listOf("Choose the executable to profile."),
            ncuRequest(executable = "   ").validationErrors()
        )
    }

    @Test
    fun `unsupported ncu set is rejected with the allowed values`() {
        val error = ncuRequest(ncuSet = "roofline").validationErrors().single()

        assertTrue(error.startsWith("Unsupported Nsight Compute set 'roofline'."))
        assertTrue(error.contains("basic"))
        assertTrue(error.contains("full"))
        assertTrue(error.contains("detailed"))
    }

    @Test
    fun `empty nsys trace is rejected`() {
        assertEquals(
            listOf("Choose at least one Nsight Systems trace domain."),
            nsysRequest(trace = emptyList()).validationErrors()
        )
    }

    @Test
    fun `unknown nsys trace domain is rejected with supported domains`() {
        val error = nsysRequest(trace = listOf("cuda", "not-a-domain")).validationErrors().single()

        assertTrue(error.contains("not-a-domain"))
        assertTrue(error.contains("vulkan"))
        assertTrue(error.contains("osrt"))
    }

    @Test
    fun `documented nsys trace domains are accepted`() {
        val trace = listOf(
            "cuda", "cuda-sw", "osrt", "vulkan", "nvtx", "nccl", "python-gil",
            // 2025.1 domain and older-release domains kept in the superset
            "syscall", "cusparse", "nvmedia", "dx12", "openxr", "tegra-accelerators"
        )

        assertTrue(nsysRequest(trace = trace).validationErrors().isEmpty())
    }

    @Test
    fun `removed trace aliases are rejected`() {
        val error = nsysRequest(trace = listOf("cuda", "syscalls", "vpi", "cudahwc"))
            .validationErrors()
            .single()

        assertTrue(error.contains("syscalls"))
        assertTrue(error.contains("vpi"))
        assertTrue(error.contains("cudahwc"))
        assertTrue(error.contains("supported") || error.contains("Supported"))
    }

    @Test
    fun `relative output directory is rejected`() {
        val request = ProfilerSessionRequest(
            tool = ProfilerSessionTool.NCU,
            executable = "/opt/app",
            outputDirectory = File("relative/profiler")
        )

        assertEquals(
            listOf("Output directory must be an absolute path: relative/profiler."),
            request.validationErrors()
        )
    }

    @Test
    fun `attach request does not require an executable`() {
        val request = ProfilerSessionRequest(
            tool = ProfilerSessionTool.NCU,
            executable = "",
            outputDirectory = output,
            attachPid = 4242
        )

        assertTrue(request.validationErrors().isEmpty())
        assertTrue(request.isAttach)
    }

    @Test
    fun `non-positive attach pid is rejected`() {
        val request = ProfilerSessionRequest(
            tool = ProfilerSessionTool.NSYS,
            executable = "",
            outputDirectory = output,
            attachPid = 0
        )

        assertEquals(
            listOf("Attach PID must be a positive process id."),
            request.validationErrors()
        )
    }

    @Test
    fun `attach still validates the selected profiler options`() {
        val request = ProfilerSessionRequest(
            tool = ProfilerSessionTool.NSYS,
            executable = "",
            outputDirectory = output,
            nsysTrace = emptyList(),
            attachPid = 4242
        )

        assertEquals(
            listOf("Choose at least one Nsight Systems trace domain."),
            request.validationErrors()
        )
    }

    @Test
    fun `trace parser normalizes and deduplicates tokens`() {
        assertEquals(
            listOf("cuda", "vulkan", "osrt"),
            NsysTrace.parse(" CUDA, vulkan ,, cuda, osrt ")
        )
    }

    private fun ncuRequest(executable: String = "/opt/app", ncuSet: String = NcuSets.BASIC) =
        ProfilerSessionRequest(
            tool = ProfilerSessionTool.NCU,
            executable = executable,
            outputDirectory = output,
            ncuSet = ncuSet
        )

    private fun nsysRequest(trace: List<String>) = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NSYS,
        executable = "/opt/app",
        outputDirectory = output,
        nsysTrace = trace
    )
}
