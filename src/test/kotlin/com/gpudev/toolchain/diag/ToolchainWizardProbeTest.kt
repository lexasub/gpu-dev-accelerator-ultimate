/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.exec.CommandOrigin
import com.gpudev.toolchain.exec.ExecutedCommandLine
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolchainWizardProbeTest {

    @Test
    fun `summarizes a successful probe with tool versions and gpu rows`() {
        val outcome = WizardProbeOutcome(
            connected = true,
            detail = "Connected to gpu.example",
            probes = listOf(
                ToolProbe("nvcc", true, "/usr/bin/nvcc", "12.4 (V12.4.131)", null),
                ToolProbe("ncu", false, null, null, "not found (optional)")
            ),
            devices = listOf(
                GpuDevice("NVIDIA GeForce RTX 5090", "570.86.10", "12.0", "32607 MiB")
            ),
            archChoices = listOf(DetectedGpu("NVIDIA GeForce RTX 5090", "12.0", "sm_120"))
        )

        val text = ToolchainWizardProbe.summarize(outcome)

        assertTrue(text.contains("Connected to gpu.example"))
        assertTrue(text.contains("OK"))
        assertTrue(text.contains("nvcc"))
        assertTrue(text.contains("12.4 (V12.4.131)"))
        assertTrue(text.contains("FAIL"))
        assertTrue(text.contains("ncu"))
        assertTrue(text.contains("GPU 0: NVIDIA GeForce RTX 5090 · CC 12.0 · 32607 MiB"))
    }

    @Test
    fun `summarizes a failed connection with the ssh error text`() {
        val outcome = WizardProbeOutcome.failed("ssh: connect to host gpu port 22: Connection refused")

        val text = ToolchainWizardProbe.summarize(outcome)

        assertTrue(text.contains("Connection failed"))
        assertTrue(text.contains("Connection refused"))
    }

    @Test
    fun `the summary shows the exact command that ran`() {
        val command = ExecutedCommandLine(
            "ssh -o BatchMode=yes root@gpu 'cd /work && exec true'",
            CommandOrigin.PLUGIN_SSH
        )

        val connected = ToolchainWizardProbe.summarize(
            WizardProbeOutcome(connected = true, detail = "Connected to gpu", executedCommand = command)
        )
        val failed = ToolchainWizardProbe.summarize(
            WizardProbeOutcome.failed("Connection timed out", command)
        )

        assertTrue(connected.contains("Command (${CommandOrigin.PLUGIN_SSH.label}):"))
        assertTrue(connected.contains(command.text))
        assertTrue(failed.contains(command.text))
    }

    @Test
    fun `target label renders the ssh destination without a redundant default port`() {
        assertEquals("the local machine", ToolchainWizardProbe.targetLabel(local()))

        val plugin = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            remote = ToolchainRemoteSettings(host = "gpu.example", user = "alice")
        }
        assertEquals("alice@gpu.example", ToolchainWizardProbe.targetLabel(plugin))
        plugin.remote.port = 2222
        assertEquals("alice@gpu.example:2222", ToolchainWizardProbe.targetLabel(plugin))

        val noHost = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS)
        assertEquals("(no host)", ToolchainWizardProbe.targetLabel(noHost))
        assertEquals(
            "CLion's default SSH toolchain",
            ToolchainWizardProbe.targetLabel(profile(ToolchainKind.CLION_SSH_DEFAULT))
        )
    }

    @Test
    fun `connect timeout follows the profile and is capped`() {
        val plugin = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            remote.connectTimeoutSeconds = 10
        }
        assertEquals(15_000, ToolchainWizardProbe.connectTimeoutMs(plugin))

        plugin.remote.connectTimeoutSeconds = 600
        assertEquals(60_000, ToolchainWizardProbe.connectTimeoutMs(plugin))

        // Local and CLion profiles have no configurable ssh timeout of their own.
        assertEquals(
            ToolchainWizardProbe.connectTimeoutMs(local()),
            ToolchainWizardProbe.connectTimeoutMs(profile(ToolchainKind.CLION_SSH_DEFAULT))
        )
    }

    @Test
    fun `missing required tools are counted but optional misses are not`() {
        val outcome = WizardProbeOutcome(
            connected = true,
            detail = "Connected",
            probes = listOf(
                ToolProbe("nvcc", true, null, null, "not found"),
                ToolProbe("ncu", false, null, null, "not found (optional)")
            )
        )

        assertEquals(listOf("nvcc"), outcome.missingRequired.map { it.name })
    }

    @Test
    fun `a Vulkan outcome renders CUDA tools as N-A and requires only a shader compiler`() {
        val outcome = WizardProbeOutcome(
            connected = true,
            detail = "Connected to the local machine",
            probes = listOf(
                ToolProbe("glslc", true, "/usr/bin/glslc", "2026.4", null),
                ToolProbe("spirv-dis", false, "/usr/bin/spirv-dis", "2026.4", null)
            ),
            notApplicable = listOf("nvcc (CUDA tools do not apply)", "ncu (CUDA tools do not apply)")
        )

        val text = ToolchainWizardProbe.summarize(outcome)

        assertTrue(text.contains("Not applicable"))
        assertTrue(text.contains("N/A  nvcc"))
        assertTrue(outcome.missingRequired.isEmpty())
        assertTrue(text.contains("OK   glslc"))
    }

    @Test
    fun `a missing shader compiler is the only required miss on a Vulkan profile`() {
        val outcome = WizardProbeOutcome(
            connected = true,
            detail = "Connected",
            probes = listOf(
                ToolProbe("shader compiler", true, null, null, "not found — install the Vulkan SDK"),
                ToolProbe("spirv-dis", false, null, null, "not found (optional)")
            )
        )

        assertEquals(listOf("shader compiler"), outcome.missingRequired.map { it.name })
    }

    @Test
    fun `a CUDA summary has no N-A section`() {
        val outcome = WizardProbeOutcome(
            connected = true,
            detail = "Connected",
            probes = listOf(ToolProbe("nvcc", true, "/usr/bin/nvcc", "12.4", null))
        )

        val text = ToolchainWizardProbe.summarize(outcome)

        assertFalse(text.contains("Not applicable"))
        assertFalse(text.contains("N/A"))
    }

    private fun local(): ToolchainProfile =
        ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL)

    private fun profile(kind: ToolchainKind): ToolchainProfile =
        ToolchainProfile(id = "draft", name = "Draft", kind = kind)
}
