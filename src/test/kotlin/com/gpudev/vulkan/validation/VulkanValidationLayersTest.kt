/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import com.gpudev.vulkan.run.ConsoleOutput
import com.gpudev.hostkit.ui.ExternalCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VulkanValidationLayersTest {

    @Test
    fun `found in a loader directory needs no layer path`() {
        val status = VulkanValidationLayers.status(
            loaderDirectories = listOf("/usr/share/vulkan/explicit_layer.d"),
            sdkDirectories = listOf("/opt/vulkan-sdk/1.4/share/vulkan/explicit_layer.d"),
            exists = { it == "/usr/share/vulkan/explicit_layer.d" }
        )

        assertEquals(VulkanValidationLayers.State.FOUND, status.state)
        assertEquals(null, status.layerPath)
        assertEquals(
            listOf("VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation"),
            VulkanValidationLayers.environment(status, loaderDebug = false)
        )
    }

    @Test
    fun `found only in the sdk adds vk layer path`() {
        val sdk = "/opt/vulkan-sdk/1.4/share/vulkan/explicit_layer.d"
        val status = VulkanValidationLayers.status(
            loaderDirectories = listOf("/usr/share/vulkan/explicit_layer.d"),
            sdkDirectories = listOf(sdk),
            exists = { it == sdk }
        )

        assertEquals(VulkanValidationLayers.State.NEEDS_LAYER_PATH, status.state)
        assertEquals(
            listOf(
                "VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation",
                "VK_LAYER_PATH=$sdk"
            ),
            VulkanValidationLayers.environment(status, loaderDebug = false)
        )
    }

    @Test
    fun `missing layer reports every searched directory and the install hint`() {
        val status = VulkanValidationLayers.status(
            loaderDirectories = listOf("/usr/share/vulkan/explicit_layer.d"),
            sdkDirectories = listOf("/opt/vulkan-sdk/1.4/share/vulkan/explicit_layer.d"),
            exists = { false }
        )

        assertEquals(VulkanValidationLayers.State.MISSING, status.state)
        assertFalse(status.usable)
        val message = VulkanValidationLayers.missingMessage("Local", status.searched)
        assertTrue(message.contains("vulkan-validation-layers"))
        assertTrue(message.contains("VK_LAYER_KHRONOS_validation"))
        assertTrue(message.contains(VulkanValidationLayers.MANIFEST_NAME))
        assertTrue(message.contains("/usr/share/vulkan/explicit_layer.d"))
    }

    @Test
    fun `unknown probe keeps the sdk path for a best effort run`() {
        val sdk = "/opt/vulkan-sdk/1.4/share/vulkan/explicit_layer.d"
        val status = VulkanValidationLayers.Status(
            VulkanValidationLayers.State.UNKNOWN,
            layerPath = sdk,
            searched = listOf(sdk)
        )

        assertTrue(status.usable)
        assertTrue(VulkanValidationLayers.environment(status, loaderDebug = true).contains("VK_LAYER_PATH=$sdk"))
        assertTrue(VulkanValidationLayers.environment(status, loaderDebug = true).contains("VK_LOADER_DEBUG=error,warn"))
    }

    @Test
    fun `profile environment is parsed into layer path directories`() {
        val directories = VulkanValidationLayers.configuredDirectories(
            listOf("VK_LAYER_PATH=/custom/one:/custom/two", "VK_ADD_LAYER_PATH=/custom/three", "OTHER=value"),
            windows = false
        )

        assertEquals(listOf("/custom/one", "/custom/two", "/custom/three"), directories)
    }

    @Test
    fun `sdk directories follow the posix and windows layout`() {
        assertEquals(
            listOf(
                "/opt/vulkan-sdk/1.4/share/vulkan/explicit_layer.d",
                "/opt/vulkan-sdk/1.4/etc/vulkan/explicit_layer.d"
            ),
            VulkanValidationLayers.sdkDirectories("/opt/vulkan-sdk/1.4", windows = false)
        )
        assertEquals(
            listOf(
                "C:\\VulkanSDK\\1.4\\Bin",
                "C:\\VulkanSDK\\1.4\\etc\\vulkan\\explicit_layer.d"
            ),
            VulkanValidationLayers.sdkDirectories("C:\\VulkanSDK\\1.4", windows = true)
        )
    }

    @Test
    fun `probe script and parser agree on loader and sdk hits`() {
        val loader = listOf("/usr/share/vulkan/explicit_layer.d")
        val sdk = listOf("/opt/vulkan-sdk/1.4/share/vulkan/explicit_layer.d")
        val script = VulkanValidationLayers.probeScript(loader, sdk)

        assertTrue(script.contains(VulkanValidationLayers.MANIFEST_NAME))
        assertTrue(script.contains("loader:"))
        assertTrue(script.contains("sdk:"))
        assertEquals(
            VulkanValidationLayers.State.FOUND,
            VulkanValidationLayers.statusFromProbe("loader:/usr/share/vulkan/explicit_layer.d\n", loader, sdk).state
        )
        val sdkStatus = VulkanValidationLayers.statusFromProbe("sdk:${sdk.single()}\n", loader, sdk)
        assertEquals(VulkanValidationLayers.State.NEEDS_LAYER_PATH, sdkStatus.state)
        assertEquals(sdk.single(), sdkStatus.layerPath)
        assertEquals(
            VulkanValidationLayers.State.MISSING,
            VulkanValidationLayers.statusFromProbe("", loader, sdk).state
        )
    }

    @Test
    fun `default loader directories include the distribution location`() {
        val directories = VulkanValidationLayers.defaultLoaderDirectories(
            windows = false,
            environment = mapOf("VK_LAYER_PATH" to "/custom")
        )

        assertEquals("/custom", directories.first())
        assertTrue(directories.contains("/usr/share/vulkan/explicit_layer.d"))
    }

    @Test
    fun `external command builds an argv and ignores a blank executable`() {
        val command = ExternalCommand("vkcube", listOf("--c", "2"), "/tmp")

        assertEquals(listOf("vkcube", "--c", "2"), command.argv)
        assertEquals("/tmp", command.workDirFile?.path)
        assertTrue(ExternalCommand("  ").argv.isEmpty())
    }

    @Test
    fun `console truncation keeps the head and the tail`() {
        val text = (1..20).joinToString("\n") { "line $it" }

        val truncated = ConsoleOutput.truncate(text, maxLines = 6)

        assertTrue(truncated.contains("line 1"))
        assertTrue(truncated.contains("line 20"))
        assertTrue(truncated.contains("line(s) omitted"))
        assertEquals(text, ConsoleOutput.truncate(text, maxLines = 100))
    }

    @Test
    fun `environment includes explicit layer path override and validation settings`() {
        val status = VulkanValidationLayers.Status(
            VulkanValidationLayers.State.FOUND,
            layerPath = null,
            searched = listOf("/usr/share/vulkan/explicit_layer.d")
        )

        val env = VulkanValidationLayers.environment(
            status = status,
            loaderDebug = false,
            extraLayerPath = "/custom/layers",
            reportFlags = "error, warn, perf",
            messageIdFilter = "VUID-vkCmdDraw-None-00001, VUID-vkCmdDraw-None-00002"
        )

        assertEquals(
            listOf(
                "VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation",
                "VK_LAYER_PATH=/custom/layers",
                "VK_KHRONOS_VALIDATION_REPORT_FLAGS=error,warn,perf",
                "VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER=VUID-vkCmdDraw-None-00001,VUID-vkCmdDraw-None-00002"
            ),
            env
        )
    }

    @Test
    fun `explicit layer path overrides auto detected sdk path`() {
        val status = VulkanValidationLayers.Status(
            VulkanValidationLayers.State.NEEDS_LAYER_PATH,
            layerPath = "/opt/vulkan-sdk/share/vulkan/explicit_layer.d",
            searched = emptyList()
        )

        val env = VulkanValidationLayers.environment(
            status = status,
            loaderDebug = false,
            extraLayerPath = "/home/me/layers"
        )

        assertTrue(env.contains("VK_LAYER_PATH=/home/me/layers"))
        assertFalse(env.any { it.contains("/opt/vulkan-sdk") })
    }

    @Test
    fun `blank validation settings are omitted`() {
        val status = VulkanValidationLayers.Status(VulkanValidationLayers.State.FOUND, null, emptyList())

        val env = VulkanValidationLayers.environment(
            status = status,
            loaderDebug = false,
            extraLayerPath = "   ",
            reportFlags = " ,  ",
            messageIdFilter = ""
        )

        assertEquals(listOf("VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation"), env)
    }

    @Test
    fun `report flags and message filter are normalized trimmed and deduped`() {
        val env = VulkanValidationLayers.environment(
            status = VulkanValidationLayers.Status(VulkanValidationLayers.State.FOUND, null, emptyList()),
            loaderDebug = false,
            reportFlags = " error, warn ; perf warn ",
            messageIdFilter = "VUID-A VUID-B\nVUID-A"
        )

        assertTrue(env.contains("VK_KHRONOS_VALIDATION_REPORT_FLAGS=error,warn,perf"))
        assertTrue(env.contains("VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER=VUID-A,VUID-B"))
    }

    @Test
    fun `path entries supports windows separator`() {
        assertEquals(
            listOf("C:\\layers", "D:\\more"),
            VulkanValidationLayers.pathEntries("C:\\layers;D:\\more", windows = true)
        )
    }
}
