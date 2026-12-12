/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanInfoParserTest {

    @Test
    fun `parses three identical GPUs and the instance header`() {
        val info = VulkanInfoParser.parse(VulkanFixtures.THREE_RTX_3060)

        assertEquals("1.4.363", info.instance.apiVersion)
        assertEquals("1.4", info.instance.majorMinor)
        assertTrue(info.instance.hasValidationLayer)
        assertEquals(3, info.devices.size)
        assertEquals(listOf(0, 1, 2), info.devices.map { it.index })
        info.devices.forEach { device ->
            assertEquals("NVIDIA GeForce RTX 3060", device.name)
            assertEquals(0x10DE, device.vendorId)
            assertEquals("NVIDIA", device.vendorName)
            assertEquals(0x2504, device.deviceId)
            assertEquals(VulkanDeviceType.DISCRETE, device.deviceType)
            assertEquals("1.4.312", device.apiVersion)
            assertEquals("580.65.6.0", device.driverVersionRaw)
        }
    }

    @Test
    fun `prefers driverInfo over the raw driver version`() {
        val device = VulkanInfoParser.parse(VulkanFixtures.THREE_RTX_3060).devices.first()

        assertEquals("580.65.06", device.driverInfo)
        assertEquals("580.65.06", device.driverVersion)
    }

    @Test
    fun `parses mixed vendor devices`() {
        val devices = VulkanInfoParser.parse(VulkanFixtures.MIXED_VENDORS).devices

        assertEquals(listOf("NVIDIA", "AMD", "Intel"), devices.map { it.vendorName })
        assertEquals(listOf(0x10DE, 0x1002, 0x8086), devices.map { it.vendorId })
        assertEquals(
            listOf(VulkanDeviceType.DISCRETE, VulkanDeviceType.DISCRETE, VulkanDeviceType.INTEGRATED),
            devices.map { it.deviceType }
        )
        assertEquals("Mesa 24.1.0 (LLVM 18.1.8)", devices[1].driverVersion)
        assertEquals("Mesa 24.0.9", devices[2].driverVersion)
    }

    @Test
    fun `parses devices with missing optional fields`() {
        val info = VulkanInfoParser.parse(VulkanFixtures.MINIMAL_DEVICE)

        assertFalse(info.instance.hasValidationLayer)
        assertEquals(1, info.devices.size)
        val device = info.devices.single()
        assertEquals("Adreno (TM) 740", device.name)
        assertEquals(0x5143, device.vendorId)
        assertEquals("Qualcomm", device.vendorName)
        assertNull(device.deviceId)
        assertNull(device.driverVersionRaw)
        assertNull(device.driverVersion)
        assertEquals("1.3.275", device.apiVersion)
        assertEquals(VulkanDeviceType.INTEGRATED, device.deviceType)
    }

    @Test
    fun `parses CRLF output`() {
        val info = VulkanInfoParser.parse(VulkanFixtures.THREE_RTX_3060.replace("\n", "\r\n"))

        assertEquals("1.4.363", info.instance.apiVersion)
        assertEquals(3, info.devices.size)
        assertEquals("NVIDIA GeForce RTX 3060", info.devices[2].name)
    }

    @Test
    fun `ignores loader warnings before the instance header`() {
        val warnings = "WARNING: lavapipe is not a conformant Vulkan implementation, testing use only.\n" +
            "MESA-INTEL: warning: ../src/intel/vulkan/anv_formats.c:911: FINISHME: support more formats\n"
        val info = VulkanInfoParser.parse(warnings + VulkanFixtures.THREE_RTX_3060)

        assertEquals("1.4.363", info.instance.apiVersion)
        assertEquals(3, info.devices.size)
    }

    @Test
    fun `parses the GPU id heading used by text output`() {
        val text = """
            GPU id : 0 (NVIDIA GeForce RTX 3060)
                apiVersion = 1.3.275
                vendorID   = 0x10de
                deviceName = NVIDIA GeForce RTX 3060
        """.trimIndent()

        val device = VulkanInfoParser.parse(text).devices.single()

        assertEquals(0, device.index)
        assertEquals("NVIDIA GeForce RTX 3060", device.name)
        assertEquals(0x10DE, device.vendorId)
    }

    @Test
    fun `keeps devices ordered by index even when the file is not`() {
        val text = """
            Vulkan Instance Version: 1.4.363
            GPU2:
                deviceName = Third
            GPU0:
                deviceName = First
            GPU1:
                deviceName = Second
        """.trimIndent()

        val devices = VulkanInfoParser.parse(text).devices

        assertEquals(listOf(0, 1, 2), devices.map { it.index })
        assertEquals(listOf("First", "Second", "Third"), devices.map { it.name })
    }

    @Test
    fun `decodes numeric api and driver versions`() {
        val text = """
            Vulkan Instance Version: 1.4.363
            GPU0:
                apiVersion    = 4211000
                driverVersion = 2433761664
                vendorID      = 0x10de
                deviceName    = NVIDIA GeForce RTX 3060
        """.trimIndent()

        val device = VulkanInfoParser.parse(text).devices.single()

        assertEquals("1.4.312", device.apiVersion)
        assertEquals("580.65.6.0", device.driverVersionDecoded)
        assertEquals("580.65.6.0", device.driverVersion)
    }

    @Test
    fun `falls back to a synthetic name and an honest unknown vendor`() {
        val device = VulkanInfoParser.parse(VulkanFixtures.ONE_UNKNOWN_DEVICE).devices.single()

        assertEquals("GPU 0", device.name)
        assertEquals(0xFFFF, device.vendorId)
        assertNull(device.vendorName)
        assertEquals("vendor 0xffff", device.vendorLabel)
        assertNull(device.deviceId)
        assertEquals(VulkanDeviceType.UNKNOWN, device.deviceType)
    }

    @Test
    fun `parses an instance without layers or devices`() {
        val info = VulkanInfoParser.parse("Vulkan Instance Version: 1.4.363\n")

        assertEquals("1.4.363", info.instance.apiVersion)
        assertFalse(info.instance.hasValidationLayer)
        assertTrue(info.devices.isEmpty())
    }
}
