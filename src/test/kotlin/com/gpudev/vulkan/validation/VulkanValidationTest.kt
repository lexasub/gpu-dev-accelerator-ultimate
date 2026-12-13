/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanValidationTest {

    @Test
    fun `exact environment variable names match the loader contract`() {
        assertEquals("VK_LAYER_KHRONOS_validation", VulkanValidationLayers.LAYER_NAME)
        assertEquals("VkLayer_khronos_validation.json", VulkanValidationLayers.MANIFEST_NAME)
        assertEquals("VK_INSTANCE_LAYERS", VulkanValidationLayers.LAYERS_ENV)
        assertEquals("VK_LAYER_PATH", VulkanValidationLayers.LAYER_PATH_ENV)
        assertEquals("VK_ADD_LAYER_PATH", VulkanValidationLayers.ADD_LAYER_PATH_ENV)
        assertEquals("VK_LOADER_DEBUG", VulkanValidationLayers.LOADER_DEBUG_ENV)
        assertEquals("error,warn", VulkanValidationLayers.LOADER_DEBUG_VALUE)
        assertEquals("VK_KHRONOS_VALIDATION_REPORT_FLAGS", VulkanValidationLayers.REPORT_FLAGS_ENV)
        assertEquals("VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER", VulkanValidationLayers.MESSAGE_ID_FILTER_ENV)
    }

    @Test
    fun `enabling validation exports the instance layer and the loader debug flag`() {
        val env = VulkanValidationLayers.environment(
            status = VulkanValidationLayers.Status(VulkanValidationLayers.State.FOUND, null, emptyList()),
            loaderDebug = true
        )

        assertEquals(
            listOf(
                "VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation",
                "VK_LOADER_DEBUG=error,warn"
            ),
            env
        )
    }

    @Test
    fun `empty custom layer list yields no layer directories`() {
        val withBlankEntries = listOf("VK_LAYER_PATH=", "VK_ADD_LAYER_PATH=")

        assertTrue(VulkanValidationLayers.configuredDirectories(emptyList(), windows = false).isEmpty())
        assertTrue(VulkanValidationLayers.configuredDirectories(withBlankEntries, windows = false).isEmpty())
        assertTrue(VulkanValidationLayers.sdkDirectories("   ", windows = false).isEmpty())
        assertTrue(VulkanValidationLayers.pathEntries("", windows = false).isEmpty())
        assertTrue(VulkanValidationLayers.defaultLoaderDirectories(windows = true, environment = emptyMap()).isEmpty())
    }

    @Test
    fun `debug utils severity headers map to their severity labels and counts`() {
        val output = """
            Validation Error: error text
            Validation Warning: warning text
            Validation Information: info text
            Validation Verbose: verbose text
        """.trimIndent()

        val report = VulkanValidationParser.parse(output)

        assertEquals(
            listOf(
                ValidationSeverity.ERROR,
                ValidationSeverity.WARNING,
                ValidationSeverity.INFO,
                ValidationSeverity.VERBOSE
            ),
            report.findings.map { it.severity }
        )
        assertEquals(listOf("Error", "Warning", "Info", "Verbose"), report.findings.map { it.severity.label })
        assertEquals(1, report.errorCount)
        assertEquals(1, report.warningCount)
        assertEquals(1, report.infoCount)
        assertEquals(1, report.verboseCount)
        assertTrue(report.findings.first().consoleLine().startsWith("Error"))
        assertTrue(report.findings.last().consoleLine().startsWith("Verbose"))
    }
}
