/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.vulkan.VulkanTool
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GpuToolResolverTest {

    @Test
    fun `allTools exposes cuda and vulkan tools with stable ids`() {
        val tools = GpuToolResolver.allTools()

        assertTrue(tools.contains(CudaTool.NVCC))
        assertTrue(tools.contains(VulkanTool.GLSLC))
        assertEquals("cuda:nvcc", CudaTool.NVCC.id)
        assertEquals("vulkan:glslc", VulkanTool.GLSLC.id)
        assertEquals(ToolDomain.CUDA, CudaTool.NCU.domain)
        assertEquals(ToolDomain.VULKAN, VulkanTool.SPIRV_DIS.domain)
    }

    @Test
    fun `byId resolves stable id and executable name`() {
        assertEquals(CudaTool.NVCC, GpuToolResolver.byId("cuda:nvcc"))
        assertEquals(VulkanTool.GLSLANG_VALIDATOR, GpuToolResolver.byId("vulkan:glslangValidator"))
        assertEquals(CudaTool.NVIDIA_SMI, GpuToolResolver.byId("nvidia-smi"))
        assertNull(GpuToolResolver.byId("nope"))
        assertNull(GpuToolResolver.byId(""))
    }

    @Test
    fun `generic resolver applies same precedence for cuda and vulkan tools`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply {
            nvccPath = "/custom/nvcc"
            vulkanSdk = "/opt/vulkan-sdk/1.4.321.0"
        }

        val cuda = RecordingAdapter(
            configured = mapOf("/custom/nvcc" to ResolvedTool("/custom/nvcc", ToolSource.CONFIGURED))
        )
        assertEquals(
            ResolvedTool("/custom/nvcc", ToolSource.CONFIGURED),
            GpuToolResolver.resolve(cuda, profile, CudaTool.NVCC)
        )
        assertEquals(listOf("/custom/nvcc" to ToolSource.CONFIGURED), cuda.calls)

        val vulkan = RecordingAdapter(
            configured = mapOf(
                "/opt/vulkan-sdk/1.4.321.0/bin/glslc" to
                    ResolvedTool("/opt/vulkan-sdk/1.4.321.0/bin/glslc", ToolSource.VULKAN_SDK)
            )
        )
        assertEquals(
            ResolvedTool("/opt/vulkan-sdk/1.4.321.0/bin/glslc", ToolSource.VULKAN_SDK),
            GpuToolResolver.resolve(vulkan, profile, VulkanTool.GLSLC)
        )
        assertEquals(
            listOf("/opt/vulkan-sdk/1.4.321.0/bin/glslc" to ToolSource.VULKAN_SDK),
            vulkan.calls
        )
    }

    @Test
    fun `generic resolver falls through to PATH for any domain`() {
        val profile = ToolchainProfile(id = "p", name = "P")
        val adapter = RecordingAdapter(path = ResolvedTool("/usr/bin/nvcc", ToolSource.PATH))

        assertEquals(
            ResolvedTool("/usr/bin/nvcc", ToolSource.PATH),
            GpuToolResolver.resolve(adapter, profile, CudaTool.NVCC)
        )
        assertEquals(listOf("" to ToolSource.PATH), adapter.calls)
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
