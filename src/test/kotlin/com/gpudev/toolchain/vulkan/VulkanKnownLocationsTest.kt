/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.vulkan

import com.gpudev.toolchain.exec.ToolResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class VulkanKnownLocationsTest {

    @Test
    fun `posix roots put the SDK env first and versioned roots before distribution paths`() {
        assertEquals(
            listOf(
                "/opt/vulkan-sdk/1.4.321.0",
                "/opt/vulkan-sdk",
                "/usr/local/vulkan-sdk",
                "/usr",
                "/opt/vulkan-sdk/1.4.300.0",
                "/usr/local",
                "/usr/lib/vulkan-tools",
                "/usr/share/vulkan"
            ),
            VulkanKnownLocations.roots(
                false,
                listOf("/opt/vulkan-sdk/1.4.300.0"),
                "/opt/vulkan-sdk/1.4.321.0"
            )
        )
    }

    @Test
    fun `windows roots use the versioned SDK directory`() {
        assertEquals(
            listOf("C:\\VulkanSDK\\1.4.321.0", "C:\\VulkanSDK\\1.4.300.0"),
            VulkanKnownLocations.roots(true, listOf("1.4.321.0", "1.4.300.0"))
        )
    }

    @Test
    fun `posix candidates try bin, the tool itself and its own directory`() {
        val candidates = VulkanKnownLocations.candidates(
            false,
            listOf("/opt/vulkan-sdk/1.4.321.0"),
            listOf("glslc")
        )

        assertEquals(
            listOf(
                "/opt/vulkan-sdk/1.4.321.0/bin/glslc",
                "/opt/vulkan-sdk/1.4.321.0/glslc",
                "/opt/vulkan-sdk/1.4.321.0/glslc/glslc"
            ),
            candidates
        )
    }

    @Test
    fun `windows candidates append exe and use the SDK Bin directory`() {
        val candidates = VulkanKnownLocations.candidates(
            true,
            listOf("C:\\VulkanSDK\\1.4.321.0"),
            listOf("glslc")
        )

        assertEquals("C:\\VulkanSDK\\1.4.321.0\\Bin\\glslc.exe", candidates.first())
        assertTrue(candidates.contains("C:\\VulkanSDK\\1.4.321.0\\glslc\\glslc.exe"))
    }

    @Test
    fun `versioned SDK directories sort numerically highest first`() {
        assertEquals(
            listOf("1.4.321.0", "1.4.310.0", "1.4.300.0", "1.3.290.0"),
            VulkanKnownLocations.sortVersionedDescending(
                listOf("1.3.290.0", "1.4.310.0", "not-a-version", "1.4.321.0", "1.4.300.0")
            )
        )
    }

    @Test
    fun `real SDK shape resolves the shader compiler and a tool in its own directory`() {
        val root = Files.createTempDirectory("gpudev-vulkan-sdk-").toFile()
        try {
            val glslc = File(root, "bin/glslc").apply {
                parentFile.mkdirs()
                writeText("#!/bin/sh\n")
                setExecutable(true)
            }
            val renderdoc = File(root, "renderdoccmd/renderdoccmd").apply {
                parentFile.mkdirs()
                writeText("#!/bin/sh\n")
                setExecutable(true)
            }

            val roots = listOf(root.absolutePath)
            assertEquals(glslc.absolutePath, VulkanKnownLocations.resolveInRoots(false, roots, listOf("glslc")))
            assertEquals(
                renderdoc.absolutePath,
                VulkanKnownLocations.resolveInRoots(false, roots, listOf("renderdoccmd"))
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `remote probe is one shell command that includes the SDK env and versioned roots`() {
        val command = commandFor(listOf("glslc", "spirv-dis"))

        assertTrue(command.contains("\${VULKAN_SDK:-}"))
        assertTrue(command.contains("/opt/vulkan-sdk"))
        assertTrue(command.contains("ls -d /opt/vulkan-sdk/*"))
        assertTrue(command.contains("sort -Vr"))
        assertTrue(command.contains("[ -x \"\$d/bin/glslc\" ]"))
        assertTrue(command.contains("[ -x \"\$d/spirv-dis/spirv-dis\" ]"))
        assertTrue(command.contains("/usr/lib/vulkan-tools"))
    }

    @Test
    fun `remote probe runs once and returns only the first non-blank line`() {
        val commands = mutableListOf<List<String>>()
        val result = VulkanKnownLocations.probeRemotely(listOf("glslc")) { command ->
            commands += command
            ToolResult(0, "\n/opt/vulkan-sdk/1.4.321.0/bin/glslc\n/usr/bin/glslc\n", "", false)
        }

        assertEquals("/opt/vulkan-sdk/1.4.321.0/bin/glslc", result)
        assertEquals(1, commands.size)
        assertEquals(listOf("sh", "-c", commandFor(listOf("glslc"))), commands.single())
    }

    @Test
    fun `remote probe reports not found for blank output or failure`() {
        assertNull(VulkanKnownLocations.probeRemotely(listOf("glslc")) { ToolResult(0, "  \n", "", false) })
        assertNull(VulkanKnownLocations.probeRemotely(listOf("glslc")) { ToolResult(127, "", "sh: not found", false) })
        assertNull(VulkanKnownLocations.probeRemotely(listOf("glslc")) { null })
    }

    private fun commandFor(names: List<String>): String {
        val parts = VulkanKnownLocations.probeParts(names)
        return "for d in ${parts.roots}; do ${parts.checks}; done"
    }

    @Test
    fun `tool executable names cover the Windows exe form`() {
        assertEquals("glslc", VulkanTool.GLSLC.executable(false))
        assertEquals("glslc.exe", VulkanTool.GLSLC.executable(true))
        assertTrue(VulkanTool.GLSLANG_VALIDATOR.aliases().contains("glslang"))
        assertFalse(VulkanTool.SPIRV_DIS.aliases().contains("glslang"))
    }
}
