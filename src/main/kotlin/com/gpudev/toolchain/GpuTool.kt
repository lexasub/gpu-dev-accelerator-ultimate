/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

/**
 * Tool family / execution domain. Used to group tools by SDK/runtime and to explain why a tool is
 * not applicable to a profile.
 */
enum class ToolDomain(val label: String) {
    CUDA("CUDA"),
    VULKAN("Vulkan")
}

/**
 * Common descriptor for a GPU toolchain executable across domains.
 *
 * Implemented by domain-specific enums ([com.gpudev.toolchain.nvcc.CudaTool],
 * [com.gpudev.toolchain.vulkan.VulkanTool]) so callers can resolve and report tools through one
 * path while domain-specific metadata (explicit profile field, SDK derivation) stays with the enum.
 */
interface GpuTool {
    val domain: ToolDomain
    val posixName: String
    val windowsName: String

    /** Stable identifier for generic lookup, e.g. `cuda:nvcc` or `vulkan:glslc`. */
    val id: String get() = "${domain.name.lowercase()}:$posixName"

    fun executable(windows: Boolean): String = if (windows) windowsName else posixName

    /** Executable names to try on PATH and in well-known locations, including legacy aliases. */
    fun aliases(): List<String> = listOf(posixName)
}
