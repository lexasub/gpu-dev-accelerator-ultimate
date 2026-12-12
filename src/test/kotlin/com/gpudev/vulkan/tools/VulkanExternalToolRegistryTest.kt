/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanExternalToolRegistryTest {

    @Test
    fun `registry exposes renderdoc as integrated adapter`() {
        val tool = VulkanExternalToolRegistry.findById("renderdoc")

        assertNotNull(tool)
        assertEquals("RenderDoc", tool!!.displayName)
        assertTrue(tool.integrated)
        assertEquals("GPUDev.RenderDocCapture", tool.actionId)
    }

    @Test
    fun `registry exposes nsight and rgp as documented stubs`() {
        val nsight = VulkanExternalToolRegistry.findById("nsight-graphics")
        val rgp = VulkanExternalToolRegistry.findById("amd-rgp")

        assertNotNull(nsight)
        assertNotNull(rgp)
        assertFalse(nsight!!.integrated)
        assertFalse(rgp!!.integrated)
        assertNull(nsight.actionId)
        assertNull(rgp.actionId)
        assertTrue(nsight.description.contains("NVIDIA", ignoreCase = true))
        assertTrue(rgp.description.contains("AMD", ignoreCase = true))
    }

    @Test
    fun `registry lists all built-in external tools`() {
        val ids = VulkanExternalToolRegistry.all().map { it.id }

        assertEquals(listOf("renderdoc", "nsight-graphics", "amd-rgp"), ids)
    }
}
