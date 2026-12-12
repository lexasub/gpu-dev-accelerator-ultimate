/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.nvcc

import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.settings.ToolchainProfile

/** Where a resolved tool path came from, so diagnostics can explain the choice. */
internal enum class ToolSource(val label: String) {
    CONFIGURED("configured path"),
    CUDA_ROOT("CUDA toolkit root"),
    VULKAN_SDK("Vulkan SDK root"),
    PATH("PATH"),
    KNOWN_LOCATION("well-known location")
}

/** A tool path plus the stage of the resolution chain that produced it. */
internal data class ResolvedTool(val path: String, val source: ToolSource)

/**
 * Applies the documented precedence for one CUDA tool without duplicating it at every call site:
 * explicit profile path -> `cudaRoot`-derived path -> PATH -> well-known install locations.
 *
 * The adapter supplies the actual probing (filesystem locally, one shell command remotely) and
 * reports whether a PATH or well-known match was used; this object only states the stage order.
 */
internal object CudaToolResolver {

    @Suppress("SpreadOperator")
    fun resolve(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        tool: CudaTool,
        names: List<String>
    ): ResolvedTool? {
        val explicit = CudaToolkitPaths.explicitPath(profile, tool)
        if (explicit.isNotEmpty()) {
            adapter.resolveTool(explicit, ToolSource.CONFIGURED, *names.toTypedArray())?.let { return it }
        }
        CudaToolkitPaths.derive(profile.cudaRoot, tool)?.let { derived ->
            adapter.resolveTool(derived, ToolSource.CUDA_ROOT, *names.toTypedArray())?.let { return it }
        }
        return adapter.resolveTool("", ToolSource.PATH, *names.toTypedArray())
    }
}
