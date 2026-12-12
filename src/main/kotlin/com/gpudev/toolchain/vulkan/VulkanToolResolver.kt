/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.vulkan

import com.gpudev.toolchain.GpuToolResolver
import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.settings.ToolchainProfile

/**
 * Applies the same precedence for one Vulkan tool as [com.gpudev.toolchain.nvcc.CudaToolResolver]
 * does for CUDA: explicit profile path -> `vulkanSdk`-derived path -> PATH -> well-known install
 * locations (the adapter's last step).
 *
 * Delegates to [GpuToolResolver] so CUDA and Vulkan share one resolution path.
 */
internal object VulkanToolResolver {

    fun resolve(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        tool: VulkanTool,
        names: List<String>
    ): ResolvedTool? = GpuToolResolver.resolve(adapter, profile, tool, names)
}
