/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.vulkan

import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.settings.ToolchainProfile

/**
 * Applies the same precedence for one Vulkan tool as [com.gpudev.toolchain.nvcc.CudaToolResolver]
 * does for CUDA: explicit profile path -> `vulkanSdk`-derived path -> PATH -> well-known install
 * locations (the adapter's last step).
 */
internal object VulkanToolResolver {

    @Suppress("SpreadOperator")
    fun resolve(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        tool: VulkanTool,
        names: List<String>
    ): ResolvedTool? {
        val explicit = VulkanToolkitPaths.explicitPath(profile, tool)
        if (explicit.isNotEmpty()) {
            adapter.resolveTool(explicit, ToolSource.CONFIGURED, *names.toTypedArray())?.let { return it }
        }
        VulkanToolkitPaths.derive(profile.vulkanSdk, tool)?.let { derived ->
            adapter.resolveTool(derived, ToolSource.VULKAN_SDK, *names.toTypedArray())?.let { return it }
        }
        return adapter.resolveTool("", ToolSource.PATH, *names.toTypedArray())
    }
}
