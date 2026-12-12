/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanInfoFailureTest {

    @Test
    fun `classifies found no drivers`() {
        val failure = failureOf(parse(1, VulkanFixtures.FOUND_NO_DRIVERS))

        assertEquals(VulkanFailureKind.NO_DRIVER, failure.kind)
        assertEquals("Found no drivers!", failure.detail)
    }

    @Test
    fun `classifies incompatible driver before the generic instance failure`() {
        val text = "Cannot create Vulkan instance.\n" + VulkanFixtures.INCOMPATIBLE_DRIVER

        val failure = failureOf(parse(1, text))

        assertEquals(VulkanFailureKind.INCOMPATIBLE_DRIVER, failure.kind)
        assertTrue(failure.detail!!.contains("ERROR_INCOMPATIBLE_DRIVER"))
    }

    @Test
    fun `classifies cannot create instance`() {
        val failure = failureOf(parse(1, VulkanFixtures.CANNOT_CREATE_INSTANCE))

        assertEquals(VulkanFailureKind.CANNOT_CREATE_INSTANCE, failure.kind)
        assertEquals("Cannot create Vulkan instance.", failure.detail)
    }

    @Test
    fun `classifies empty output`() {
        val failure = failureOf(parse(0, ""))

        assertEquals(VulkanFailureKind.EMPTY_OUTPUT, failure.kind)
    }

    @Test
    fun `classifies local command not found`() {
        val failure = failureOf(VulkanInfoParser.parseResult(-1, "", VulkanFixtures.COMMAND_NOT_FOUND))

        assertEquals(VulkanFailureKind.VULKANINFO_MISSING, failure.kind)
    }

    @Test
    fun `classifies remote command not found`() {
        val failure = failureOf(VulkanInfoParser.parseResult(127, "", VulkanFixtures.REMOTE_COMMAND_NOT_FOUND))

        assertEquals(VulkanFailureKind.VULKANINFO_MISSING, failure.kind)
        assertEquals("vulkaninfo: command not found", failure.detail)
    }

    @Test
    fun `classifies a machine without a usable GPU as no driver`() {
        val failure = failureOf(parse(1, VulkanFixtures.LOCAL_NO_GPU))

        assertEquals(VulkanFailureKind.NO_DRIVER, failure.kind)
        assertTrue(failure.detail!!.contains("Failed to detect any valid GPUs"))
    }

    @Test
    fun `does not confuse a missing ICD library with a missing vulkaninfo`() {
        val text = "ERROR: [Loader Message] Code 0 : dlopen: libvulkan_intel.so.1: " +
            "cannot open shared object file: No such file or directory"

        val failure = failureOf(parse(1, text))

        assertEquals(VulkanFailureKind.UNKNOWN, failure.kind)
    }

    @Test
    fun `classifies unknown failures with a diagnostic line`() {
        val failure = failureOf(parse(3, "MESA: info: could not get caps: Function not implemented"))

        assertEquals(VulkanFailureKind.UNKNOWN, failure.kind)
        assertEquals("MESA: info: could not get caps: Function not implemented", failure.detail)
    }

    @Test
    fun `classifies timeouts`() {
        val failure = failureOf(VulkanInfoParser.parseResult(-1, "", "", timedOut = true))

        assertEquals(VulkanFailureKind.TIMEOUT, failure.kind)
    }

    @Test
    fun `devices win over a non-zero exit code`() {
        val result = VulkanInfoParser.parseResult(1, VulkanFixtures.THREE_RTX_3060, "")

        assertTrue(result is VulkanProbeResult.Success)
        assertEquals(3, (result as VulkanProbeResult.Success).info.devices.size)
    }

    @Test
    fun `a clean run with no devices is a successful zero-device probe`() {
        val result = VulkanInfoParser.parseResult(0, "Vulkan Instance Version: 1.4.363\n", "")

        assertTrue(result is VulkanProbeResult.Success)
        assertTrue((result as VulkanProbeResult.Success).info.devices.isEmpty())
    }

    private fun parse(exitCode: Int, text: String): VulkanProbeResult =
        VulkanInfoParser.parseResult(exitCode, text, "")

    private fun failureOf(result: VulkanProbeResult): VulkanFailure {
        assertTrue(result is VulkanProbeResult.Failure)
        return (result as VulkanProbeResult.Failure).failure
    }
}
