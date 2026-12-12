/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanInfoSummaryTest {

    @Test
    fun `renders three identical GPUs in index order`() {
        val info = VulkanInfoParser.parse(VulkanFixtures.THREE_RTX_3060)

        assertEquals(
            """
            Vulkan 1.4: 3 devices — #0 NVIDIA GeForce RTX 3060 (discrete, driver 580.65.06, Vulkan 1.4.312)
              #1 NVIDIA GeForce RTX 3060 (discrete, driver 580.65.06, Vulkan 1.4.312)
              #2 NVIDIA GeForce RTX 3060 (discrete, driver 580.65.06, Vulkan 1.4.312)
            Validation: VK_LAYER_KHRONOS_validation available
            """.trimIndent(),
            VulkanInfoSummary.format(info)
        )
    }

    @Test
    fun `uses the singular form for one device`() {
        val info = VulkanInfo(
            instance = VulkanInstance(apiVersion = "1.4.363"),
            devices = listOf(device(0, "AMD Radeon RX 7900 XTX"))
        )

        assertTrue(VulkanInfoSummary.format(info).startsWith("Vulkan 1.4: 1 device — #0 AMD Radeon RX 7900 XTX"))
    }

    @Test
    fun `reports a clean run without physical devices`() {
        val info = VulkanInfo(instance = VulkanInstance(apiVersion = "1.4.363"))

        assertEquals(
            "Vulkan 1.4: no physical devices reported\n" +
                "Validation: VK_LAYER_KHRONOS_validation not available",
            VulkanInfoSummary.format(info)
        )
    }

    @Test
    fun `sorts manually built devices by index`() {
        val info = VulkanInfo(
            instance = VulkanInstance(apiVersion = "1.4.363", layers = listOf(VulkanInstance.VALIDATION_LAYER)),
            devices = listOf(device(2, "third"), device(0, "first"), device(1, "second"))
        )

        val lines = VulkanInfoSummary.format(info).lines()

        assertTrue(lines[0].startsWith("Vulkan 1.4: 3 devices — #0 first"))
        assertTrue(lines[1].startsWith("  #1 second"))
        assertTrue(lines[2].startsWith("  #2 third"))
    }

    @Test
    fun `reports an unavailable validation layer`() {
        val info = VulkanInfo(
            instance = VulkanInstance(apiVersion = "1.4.363", layers = listOf("VK_LAYER_MESA_device_select")),
            devices = listOf(device(0, "Mesa"))
        )

        assertTrue(VulkanInfoSummary.format(info).endsWith("Validation: VK_LAYER_KHRONOS_validation not available"))
    }

    @Test
    fun `no driver message is actionable`() {
        val failure = VulkanFailure(VulkanFailureKind.NO_DRIVER, "Found no drivers!")

        assertEquals(
            "Vulkan: no driver found (install an ICD: mesa-vulkan-drivers / nvidia-utils) — " +
                "vulkaninfo said: Found no drivers!",
            VulkanInfoSummary.failureMessage(failure)
        )
    }

    @Test
    fun `missing vulkaninfo message says so explicitly`() {
        val message = VulkanInfoSummary.failureMessage(VulkanFailure(VulkanFailureKind.VULKANINFO_MISSING))

        assertEquals(
            "Vulkan: vulkaninfo not found (install vulkan-tools) — no Vulkan device information available",
            message
        )
    }

    @Test
    fun `failure kinds produce distinct messages`() {
        val messages = listOf(
            VulkanFailureKind.INCOMPATIBLE_DRIVER,
            VulkanFailureKind.CANNOT_CREATE_INSTANCE,
            VulkanFailureKind.EMPTY_OUTPUT,
            VulkanFailureKind.TIMEOUT,
            VulkanFailureKind.UNKNOWN
        ).map { VulkanInfoSummary.failureMessage(VulkanFailure(it, "detail")) }

        assertEquals(messages.size, messages.distinct().size)
        assertTrue(messages[0].contains("ERROR_INCOMPATIBLE_DRIVER"))
        assertTrue(messages[1].contains("vulkaninfo said: detail"))
        assertTrue(messages[4].contains("vulkaninfo failed"))
        assertTrue(messages.all { it.startsWith("Vulkan: ") })
    }

    @Test
    fun `headline falls back when the instance version is missing`() {
        val info = VulkanInfo(instance = VulkanInstance(), devices = listOf(device(0, "device")))

        assertTrue(VulkanInfoSummary.format(info).startsWith("Vulkan: 1 device — #0 device"))
    }

    private fun device(index: Int, name: String): VulkanDevice =
        VulkanDevice(
            index = index,
            name = name,
            deviceType = VulkanDeviceType.DISCRETE,
            apiVersion = "1.4.312",
            driverInfo = "580.65.06"
        )
}
