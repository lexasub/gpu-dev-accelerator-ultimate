/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.toolchain.nvcc.CudaKnownLocations
import com.gpudev.toolchain.nvcc.ProbeParts
import com.gpudev.toolchain.vulkan.VulkanKnownLocations
import com.gpudev.toolchain.vulkan.VulkanTool
import com.gpudev.hostkit.remote.ToolResult

/**
 * Last-resort tool lookup shared by every adapter: CUDA and Vulkan install locations.
 *
 * A tool name belongs to one family, so a CUDA name keeps the exact CUDA-only probe and resolution
 * order it had before Vulkan support existed; only a Vulkan tool searches the Vulkan roots. The
 * remote side still runs one shell command per tool.
 */
internal object KnownToolLocations {

    const val PROBE_TIMEOUT_MS = 15_000

    private val VULKAN_NAMES: Set<String> =
        VulkanTool.values().flatMap { it.aliases() }.toSet()

    /** Local search for the family that owns the requested executable names. */
    fun resolveLocally(names: List<String>): String? =
        if (isVulkan(names)) {
            VulkanKnownLocations.resolveLocally(names)
        } else {
            CudaKnownLocations.resolveLocally(names)
        }

    /** One shell command that checks the roots and candidate shapes of the owning family. */
    fun remoteProbeCommand(names: List<String>): String {
        if (names.isEmpty()) return "true"
        val parts = probeParts(names)
        return "for d in ${parts.roots}; do ${parts.checks}; done"
    }

    /** Runs the probe once and returns its first non-blank line, or `null`. */
    fun probeRemotely(names: List<String>, execute: (List<String>) -> ToolResult?): String? {
        if (names.isEmpty()) return null
        val result = execute(listOf("sh", "-c", remoteProbeCommand(names))) ?: return null
        if (!result.success) return null
        return result.stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    }

    private fun probeParts(names: List<String>): ProbeParts =
        if (isVulkan(names)) VulkanKnownLocations.probeParts(names) else CudaKnownLocations.probeParts(names)

    private fun isVulkan(names: List<String>): Boolean = names.any { it in VULKAN_NAMES }
}
