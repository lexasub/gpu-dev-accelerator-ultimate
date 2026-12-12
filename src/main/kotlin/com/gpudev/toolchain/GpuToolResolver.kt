/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.CudaToolkitPaths
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.vulkan.VulkanTool
import com.gpudev.toolchain.vulkan.VulkanToolkitPaths

/**
 * Unified resolution for any [GpuTool] across domains.
 *
 * Precedence is the same for every tool: explicit profile path -> SDK-root-derived path ->
 * PATH -> well-known install locations (adapter's last step). Domain-specific explicit/derived
 * path logic stays in [CudaToolkitPaths] / [VulkanToolkitPaths].
 */
internal object GpuToolResolver {

    /** All known tools across domains, in stable order. */
    fun allTools(): List<GpuTool> = CudaTool.values().toList() + VulkanTool.values().toList()

    /** Generic lookup by stable id (e.g. `cuda:nvcc`, `vulkan:glslc`) or by posix executable name. */
    fun byId(id: String): GpuTool? {
        val normalized = id.trim()
        if (normalized.isEmpty()) return null
        return allTools().firstOrNull { it.id == normalized }
            ?: allTools().firstOrNull { it.posixName == normalized }
    }

    @Suppress("SpreadOperator")
    fun resolve(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        tool: GpuTool,
        names: List<String> = tool.aliases()
    ): ResolvedTool? {
        val explicit = explicitPath(profile, tool)
        if (explicit.isNotEmpty()) {
            adapter.resolveTool(explicit, ToolSource.CONFIGURED, *names.toTypedArray())?.let { return it }
        }
        val derived = derivedPath(profile, tool)
        if (derived != null) {
            adapter.resolveTool(derived.first, derived.second, *names.toTypedArray())?.let { return it }
        }
        return adapter.resolveTool("", ToolSource.PATH, *names.toTypedArray())
    }

    fun explicitPath(profile: ToolchainProfile, tool: GpuTool): String = when (tool) {
        is CudaTool -> CudaToolkitPaths.explicitPath(profile, tool)
        is VulkanTool -> VulkanToolkitPaths.explicitPath(profile, tool)
        else -> ""
    }

    /** Derived path and its provenance, or `null` when the domain has no pinned SDK root. */
    fun derivedPath(profile: ToolchainProfile, tool: GpuTool): Pair<String, ToolSource>? = when (tool) {
        is CudaTool -> CudaToolkitPaths.derive(profile.cudaRoot, tool)?.let { it to ToolSource.CUDA_ROOT }
        is VulkanTool -> VulkanToolkitPaths.derive(profile.vulkanSdk, tool)?.let { it to ToolSource.VULKAN_SDK }
        else -> null
    }
}
