/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.toolchain.settings.ToolchainFlavor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GpuActionPresentationTest {

    @Test
    fun `cuda actions are available for cuda and both flavors`() {
        assertNull(GpuActionPresentation.cudaToolUnavailableReason(ToolchainFlavor.CUDA))
        assertNull(GpuActionPresentation.cudaToolUnavailableReason(ToolchainFlavor.BOTH))
    }

    @Test
    fun `cuda actions are unavailable for vulkan-only profile`() {
        val reason = GpuActionPresentation.cudaToolUnavailableReason(ToolchainFlavor.VULKAN)

        assertEquals(
            "Active GPU toolchain profile 'Vulkan' does not include CUDA tools.",
            reason
        )
    }

    @Test
    fun `vulkan actions are available for vulkan and both flavors`() {
        assertNull(GpuActionPresentation.vulkanToolUnavailableReason(ToolchainFlavor.VULKAN))
        assertNull(GpuActionPresentation.vulkanToolUnavailableReason(ToolchainFlavor.BOTH))
    }

    @Test
    fun `vulkan actions are unavailable for cuda-only profile`() {
        val reason = GpuActionPresentation.vulkanToolUnavailableReason(ToolchainFlavor.CUDA)

        assertEquals(
            "Active GPU toolchain profile 'CUDA' does not include Vulkan tools.",
            reason
        )
    }

    @Test
    fun `unavailable reasons mention the active flavor`() {
        val cudaReason = GpuActionPresentation.cudaToolUnavailableReason(ToolchainFlavor.VULKAN)
        val vulkanReason = GpuActionPresentation.vulkanToolUnavailableReason(ToolchainFlavor.CUDA)

        assertTrue(cudaReason!!.contains("Vulkan"))
        assertTrue(vulkanReason!!.contains("CUDA"))
    }
}
