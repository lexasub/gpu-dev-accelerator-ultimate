/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.vulkan

import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VulkanToolResolutionTest {

    @Test
    fun `resolver precedence is explicit then vulkanSdk then PATH then known locations`() {
        val profile = ToolchainProfile(id = "p", name = "P")

        profile.glslcPath = "/custom/glslc"
        val explicit = RecordingAdapter(
            configured = mapOf("/custom/glslc" to ResolvedTool("/custom/glslc", ToolSource.CONFIGURED))
        )
        assertEquals(
            ResolvedTool("/custom/glslc", ToolSource.CONFIGURED),
            VulkanToolResolver.resolve(explicit, profile, VulkanTool.GLSLC, listOf("glslc"))
        )
        assertEquals(listOf("/custom/glslc" to ToolSource.CONFIGURED), explicit.calls)

        profile.glslcPath = ""
        profile.vulkanSdk = "/opt/vulkan-sdk/1.4.321.0"
        val derived = RecordingAdapter(
            configured = mapOf(
                "/opt/vulkan-sdk/1.4.321.0/bin/glslc" to
                    ResolvedTool("/opt/vulkan-sdk/1.4.321.0/bin/glslc", ToolSource.VULKAN_SDK)
            )
        )
        assertEquals(
            ResolvedTool("/opt/vulkan-sdk/1.4.321.0/bin/glslc", ToolSource.VULKAN_SDK),
            VulkanToolResolver.resolve(derived, profile, VulkanTool.GLSLC, listOf("glslc"))
        )
        assertEquals(
            listOf("/opt/vulkan-sdk/1.4.321.0/bin/glslc" to ToolSource.VULKAN_SDK),
            derived.calls
        )

        profile.vulkanSdk = ""
        val path = RecordingAdapter(path = ResolvedTool("/usr/bin/glslc", ToolSource.PATH))
        assertEquals(
            ResolvedTool("/usr/bin/glslc", ToolSource.PATH),
            VulkanToolResolver.resolve(path, profile, VulkanTool.GLSLC, listOf("glslc"))
        )
        assertEquals(listOf("" to ToolSource.PATH), path.calls)

        val known = RecordingAdapter(known = ResolvedTool("/opt/vulkan-sdk/bin/glslc", ToolSource.KNOWN_LOCATION))
        assertEquals(
            ResolvedTool("/opt/vulkan-sdk/bin/glslc", ToolSource.KNOWN_LOCATION),
            VulkanToolResolver.resolve(known, profile, VulkanTool.GLSLC, listOf("glslc"))
        )
    }

    @Test
    fun `an unusable explicit path falls through`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply { glslcPath = "/missing/glslc" }
        val adapter = RecordingAdapter(path = ResolvedTool("/usr/bin/glslc", ToolSource.PATH))

        assertEquals(
            ResolvedTool("/usr/bin/glslc", ToolSource.PATH),
            VulkanToolResolver.resolve(adapter, profile, VulkanTool.GLSLC, listOf("glslc"))
        )
        assertEquals(
            listOf("/missing/glslc" to ToolSource.CONFIGURED, "" to ToolSource.PATH),
            adapter.calls
        )
    }

    @Test
    fun `windows SDK root derives Bin with exe names`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply {
            vulkanSdk = "C:\\VulkanSDK\\1.4.321.0"
        }

        assertEquals(
            "C:\\VulkanSDK\\1.4.321.0\\Bin\\spirv-dis.exe",
            VulkanToolkitPaths.derive(profile.vulkanSdk, VulkanTool.SPIRV_DIS)
        )
        assertEquals(
            "C:\\VulkanSDK\\1.4.321.0\\Bin\\glslc.exe",
            VulkanToolkitPaths.derive(profile.vulkanSdk, VulkanTool.GLSLC)
        )
    }

    private class RecordingAdapter(
        private val configured: Map<String, ResolvedTool> = emptyMap(),
        private val path: ResolvedTool? = null,
        private val known: ResolvedTool? = null
    ) : ToolExecutionAdapter {
        val calls = mutableListOf<Pair<String, ToolSource>>()

        override fun resolve(configuredPath: String, vararg names: String): String? = null

        override fun resolveTool(
            configuredPath: String,
            configuredSource: ToolSource,
            vararg names: String
        ): ResolvedTool? {
            calls += configuredPath to configuredSource
            return when {
                configuredPath.isNotEmpty() -> configured[configuredPath]
                path != null -> path
                else -> known
            }
        }

        override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult =
            ToolResult(0, "", "", false)

        override fun localPath(toolchainPath: String): String? = toolchainPath
    }
}
