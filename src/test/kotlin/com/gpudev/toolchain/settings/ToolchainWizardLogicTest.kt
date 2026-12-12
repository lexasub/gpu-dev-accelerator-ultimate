/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import com.gpudev.toolchain.diag.DetectedGpu
import com.gpudev.toolchain.diag.GpuDevice
import com.gpudev.toolchain.diag.ToolProbe
import com.gpudev.toolchain.diag.WizardProbeOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolchainWizardLogicTest {

    @Test
    fun `steps depend on where the tools run`() {
        assertEquals(
            listOf(WizardStep.LOCATION, WizardStep.DETECTION, WizardStep.FINISH),
            ToolchainWizardLogic.stepsFor(ToolchainKind.LOCAL)
        )
        assertEquals(
            listOf(
                WizardStep.LOCATION, WizardStep.CONNECTION, WizardStep.MAPPING,
                WizardStep.DETECTION, WizardStep.FINISH
            ),
            ToolchainWizardLogic.stepsFor(ToolchainKind.PLUGIN_SSH_SHARED_FS)
        )
        // CLion owns path mapping, so the mapping step is skipped with a note instead.
        assertEquals(
            listOf(
                WizardStep.LOCATION, WizardStep.CONNECTION, WizardStep.DETECTION, WizardStep.FINISH
            ),
            ToolchainWizardLogic.stepsFor(ToolchainKind.CLION_SSH_DEFAULT)
        )
    }

    @Test
    fun `navigation skips steps that do not exist for the kind`() {
        assertEquals(
            WizardStep.MAPPING,
            ToolchainWizardLogic.nextStep(ToolchainKind.PLUGIN_SSH_SHARED_FS, WizardStep.CONNECTION)
        )
        assertEquals(
            WizardStep.FINISH,
            ToolchainWizardLogic.nextStep(ToolchainKind.PLUGIN_SSH_SHARED_FS, WizardStep.DETECTION)
        )
        assertEquals(
            WizardStep.FINISH,
            ToolchainWizardLogic.nextStep(ToolchainKind.CLION_SSH_DEFAULT, WizardStep.DETECTION)
        )
        assertEquals(
            WizardStep.DETECTION,
            ToolchainWizardLogic.nextStep(ToolchainKind.LOCAL, WizardStep.LOCATION)
        )
        assertNull(ToolchainWizardLogic.nextStep(ToolchainKind.LOCAL, WizardStep.FINISH))
        assertEquals(
            WizardStep.CONNECTION,
            ToolchainWizardLogic.previousStep(ToolchainKind.CLION_SSH_DEFAULT, WizardStep.DETECTION)
        )
        assertNull(ToolchainWizardLogic.previousStep(ToolchainKind.LOCAL, WizardStep.LOCATION))
    }

    @Test
    fun `kinds that own their paths reset mapping and plugin transfers`() {
        val profile = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            transferRemoteFiles = true
            mapping = ToolchainMappingSettings(PathMappingMode.PREFIX_PAIR, "/local", "/remote")
        }

        ToolchainWizardLogic.applyKind(profile, ToolchainKind.CLION_SSH_DEFAULT)

        assertEquals(ToolchainKind.CLION_SSH_DEFAULT, profile.kind)
        assertFalse(profile.transferRemoteFiles)
        assertEquals(PathMappingMode.IDENTITY, profile.mapping.mode)
        assertEquals("", profile.mapping.localRoot)
        assertEquals("", profile.mapping.remoteRoot)
    }

    @Test
    fun `prefix mapping prefills roots from the project base path`() {
        val profile = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS)

        ToolchainWizardLogic.applyMappingMode(profile, PathMappingMode.PREFIX_PAIR, "/home/dev/project")

        assertEquals(PathMappingMode.PREFIX_PAIR, profile.mapping.mode)
        assertEquals("/home/dev/project", profile.mapping.localRoot)
        assertEquals("/home/dev/project", profile.mapping.remoteRoot)
    }

    @Test
    fun `prefill never overwrites a root the user already edited`() {
        val profile = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            mapping.mode = PathMappingMode.PREFIX_PAIR
            mapping.localRoot = "/local"
            mapping.remoteRoot = "/mnt/data"
        }

        ToolchainWizardLogic.applyMappingMode(profile, PathMappingMode.PREFIX_PAIR, "/other")

        assertEquals("/local", profile.mapping.localRoot)
        assertEquals("/mnt/data", profile.mapping.remoteRoot)
    }

    @Test
    fun `identity mapping leaves typed roots untouched`() {
        val profile = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            mapping.localRoot = "/local"
            mapping.remoteRoot = "/remote"
        }

        ToolchainWizardLogic.applyMappingMode(profile, PathMappingMode.IDENTITY, "/project")

        assertEquals(PathMappingMode.IDENTITY, profile.mapping.mode)
        assertEquals("/local", profile.mapping.localRoot)
        assertEquals("/remote", profile.mapping.remoteRoot)
    }

    @Test
    fun `connection problems only apply to the plugin ssh backend`() {
        val plugin = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS)
        assertTrue(ToolchainWizardLogic.connectionProblem(plugin)!!.contains("Host"))

        plugin.remote.host = "gpu.example"
        assertNull(ToolchainWizardLogic.connectionProblem(plugin))

        plugin.remote.port = 0
        assertTrue(ToolchainWizardLogic.connectionProblem(plugin)!!.contains("Port"))

        // CLion owns its connection; local profiles have none at all.
        assertNull(ToolchainWizardLogic.connectionProblem(profile(ToolchainKind.CLION_SSH_DEFAULT)))
        assertNull(ToolchainWizardLogic.connectionProblem(profile(ToolchainKind.LOCAL)))
    }

    @Test
    fun `finish requires a name and a complete prefix mapping`() {
        val local = profile(ToolchainKind.LOCAL)
        assertTrue(ToolchainWizardLogic.finishProblem(local)!!.contains("Name"))

        local.name = "5090"
        assertNull(ToolchainWizardLogic.finishProblem(local))

        val plugin = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            name = "remote"
            remote.host = "gpu.example"
            mapping = ToolchainMappingSettings(PathMappingMode.PREFIX_PAIR, "/local", "")
        }
        assertTrue(ToolchainWizardLogic.finishProblem(plugin)!!.contains("remote root"))

        plugin.mapping.remoteRoot = "/remote"
        assertNull(ToolchainWizardLogic.finishProblem(plugin))
    }

    @Test
    fun `detection prefills a unique arch and resolved paths only into empty fields`() {
        val profile = profile(ToolchainKind.LOCAL).apply { nvccPath = "/custom/nvcc" }
        val outcome = connected(
            probes = listOf(
                probe("nvcc", "/usr/local/cuda/bin/nvcc"),
                probe("ncu", "/usr/local/cuda/bin/ncu"),
                probe("nvidia-smi", "/usr/bin/nvidia-smi")
            ),
            devices = listOf(gpu("NVIDIA GeForce RTX 5090", "12.0")),
            archChoices = listOf(arch("NVIDIA GeForce RTX 5090", "12.0"))
        )

        val applied = ToolchainWizardLogic.applyDetection(profile, outcome)

        assertEquals("/custom/nvcc", profile.nvccPath)
        assertEquals("/usr/local/cuda/bin/ncu", profile.ncuPath)
        assertEquals("/usr/bin/nvidia-smi", profile.nvidiaSmiPath)
        assertEquals("sm_120", profile.gpuArch)
        assertEquals("sm_120", applied.archFilled)
        assertFalse(applied.archNeedsChoice)
        assertTrue("ncu path" in applied.filledPaths)
        assertFalse("nvcc path" in applied.filledPaths)
    }

    @Test
    fun `several compute capabilities need an explicit choice`() {
        val profile = profile(ToolchainKind.LOCAL)
        val outcome = connected(
            probes = listOf(probe("nvcc", "/usr/bin/nvcc")),
            devices = listOf(gpu("RTX 3060", "8.6"), gpu("RTX 5090", "12.0")),
            archChoices = listOf(arch("RTX 3060", "8.6"), arch("RTX 5090", "12.0"))
        )

        val applied = ToolchainWizardLogic.applyDetection(profile, outcome)

        assertEquals("", profile.gpuArch)
        assertNull(applied.archFilled)
        assertTrue(applied.archNeedsChoice)
        assertNull(ToolchainWizardLogic.archPrefill(outcome.archChoices, ""))
    }

    @Test
    fun `a chosen arch is never overwritten and a mismatch is reported`() {
        val profile = profile(ToolchainKind.LOCAL).apply { gpuArch = "sm_86" }
        val outcome = connected(
            probes = emptyList(),
            devices = listOf(gpu("NVIDIA GeForce RTX 5090", "12.0")),
            archChoices = listOf(arch("NVIDIA GeForce RTX 5090", "12.0"))
        )

        ToolchainWizardLogic.applyDetection(profile, outcome)

        assertEquals("sm_86", profile.gpuArch)
        val warning = ToolchainWizardLogic.mismatchWarning(profile, outcome.devices)
        assertTrue(warning!!.contains("will not run"))
        assertTrue(ToolchainWizardLogic.archHint(profile, outcome.devices)!!.contains("sm_86"))
    }

    @Test
    fun `a matching arch produces a neutral hint instead of a warning`() {
        val profile = profile(ToolchainKind.LOCAL).apply { gpuArch = "sm_120" }
        val devices = listOf(gpu("NVIDIA GeForce RTX 5090", "12.0"))

        assertNull(ToolchainWizardLogic.mismatchWarning(profile, devices))
        assertTrue(ToolchainWizardLogic.archHint(profile, devices)!!.contains("matches"))
    }

    @Test
    fun `an unrecognized arch is never claimed to match`() {
        val profile = profile(ToolchainKind.LOCAL).apply { gpuArch = "custom-arch" }
        val devices = listOf(gpu("NVIDIA GeForce RTX 5090", "12.0"))

        assertNull(ToolchainWizardLogic.mismatchWarning(profile, devices))
        assertTrue(ToolchainWizardLogic.archHint(profile, devices)!!.contains("could not be compared"))
    }

    @Test
    fun `probe warnings explain a failed connection and a missing nvcc`() {
        val failed = WizardProbeOutcome.failed("ssh: connect to host gpu: Connection refused")
        assertTrue(ToolchainWizardLogic.probeWarning(failed)!!.contains("Connection failed"))

        val missingNvcc = connected(
            probes = listOf(
                ToolProbe("nvcc", true, null, null, "not found"),
                probe("ncu", "/usr/bin/ncu")
            )
        )
        assertTrue(ToolchainWizardLogic.probeWarning(missingNvcc)!!.contains("nvcc"))

        val ready = connected(probes = listOf(probe("nvcc", "/usr/bin/nvcc")))
        assertNull(ToolchainWizardLogic.probeWarning(ready))
    }

    @Test
    fun `suggested name uses the gpu host and synchronization model`() {
        val devices = listOf(arch("NVIDIA GeForce RTX 5090", "12.0"))

        assertEquals(
            "RTX 5090 (shared FS)",
            ToolchainWizardLogic.suggestedName(devices, ToolchainKind.PLUGIN_SSH_SHARED_FS, "", "New")
        )
        assertEquals(
            "RTX 5090",
            ToolchainWizardLogic.suggestedName(devices, ToolchainKind.LOCAL, "ignored", "New")
        )
        assertEquals(
            "gpu.example (CLion SSH)",
            ToolchainWizardLogic.suggestedName(
                emptyList(), ToolchainKind.CLION_SSH_DEFAULT, "gpu.example", "New"
            )
        )
        assertEquals(
            "New toolchain",
            ToolchainWizardLogic.suggestedName(emptyList(), ToolchainKind.LOCAL, "", "")
        )
    }

    @Test
    fun `flavor is recorded on the draft independently of the location kind`() {
        val profile = profile(ToolchainKind.LOCAL)

        ToolchainWizardLogic.applyFlavor(profile, ToolchainFlavor.VULKAN)

        assertEquals(ToolchainFlavor.VULKAN, profile.flavor)
        assertEquals(ToolchainKind.LOCAL, profile.kind)
    }

    @Test
    fun `Vulkan detection fills shader tool paths only into empty fields`() {
        val profile = profile(ToolchainKind.LOCAL).apply {
            flavor = ToolchainFlavor.VULKAN
            glslcPath = "/custom/glslc"
        }
        val outcome = connected(
            probes = listOf(
                probe("glslc", "/usr/bin/glslc"),
                probe("glslangValidator", "/usr/bin/glslangValidator"),
                probe("spirv-dis", "/usr/bin/spirv-dis")
            )
        )

        val applied = ToolchainWizardLogic.applyDetection(profile, outcome)

        assertEquals("/custom/glslc", profile.glslcPath)
        assertEquals("/usr/bin/glslangValidator", profile.glslangValidatorPath)
        assertEquals("/usr/bin/spirv-dis", profile.spirvDisPath)
        assertTrue("glslangValidator path" in applied.filledPaths)
        assertFalse("glslc path" in applied.filledPaths)
    }

    private fun profile(kind: ToolchainKind): ToolchainProfile =
        ToolchainProfile(id = "draft", name = "", kind = kind)

    private fun gpu(name: String, computeCapability: String): GpuDevice =
        GpuDevice(name = name, driverVersion = "570.0", computeCapability = computeCapability, memory = "1 MiB")

    private fun arch(name: String, computeCapability: String): DetectedGpu =
        DetectedGpu(
            name = name,
            computeCapability = computeCapability,
            arch = "sm_" + computeCapability.replace(".", "")
        )

    private fun probe(name: String, executable: String): ToolProbe =
        ToolProbe(name, required = false, executable = executable, version = "1.0", failure = null)

    private fun connected(
        probes: List<ToolProbe>,
        devices: List<GpuDevice> = emptyList(),
        archChoices: List<DetectedGpu> = emptyList()
    ): WizardProbeOutcome = WizardProbeOutcome(
        connected = true,
        detail = "Connected to gpu.example",
        probes = probes,
        devices = devices,
        archChoices = archChoices
    )
}
