/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanValidationParserTest {

    @Test
    fun `parses a modern error with objects spec text and a file location`() {
        val output = """
            WARNING: [Loader Message] Code 0 : env var 'VK_INSTANCE_LAYERS' defined
            Validation Error: [ VUID-VkInstanceCreateInfo-pNext-pNext ] Object 0: handle = 0x55d0f7b1d8f0, type = VK_OBJECT_TYPE_INSTANCE; | MessageID = 0x5b3b3b3b | vkCreateInstance: pNext chain includes VkDebugUtilsMessengerCreateInfoEXT
            The Vulkan spec states: pNext must be NULL or a valid pointer to a structure in the pNext chain
                Objects - 1
                [0] 0x55d0f7b1d8f0, type: VK_OBJECT_TYPE_INSTANCE
                file: /home/dev/src/main.cpp, line: 42
            Selected GPU 0: NVIDIA GeForce RTX 3060
        """.trimIndent()

        val report = VulkanValidationParser.parse(output)

        assertEquals(1, report.findings.size)
        val finding = report.findings.single()
        assertEquals(ValidationSeverity.ERROR, finding.severity)
        assertEquals("VUID-VkInstanceCreateInfo-pNext-pNext", finding.vuid)
        assertEquals("0x5b3b3b3b", finding.messageId)
        assertTrue(finding.message.contains("vkCreateInstance"))
        assertEquals(
            "pNext must be NULL or a valid pointer to a structure in the pNext chain",
            finding.specText
        )
        assertEquals(listOf(1), finding.objectGroups)
        assertEquals(2, finding.objects.size)
        assertEquals(1, finding.locations.size)
        assertEquals("/home/dev/src/main.cpp", finding.firstLocation?.file)
        assertEquals(42, finding.firstLocation?.line)
        assertTrue(report.rawOutput.contains("Selected GPU 0"))
    }

    @Test
    fun `parses warnings and information severities`() {
        val output = """
            Validation Warning: [ VUID-VkDeviceCreateInfo-pNext-pNext ] Object 0: handle = 0x1, type = VK_OBJECT_TYPE_DEVICE; | MessageID = 0x10 | vkCreateDevice: warning text
            Validation Information: [ VUID-VkQueueSubmit-pSubmits-04626 ] Object 0: handle = 0x2, type = VK_OBJECT_TYPE_QUEUE; | MessageID = 0x11 | info text
            Validation Performance Warning: [ VUID-vkCmdDraw-None-07844 ] Object 0: handle = 0x3, type = VK_OBJECT_TYPE_COMMAND_BUFFER; | MessageID = 0x12 | performance text
        """.trimIndent()

        val report = VulkanValidationParser.parse(output)

        assertEquals(3, report.findings.size)
        assertEquals(ValidationSeverity.WARNING, report.findings[0].severity)
        assertEquals(ValidationSeverity.INFO, report.findings[1].severity)
        assertEquals(ValidationSeverity.WARNING, report.findings[2].severity)
        assertEquals(0, report.errorCount)
        assertEquals(2, report.warningCount)
        assertEquals(1, report.infoCount)
    }

    @Test
    fun `parses multiple objects on the header and several locations`() {
        val output = """
            Validation Error: [ VUID-VkSubmitInfo-pWaitSemaphores-00068 ] Object 0: handle = 0x10, type = VK_OBJECT_TYPE_DEVICE; Object 1: handle = 0x20, type = VK_OBJECT_TYPE_SEMAPHORE; | MessageID = 0x22 | vkQueueSubmit: duplicate semaphore
                file: /a/one.cpp, line: 10
                /b/two.cpp:20
                file: /c/three.cpp (30)
        """.trimIndent()

        val finding = VulkanValidationParser.parse(output).findings.single()

        assertEquals(2, finding.objects.size)
        assertEquals(
            listOf("/a/one.cpp" to 10, "/b/two.cpp" to 20, "/c/three.cpp" to 30),
            finding.locations.map { it.file to it.line }
        )
        assertEquals("/a/one.cpp:10", finding.firstLocation?.display())
    }

    @Test
    fun `joins multi line message continuations`() {
        val output = """
            Validation Error: [ VUID-VkShaderModuleCreateInfo-pCode-08740 ] Object 0: handle = 0x1, type = VK_OBJECT_TYPE_DEVICE; | MessageID = 0x33 | vkCreateShaderModule:
                SPIR-V module is invalid
                The entry point is missing
        """.trimIndent()

        val finding = VulkanValidationParser.parse(output).findings.single()

        assertTrue(finding.message.contains("SPIR-V module is invalid"))
        assertTrue(finding.message.contains("The entry point is missing"))
    }

    @Test
    fun `ignores unrelated stderr and loader noise`() {
        val output = """
            ERROR: [Loader Message] Code 0 : vkCreateInstance: Found no drivers!
            WARNING | LAYER: env var 'VK_INSTANCE_LAYERS' defined and adding layers
            Selected GPU 0: NVIDIA GeForce RTX 3060, type: DiscreteGpu
            some app output: 42
        """.trimIndent()

        val report = VulkanValidationParser.parse(output)

        assertTrue(report.isClean)
        assertEquals(0, report.findings.size)
    }

    @Test
    fun `keeps a truncated final finding without crashing`() {
        val output = "Validation Error: [ VUID-VkDeviceCreateInfo-pNext-pNext ] Object 0: handle = 0x1234"

        val report = VulkanValidationParser.parse(output)

        assertEquals(1, report.findings.size)
        assertEquals("VUID-VkDeviceCreateInfo-pNext-pNext", report.findings.single().vuid)
        assertNotNull(report.findings.single().message)
    }

    @Test
    fun `aggregates top VUIDs and formats the summary`() {
        val output = """
            Validation Error: [ VUID-A ] Object 0: handle = 0x1, type = VK_OBJECT_TYPE_DEVICE; | MessageID = 0x1 | first
            Validation Error: [ VUID-B ] Object 0: handle = 0x2, type = VK_OBJECT_TYPE_DEVICE; | MessageID = 0x2 | second
            Validation Error: [ VUID-A ] Object 0: handle = 0x3, type = VK_OBJECT_TYPE_DEVICE; | MessageID = 0x3 | third
        """.trimIndent()

        val report = VulkanValidationParser.parse(output)

        assertEquals(listOf(VuidCount("VUID-A", 2), VuidCount("VUID-B", 1)), report.topVuids)
        val headline = report.headline()
        assertTrue(headline.contains("3 errors"))
        assertTrue(headline.contains("0 warnings"))
        assertTrue(headline.contains("VUID-A (2)"))
        assertTrue(report.consoleBody().startsWith(headline))
    }

    @Test
    fun `detects a missing validation layer in loader output`() {
        assertTrue(
            VulkanValidationParser.layerMissing(
                "ERROR: [Loader Message] Code 0 : VK_LAYER_KHRONOS_validation was not found"
            )
        )
        assertTrue(
            VulkanValidationParser.layerMissing(
                "Warning: layer \"VK_LAYER_KHRONOS_validation\" is not present on this system"
            )
        )
        assertFalse(
            VulkanValidationParser.layerMissing(
                "WARNING: [Loader Message] Code 0 : env var 'VK_INSTANCE_LAYERS' defined and adding " +
                    "layers \"VK_LAYER_KHRONOS_validation\""
            )
        )
    }

    @Test
    fun `strips ansi escapes before parsing`() {
        val output = "\u001B[31mValidation Error: [ VUID-A ] Object 0: handle = 0x1, type = " +
            "VK_OBJECT_TYPE_DEVICE; | MessageID = 0x1 | red text\u001B[0m"

        val report = VulkanValidationParser.parse(output)

        assertEquals(1, report.findings.size)
        assertFalse(report.rawOutput.contains("\u001B["))
    }
}
