/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.toolchain.nvcc.CudaKnownLocations
import com.gpudev.toolchain.vulkan.VulkanKnownLocations
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KnownToolLocationsTest {

    @Test
    fun `a CUDA name keeps the exact CUDA probe family`() {
        val cuda = KnownToolLocations.remoteProbeCommand(listOf("nvcc"))
        val parts = CudaKnownLocations.probeParts(listOf("nvcc"))

        assertEquals("for d in ${parts.roots}; do ${parts.checks}; done", cuda)
        assertFalse(cuda.contains("vulkan-sdk"))
    }

    @Test
    fun `a Vulkan name probes the Vulkan roots`() {
        val vulkan = KnownToolLocations.remoteProbeCommand(listOf("glslc"))
        val parts = VulkanKnownLocations.probeParts(listOf("glslc"))

        assertEquals("for d in ${parts.roots}; do ${parts.checks}; done", vulkan)
        assertTrue(vulkan.contains("vulkan-sdk"))
        assertFalse(vulkan.contains("ls -d /opt/cuda-*"))
    }

    @Test
    fun `aliases select the owning family`() {
        assertTrue(KnownToolLocations.remoteProbeCommand(listOf("glslang")).contains("vulkan-sdk"))
        assertFalse(KnownToolLocations.remoteProbeCommand(listOf("cuda-memcheck")).contains("vulkan-sdk"))
    }

    @Test
    fun `empty names never start a probe`() {
        assertEquals("true", KnownToolLocations.remoteProbeCommand(emptyList()))
    }
}
