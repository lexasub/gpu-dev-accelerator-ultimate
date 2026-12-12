/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.gpudev.accelerator.settings.ToolchainKind
import com.gpudev.accelerator.settings.ToolchainProfile
import com.gpudev.accelerator.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolchainArchDetectionTest {

    @Test
    fun `formats compute capability as an nvcc arch without a dot`() {
        assertEquals("sm_86", ToolchainArchDetection.archForComputeCapability("8.6"))
        assertEquals("sm_90", ToolchainArchDetection.archForComputeCapability("9.0"))
        assertEquals("sm_120", ToolchainArchDetection.archForComputeCapability("12.0"))
        assertEquals("sm_100", ToolchainArchDetection.archForComputeCapability("10.0"))
    }

    @Test
    fun `rejects capabilities that cannot form an arch`() {
        assertNull(ToolchainArchDetection.archForComputeCapability(""))
        assertNull(ToolchainArchDetection.archForComputeCapability("N/A"))
        assertNull(ToolchainArchDetection.archForComputeCapability("[N/A]"))
        assertNull(ToolchainArchDetection.archForComputeCapability("12"))
        assertNull(ToolchainArchDetection.archForComputeCapability("12."))
        assertNull(ToolchainArchDetection.archForComputeCapability("abc.1"))
        assertNull(ToolchainArchDetection.archForComputeCapability("8.10"))
    }

    @Test
    fun `detects a single gpu`() {
        val gpus = ToolchainArchDetection.detectArchFromNvidiaSmiOutput("NVIDIA GeForce RTX 5090, 12.0")
        assertEquals(1, gpus.size)
        assertEquals("NVIDIA GeForce RTX 5090", gpus[0].name)
        assertEquals("12.0", gpus[0].computeCapability)
        assertEquals("sm_120", gpus[0].arch)
        assertEquals(1, gpus[0].devices)
        assertEquals("NVIDIA GeForce RTX 5090", gpus[0].label)
    }

    @Test
    fun `keeps distinct capabilities in nvidia-smi order`() {
        val csv = """
            NVIDIA GeForce RTX 3060, 8.6
            NVIDIA GeForce RTX 5090, 12.0
        """.trimIndent()
        val gpus = ToolchainArchDetection.detectArchFromNvidiaSmiOutput(csv)
        assertEquals(listOf("8.6", "12.0"), gpus.map { it.computeCapability })
        assertEquals(listOf("sm_86", "sm_120"), gpus.map { it.arch })
    }

    @Test
    fun `folds gpus that share a capability into one entry`() {
        val csv = """
            NVIDIA A100-SXM4-80GB, 8.0
            NVIDIA A100-SXM4-80GB, 8.0
        """.trimIndent()
        val gpus = ToolchainArchDetection.detectArchFromNvidiaSmiOutput(csv)
        assertEquals(1, gpus.size)
        assertEquals("8.0", gpus[0].computeCapability)
        assertEquals(2, gpus[0].devices)
        assertEquals("NVIDIA A100-SXM4-80GB ×2", gpus[0].label)
    }

    @Test
    fun `skips N-A blank and malformed rows`() {
        val csv = """
            Tesla K80, [N/A]
            , 8.6
            just a name
            NVIDIA GeForce RTX 3060, 8.6
            NVIDIA Weird, 12
        """.trimIndent()
        val gpus = ToolchainArchDetection.detectArchFromNvidiaSmiOutput(csv)
        assertEquals(1, gpus.size)
        assertEquals("NVIDIA GeForce RTX 3060", gpus[0].name)
        assertEquals("sm_86", gpus[0].arch)
    }

    @Test
    fun `blank stdout yields no candidates`() {
        assertTrue(ToolchainArchDetection.detectArchFromNvidiaSmiOutput("").isEmpty())
        assertTrue(ToolchainArchDetection.detectArchFromNvidiaSmiOutput("  \n \n").isEmpty())
    }

    @Test
    fun `validates against known occupancy presets`() {
        assertTrue(ToolchainArchDetection.isKnownArch("sm_120"))
        assertTrue(ToolchainArchDetection.isKnownArch("sm_86"))
        assertTrue(ToolchainArchDetection.isKnownArch("compute_90a"))
        assertFalse(ToolchainArchDetection.isKnownArch("sm_99"))
        assertFalse(ToolchainArchDetection.isKnownArch(""))
        assertEquals("Blackwell (RTX 50xx) — CC 12.0", ToolchainArchDetection.presetLabelFor("sm_120"))
        assertNull(ToolchainArchDetection.presetLabelFor("sm_99"))
    }

    @Test
    fun `local profiles always support detection`() {
        assertNull(ToolchainArchDetection.availabilityReason(localProfile(), clionProfileActive = false))
    }

    @Test
    fun `plugin ssh profile needs a host`() {
        val noHost = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS)
        val reason = ToolchainArchDetection.availabilityReason(noHost, clionProfileActive = false)
        assertTrue(reason!!.contains("needs a host"))

        val withHost = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            remote = ToolchainRemoteSettings(host = "gpu.example")
        }
        assertNull(ToolchainArchDetection.availabilityReason(withHost, clionProfileActive = false))
    }

    @Test
    fun `clion ssh needs the profile to be the active one`() {
        val clion = profile(ToolchainKind.CLION_SSH_DEFAULT)
        val inactive = ToolchainArchDetection.availabilityReason(clion, clionProfileActive = false)
        assertTrue(inactive!!.contains("active toolchain"))
        assertNull(ToolchainArchDetection.availabilityReason(clion, clionProfileActive = true))
    }

    private fun localProfile(): ToolchainProfile =
        ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL)

    private fun profile(kind: ToolchainKind): ToolchainProfile =
        ToolchainProfile(id = "p", name = "Profile", kind = kind)
}
