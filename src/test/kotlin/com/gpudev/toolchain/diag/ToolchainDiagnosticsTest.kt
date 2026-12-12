/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.NvccBuildPreset
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainFlavor
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.toolchain.exec.ToolResult

class ToolchainDiagnosticsTest {

    @Test
    fun `extracts nvcc release and build`() {
        val output = """
            nvcc: NVIDIA (R) Cuda compiler driver
            Copyright (c) 2005-2024 NVIDIA Corporation
            Built on Wed_Apr_17_19:19:47_PDT_2024
            Cuda compilation tools, release 12.4, V12.4.131
            Build cuda_12.4.r12.4/compiler.34097967_0
        """.trimIndent()
        assertEquals("12.4 (V12.4.131)", ToolchainDiagnostics.parseVersion("nvcc", output, ""))
    }

    @Test
    fun `extracts ncu version from profiler prefixed output`() {
        val output = """
            ==PROF== NVIDIA (R) Nsight Compute Command Line Profiler
            ==PROF== Copyright (c) 2018-2024 NVIDIA Corporation
            ==PROF== Version 2024.3.0.0 (build 34198235) (public-release)
        """.trimIndent()
        assertEquals("2024.3.0.0", ToolchainDiagnostics.parseVersion("ncu", output, ""))
    }

    @Test
    fun `extracts nsys version with build suffix`() {
        val output = "NVIDIA Nsight Systems version 2024.4.1.61-244134203441v0"
        assertEquals("2024.4.1.61-244134203441v0", ToolchainDiagnostics.parseVersion("nsys", output, ""))
    }

    @Test
    fun `extracts compute-sanitizer version`() {
        val output = """
            NVIDIA (R) Compute Sanitizer
            Copyright (c) 2011-2024 NVIDIA Corporation
            Version 2024.3.0.0 (build 34098271)
        """.trimIndent()
        assertEquals("2024.3.0.0", ToolchainDiagnostics.parseVersion("compute-sanitizer", output, ""))
    }

    @Test
    fun `extracts cuda-gdb version from NVIDIA and GNU shapes`() {
        val nvidia = "NVIDIA (R) CUDA Debugger\ncuda-gdb 12.6\nPortions Copyright (c) 2007-2024 NVIDIA Corporation"
        assertEquals("12.6", ToolchainDiagnostics.parseVersion("cuda-gdb", nvidia, ""))

        val gnu = "GNU gdb (GDB) 12.1\nCopyright (C) 2022 Free Software Foundation, Inc."
        assertEquals("12.1", ToolchainDiagnostics.parseVersion("cuda-gdb", gnu, ""))
    }

    @Test
    fun `blank output yields no version`() {
        assertNull(ToolchainDiagnostics.parseVersion("nvcc", "", ""))
        assertNull(ToolchainDiagnostics.parseVersion("nsys", "  \n ", ""))
    }

    @Test
    fun `parses nvidia-smi csv rows including N-A compute capability`() {
        val csv = """
            NVIDIA GeForce RTX 3060, 550.54.14, 8.6, 12288 MiB
            NVIDIA GeForce RTX 5090, 570.86.10, 12.0, 32607 MiB
            Tesla K80, 470.199.02, [N/A], 11441 MiB
        """.trimIndent()
        val devices = ToolchainDiagnostics.parseGpuDevices(csv)
        assertEquals(3, devices.size)
        assertEquals("NVIDIA GeForce RTX 3060", devices[0].name)
        assertEquals("550.54.14", devices[0].driverVersion)
        assertEquals("8.6", devices[0].computeCapability)
        assertEquals("12288 MiB", devices[0].memory)
        assertEquals("12.0", devices[1].computeCapability)
        assertNull(devices[2].computeCapability)
    }

    @Test
    fun `parses the short name and compute capability query`() {
        val csv = """
            NVIDIA GeForce RTX 3060, 8.6
            Tesla K80, [N/A]
        """.trimIndent()
        val devices = ToolchainDiagnostics.parseGpuNameAndCapability(csv)
        assertEquals(2, devices.size)
        assertEquals("NVIDIA GeForce RTX 3060", devices[0].name)
        assertEquals("8.6", devices[0].computeCapability)
        assertNull(devices[0].driverVersion)
        assertNull(devices[0].memory)
        assertNull(devices[1].computeCapability)
    }

    @Test
    fun `parses driver version from nvidia-smi version output`() {
        val output = """
            NVIDIA-SMI version  : 550.54.14
            NVML version        : 550.54
            DRIVER version      : 550.54.14
            CUDA Version        : 12.4
        """.trimIndent()
        assertEquals("550.54.14", ToolchainDiagnostics.parseDriverVersion(output))
    }

    @Test
    fun `detects profile arch that no GPU supports`() {
        val warning = ToolchainDiagnostics.computeCapabilityMismatch("sm_86", listOf("12.0"))
        assertNotNull(warning)
        assertTrue(warning!!.contains("sm_86"))
        assertTrue(warning.contains("8.6"))
        assertTrue(warning.contains("12.0"))
    }

    @Test
    fun `matching arch is not a mismatch`() {
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("sm_120", listOf("12.0")))
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("compute_86a", listOf("8.6")))
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("sm_86", listOf("8.6", "12.0")))
    }

    @Test
    fun `blank or unknown arch makes no claim`() {
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("", listOf("12.0")))
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("   ", listOf("12.0")))
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("fastest", listOf("12.0")))
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("sm_86", emptyList()))
        assertNull(ToolchainDiagnostics.computeCapabilityMismatch("sm_86", listOf("N/A")))
    }

    @Test
    fun `missing required tool is a blocking failure`() {
        val probe = ToolchainDiagnostics.probeResult("nvcc", required = true, executable = null, result = null)
        assertFalse(probe.ok)
        assertTrue(probe.line().startsWith("FAIL nvcc"))
        assertTrue(probe.line().contains("not found"))
        assertTrue(probe.line().contains("toolchain profile"))
    }

    @Test
    fun `missing optional tool is listed without blocking`() {
        val report = report(probes = listOf(
            ToolchainDiagnostics.probeResult(
                "nvcc", true, "/usr/local/cuda/bin/nvcc",
                ToolResult(0, "Cuda compilation tools, release 12.4, V12.4.131", "", false)
            ),
            ToolchainDiagnostics.probeResult("nsys", false, null, null)
        ))
        assertEquals(0, report.blockingProblems)
        assertTrue(report.render().contains("FAIL nsys"))
        assertTrue(report.render().contains("Result: ready"))
        assertTrue(report.render().contains("1 optional tool missing"))
    }

    @Test
    fun `timed out probe reports the short timeout`() {
        val probe = ToolchainDiagnostics.probeResult(
            "nsys", false, "/usr/local/cuda/bin/nsys",
            ToolResult(-1, "", "", timedOut = true)
        )
        assertFalse(probe.ok)
        assertTrue(probe.line().contains("timed out after 10 s"))
    }

    @Test
    fun `failed probe keeps the first stderr line`() {
        val probe = ToolchainDiagnostics.probeResult(
            "ncu", false, "/usr/local/cuda/bin/ncu",
            ToolResult(1, "", "ncu: command not found\nmore noise", false)
        )
        assertEquals("ncu: command not found", probe.failure)
    }

    @Test
    fun `report names profile backend host arch preset and transfers`() {
        val profile = ToolchainProfile(
            name = "5090",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
            gpuArch = "sm_120",
            buildPreset = NvccBuildPreset.PROFILE,
            remote = ToolchainRemoteSettings(host = "example", user = "lex", port = 2222)
        )
        val report = report(
            profile = profile,
            transferRequired = false,
            probes = listOf(
                ToolchainDiagnostics.probeResult(
                    "nvcc", true, "/usr/local/cuda/bin/nvcc",
                    ToolResult(0, "Cuda compilation tools, release 12.4, V12.4.131", "", false)
                )
            ),
            devices = listOf(GpuDevice("NVIDIA GeForce RTX 5090", "570.86.10", "12.0", "32607 MiB"))
        )
        val text = report.render()
        assertTrue(text.contains("Profile   : 5090"))
        assertTrue(text.contains("Backend   : PLUGIN_SSH_SHARED_FS"))
        assertTrue(text.contains("Host      : lex@example:2222"))
        assertTrue(text.contains("-arch     : sm_120"))
        assertTrue(text.contains("Preset    : Profile (-O3 -lineinfo)"))
        assertTrue(text.contains("Transfers : off"))
        assertTrue(text.contains("OK   nvcc"))
        assertTrue(text.contains("GPU 0: NVIDIA GeForce RTX 5090 · CC 12.0 · 32607 MiB"))
        assertTrue(text.contains("matches the GPU compute capability"))
        assertTrue(text.contains("Result: ready"))
    }

    @Test
    fun `report prints the mismatch warning and no blocking result`() {
        val profile = ToolchainProfile(name = "3060", kind = ToolchainKind.LOCAL, gpuArch = "sm_86")
        val report = report(
            profile = profile,
            probes = listOf(
                ToolchainDiagnostics.probeResult(
                    "nvcc", true, "/usr/local/cuda/bin/nvcc",
                    ToolResult(0, "Cuda compilation tools, release 12.4, V12.4.131", "", false)
                )
            ),
            devices = listOf(GpuDevice("NVIDIA GeForce RTX 5090", "570.86.10", "12.0", "32607 MiB"))
        )
        assertEquals(0, report.blockingProblems)
        assertTrue(report.render().contains("WARNING: -arch sm_86"))
        assertTrue(report.render().contains("does not match the GPU"))
        assertFalse(report.render().contains("Host      :"))
    }

    @Test
    fun `extracts Vulkan shader and SPIR-V tool versions`() {
        assertEquals(
            "2026.4",
            ToolchainDiagnostics.parseVersion(
                "glslc",
                "shaderc v2026.4\nspirv-tools v2026.4\nglslang 15.3.0\nTarget: SPIR-V 1.6",
                ""
            )
        )
        assertEquals(
            "15.3.0",
            ToolchainDiagnostics.parseVersion("glslangValidator", "Glslang Version: 15.3.0\nESSL Version: 3.20", "")
        )
        assertEquals(
            "2026.4",
            ToolchainDiagnostics.parseVersion("spirv-dis", "SPIRV-Tools v2026.4 (unknown hash)", "")
        )
        assertEquals(
            "1.4.363",
            ToolchainDiagnostics.parseVersion("vulkaninfo", "vulkaninfo version 1.4.363", "")
        )
        assertEquals(
            "1.46",
            ToolchainDiagnostics.parseVersion("renderdoccmd", "renderdoccmd 1.46", "")
        )
    }

    @Test
    fun `a Vulkan report marks CUDA tools N-A and never blocks on them`() {
        val profile = ToolchainProfile(name = "AMD", kind = ToolchainKind.LOCAL, flavor = ToolchainFlavor.VULKAN)
        val report = report(
            profile = profile,
            probes = listOf(
                ToolchainDiagnostics.probeResult(
                    "glslc", true, "/usr/bin/glslc",
                    ToolResult(0, "shaderc v2026.4", "", false)
                ),
                ToolchainDiagnostics.probeResult("spirv-dis", false, null, null)
            ),
            notApplicable = FlavorToolMatrix.notApplicableLabels(ToolchainFlavor.VULKAN)
        )

        assertEquals(0, report.blockingProblems)
        val text = report.render()
        assertTrue(text.contains("Flavor    : Vulkan"))
        assertTrue(text.contains("OK   glslc"))
        assertTrue(text.contains("FAIL spirv-dis"))
        assertTrue(text.contains("Not applicable"))
        assertTrue(text.contains("N/A  nvcc"))
        assertTrue(text.contains("Result: ready"))
        assertFalse(text.contains("FAIL nvcc"))
    }

    @Test
    fun `a CUDA report keeps its historical shape without flavor or N-A lines`() {
        val report = report(
            probes = listOf(
                ToolchainDiagnostics.probeResult(
                    "nvcc", true, "/usr/local/cuda/bin/nvcc",
                    ToolResult(0, "Cuda compilation tools, release 12.4, V12.4.131", "", false)
                )
            )
        )

        val text = report.render()
        assertFalse(text.contains("Flavor    :"))
        assertFalse(text.contains("Not applicable"))
        assertFalse(text.contains("N/A"))
        assertTrue(text.contains("OK   nvcc"))
        assertTrue(text.contains("Result: ready"))
    }

    @Test
    fun `a Vulkan missing hint names the Vulkan SDK`() {
        val probe = ToolchainDiagnostics.probeResult(
            "shader compiler",
            required = true,
            executable = null,
            result = null,
            missingHint = "not found — install the Vulkan SDK (glslc or glslangValidator)"
        )
        assertTrue(probe.line().contains("install the Vulkan SDK"))
        assertFalse(probe.line().contains("CUDA Toolkit"))
    }

    private fun report(
        profile: ToolchainProfile = ToolchainProfile(name = "Local", kind = ToolchainKind.LOCAL),
        transferRequired: Boolean = false,
        probes: List<ToolProbe>,
        devices: List<GpuDevice> = emptyList(),
        notApplicable: List<String> = emptyList()
    ): DiagnosticsReport {
        val caps = devices.mapNotNull { it.computeCapability }
        return DiagnosticsReport(
            profile = profile,
            transferRequired = transferRequired,
            probes = probes,
            devices = devices,
            mismatch = ToolchainDiagnostics.computeCapabilityMismatch(profile.gpuArch, caps),
            notApplicable = notApplicable
        )
    }
}
