/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VulkanInfoLocationsTest {

    @Test
    fun `candidates keep the documented order`() {
        assertEquals(
            listOf(
                "/usr/bin/vulkaninfo",
                "/usr/local/bin/vulkaninfo",
                "/opt/vulkan-sdk/bin/vulkaninfo",
                "/usr/lib/vulkan-tools/vulkaninfo"
            ),
            VulkanInfoLocations.candidates("/opt/vulkan-sdk")
        )
    }

    @Test
    fun `a blank sdk path is skipped`() {
        assertEquals(
            listOf("/usr/bin/vulkaninfo", "/usr/local/bin/vulkaninfo", "/usr/lib/vulkan-tools/vulkaninfo"),
            VulkanInfoLocations.candidates("  ")
        )
    }

    @Test
    fun `first executable in candidate order wins`() {
        val existing = setOf("/usr/local/bin/vulkaninfo", "/usr/lib/vulkan-tools/vulkaninfo")

        assertEquals(
            "/usr/local/bin/vulkaninfo",
            VulkanInfoLocations.firstExecutable(null, existing::contains)
        )
    }

    @Test
    fun `no candidate means not found`() {
        assertNull(VulkanInfoLocations.firstExecutable("/opt/vulkan-sdk") { false })
    }
}
