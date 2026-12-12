/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Locale

class VulkanVendorTest {

    @Test
    fun `maps well-known vendor ids`() {
        assertEquals("NVIDIA", VulkanVendor.name(0x10DE))
        assertEquals("AMD", VulkanVendor.name(0x1002))
        assertEquals("Intel", VulkanVendor.name(0x8086))
        assertEquals("Apple", VulkanVendor.name(0x106B))
        assertEquals("ARM", VulkanVendor.name(0x13B5))
        assertEquals("Qualcomm", VulkanVendor.name(0x5143))
        assertEquals("Mesa", VulkanVendor.name(0x10005))
    }

    @Test
    fun `does not invent a name for an unknown vendor`() {
        assertNull(VulkanVendor.name(0xFFFF))
        assertNull(VulkanVendor.name(null))
    }

    @Test
    fun `parses hexadecimal and decimal ids`() {
        assertEquals(0x10DE, VulkanVendor.parseId("0x10de"))
        assertEquals(0x10DE, VulkanVendor.parseId("0X10DE"))
        assertEquals(4318, VulkanVendor.parseId("4318"))
        assertNull(VulkanVendor.parseId(""))
        assertNull(VulkanVendor.parseId(null))
        assertNull(VulkanVendor.parseId("not-a-number"))
    }

    @Test
    fun `decodes packed NVIDIA driver versions`() {
        assertEquals("580.65.6.0", VulkanVendor.decodeDriverVersion("2433761664", VulkanVendor.NVIDIA))
        assertEquals("580.65.6.0", VulkanVendor.decodeDriverVersion("0x91104180", VulkanVendor.NVIDIA))
    }

    @Test
    fun `decodes generic packed driver versions`() {
        assertEquals("1.3.275", VulkanVendor.decodeDriverVersion("4206867", VulkanVendor.INTEL))
    }

    @Test
    fun `keeps versions that vulkaninfo already decoded`() {
        assertEquals("580.65.6.0", VulkanVendor.decodeDriverVersion("580.65.6.0", VulkanVendor.NVIDIA))
        assertEquals("24.1.0", VulkanVendor.decodeDriverVersion("24.1.0", VulkanVendor.AMD))
        assertEquals("1.4.312", VulkanVendor.decodeApiVersion("1.4.312"))
    }

    @Test
    fun `decodes packed api versions`() {
        assertEquals("1.3.275", VulkanVendor.decodeApiVersion("4206867"))
        assertEquals("1.4.312", VulkanVendor.decodeApiVersion("4211000"))
        assertEquals("1.3.275", VulkanVendor.decodeApiVersion("0x403113"))
    }

    @Test
    fun `formats versions independently of the default locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.3.275", VulkanVendor.decodeApiVersion("4206867"))
            assertEquals("580.65.6.0", VulkanVendor.decodeDriverVersion("2433761664", VulkanVendor.NVIDIA))
            assertEquals(
                "vendor 0xffff",
                VulkanDevice(index = 0, name = "GPU", vendorId = 0xFFFF).vendorLabel
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `maps physical device types`() {
        assertEquals(VulkanDeviceType.DISCRETE, VulkanDeviceType.fromRaw("PHYSICAL_DEVICE_TYPE_DISCRETE_GPU"))
        assertEquals(VulkanDeviceType.INTEGRATED, VulkanDeviceType.fromRaw("VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU"))
        assertEquals(VulkanDeviceType.VIRTUAL, VulkanDeviceType.fromRaw("PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU"))
        assertEquals(VulkanDeviceType.CPU, VulkanDeviceType.fromRaw("PHYSICAL_DEVICE_TYPE_CPU"))
        assertEquals(VulkanDeviceType.OTHER, VulkanDeviceType.fromRaw("PHYSICAL_DEVICE_TYPE_OTHER"))
        assertEquals(VulkanDeviceType.UNKNOWN, VulkanDeviceType.fromRaw(null))
        assertEquals(VulkanDeviceType.UNKNOWN, VulkanDeviceType.fromRaw("something else"))
    }
}
