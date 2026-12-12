/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.tools

import com.gpudev.toolchain.GpuToolchain
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.openapi.project.Project

/** Built-in external Vulkan GPU tool adapters/stubs. */
object VulkanExternalToolRegistry {

    private val builtIns: List<VulkanExternalTool> = listOf(
        RenderDocExternalTool(),
        NsightGraphicsExternalTool(),
        AmdRgpExternalTool()
    )

    fun all(): List<VulkanExternalTool> = builtIns

    fun findById(id: String): VulkanExternalTool? = builtIns.firstOrNull { it.id == id }
}

/** RenderDoc capture is integrated via the existing action; this adapter exposes it to the registry. */
class RenderDocExternalTool : VulkanExternalTool {
    override val id: String = "renderdoc"
    override val displayName: String = "RenderDoc"
    override val description: String =
        "Frame capture and GPU/CPU API inspection. Integrated as a capture launcher; open captures in RenderDoc GUI."
    override val actionId: String? = "GPUDev.RenderDocCapture"
    override val integrated: Boolean = true

    override fun isAvailable(project: Project): Boolean = GpuToolchain.renderdoc(project) != null

    override fun availabilityNote(project: Project): String {
        val path = GpuToolchain.renderdoc(project)
        return if (path != null) "renderdoccmd found: $path" else "renderdoccmd not found (install RenderDoc or set tool path)."
    }
}

/**
 * Stub adapter for NVIDIA Nsight Graphics.
 *
 * Not integrated in this change (no local verification here). The intended workflow is launching
 * the Vulkan app under Nsight Graphics for frame capture/shader debugging on NVIDIA.
 */
class NsightGraphicsExternalTool : VulkanExternalTool {
    override val id: String = "nsight-graphics"
    override val displayName: String = "NVIDIA Nsight Graphics"
    override val description: String =
        "NVIDIA frame debugger/profiler for Vulkan (GPU capture, shader inspection). External tool; not integrated."
    override val actionId: String? = null
    override val integrated: Boolean = false

    override fun isAvailable(project: Project): Boolean =
        PathEnvironmentVariableUtil.findInPath("ngfx") != null ||
            PathEnvironmentVariableUtil.findInPath("nv-nsight-gfx-cli") != null

    override fun availabilityNote(project: Project): String =
        if (isAvailable(project)) "Nsight Graphics CLI detected on PATH."
        else "Stub adapter: install NVIDIA Nsight Graphics and launch captures externally (NVIDIA)."
}

/**
 * Stub adapter for AMD Radeon GPU Profiler (RGP).
 *
 * Not integrated/verified in this environment (no AMD hardware). Intended workflow: capture a
 * Vulkan app with RGP for AMD GPU profiling/frame analysis.
 */
class AmdRgpExternalTool : VulkanExternalTool {
    override val id: String = "amd-rgp"
    override val displayName: String = "AMD Radeon GPU Profiler (RGP)"
    override val description: String =
        "AMD Vulkan frame profiler/capture tool. External tool; stub adapter (no AMD hardware verification)."
    override val actionId: String? = null
    override val integrated: Boolean = false

    override fun isAvailable(project: Project): Boolean =
        PathEnvironmentVariableUtil.findInPath("rgp") != null ||
            PathEnvironmentVariableUtil.findInPath("RadeonGPUProfiler") != null

    override fun availabilityNote(project: Project): String =
        if (isAvailable(project)) "RGP executable detected on PATH."
        else "Stub adapter: install AMD Radeon GPU Profiler and capture externally (AMD)."
}
