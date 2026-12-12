/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.GpuTool
import com.gpudev.toolchain.ToolDomain
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.settings.ToolchainFlavor
import com.gpudev.toolchain.vulkan.VulkanTool

/** Tool family, used to explain why a tool is not applicable to a profile. */
internal enum class ToolFamily(val label: String) {
    CUDA("CUDA"),
    VULKAN("Vulkan");

    companion object {
        fun of(domain: ToolDomain): ToolFamily = when (domain) {
            ToolDomain.CUDA -> CUDA
            ToolDomain.VULKAN -> VULKAN
        }
    }
}

/** One concrete executable that can satisfy a [ToolRequirement]. */
internal sealed interface FlavorTool {
    val tool: GpuTool
    val executableName: String get() = tool.posixName
    val family: ToolFamily get() = ToolFamily.of(tool.domain)

    data class Cuda(override val tool: CudaTool) : FlavorTool
    data class Vulkan(override val tool: VulkanTool) : FlavorTool
}

/**
 * One line in the flavor tool matrix.
 *
 * [alternatives] are acceptable executables in preference order; the first one found satisfies the
 * requirement (this is how "glslc or glslangValidator" is expressed). [probed] says whether the
 * legacy diagnostics/wizard flow currently runs a `--version` probe for the requirement. CUDA's
 * `nvdisasm` and `nvidia-smi` are listed for applicability and N/A rendering, but the diagnostics
 * action keeps its historical probe list so CUDA output stays byte-identical.
 */
internal data class ToolRequirement(
    val label: String,
    val alternatives: List<FlavorTool>,
    val required: Boolean,
    val probed: Boolean = true
) {
    val family: ToolFamily get() = alternatives.first().family

    /** True when [executableName] is one of the executables this requirement accepts. */
    fun accepts(executableName: String): Boolean =
        alternatives.any { it.executableName == executableName }
}

/**
 * The required and optional tools of each [ToolchainFlavor].
 *
 * Vulkan has one required *group* (a shader compiler, glslc preferred and glslangValidator
 * accepted); every other Vulkan tool is optional. CUDA keeps `nvcc` as its only required tool.
 * `BOTH` is the union, so both `nvcc` and a shader compiler are required.
 */
internal object FlavorToolMatrix {

    /** CUDA tools in the order the diagnostics action has always reported them. */
    private val CUDA_TOOLS = listOf(
        ToolRequirement("nvcc", listOf(FlavorTool.Cuda(CudaTool.NVCC)), required = true),
        ToolRequirement("ncu", listOf(FlavorTool.Cuda(CudaTool.NCU)), required = false),
        ToolRequirement("nsys", listOf(FlavorTool.Cuda(CudaTool.NSYS)), required = false),
        ToolRequirement(
            "compute-sanitizer",
            listOf(FlavorTool.Cuda(CudaTool.SANITIZER)),
            required = false
        ),
        ToolRequirement("cuda-gdb", listOf(FlavorTool.Cuda(CudaTool.CUDA_GDB)), required = false),
        ToolRequirement("nvdisasm", listOf(FlavorTool.Cuda(CudaTool.NVDISASM)), required = false, probed = false),
        ToolRequirement("nvidia-smi", listOf(FlavorTool.Cuda(CudaTool.NVIDIA_SMI)), required = false, probed = false)
    )

    private val VULKAN_TOOLS = listOf(
        ToolRequirement(
            "shader compiler",
            listOf(
                FlavorTool.Vulkan(VulkanTool.GLSLC),
                FlavorTool.Vulkan(VulkanTool.GLSLANG_VALIDATOR)
            ),
            required = true
        ),
        ToolRequirement("spirv-dis", listOf(FlavorTool.Vulkan(VulkanTool.SPIRV_DIS)), required = false),
        ToolRequirement("spirv-val", listOf(FlavorTool.Vulkan(VulkanTool.SPIRV_VAL)), required = false),
        ToolRequirement("vulkaninfo", listOf(FlavorTool.Vulkan(VulkanTool.VULKANINFO)), required = false),
        ToolRequirement("renderdoccmd", listOf(FlavorTool.Vulkan(VulkanTool.RENDERDOC)), required = false)
    )

    /** Every requirement of the flavor, required and optional, in preference order. */
    fun applicable(flavor: ToolchainFlavor): List<ToolRequirement> = when (flavor) {
        ToolchainFlavor.CUDA -> CUDA_TOOLS
        ToolchainFlavor.VULKAN -> VULKAN_TOOLS
        ToolchainFlavor.BOTH -> CUDA_TOOLS + VULKAN_TOOLS
    }

    /** Requirements the diagnostics/wizard flows can actually probe for this flavor. */
    fun probed(flavor: ToolchainFlavor): List<ToolRequirement> =
        applicable(flavor).filter { it.probed }

    /** The subset that must be present for the profile to be considered healthy. */
    fun required(flavor: ToolchainFlavor): List<ToolRequirement> =
        applicable(flavor).filter { it.required }

    /**
     * Tools that do not apply at all, rendered as `N/A` instead of a failure.
     *
     * Only a Vulkan-only profile lists them: a CUDA profile keeps its historical report unchanged,
     * and a BOTH profile uses every family. The point is to explain why `nvcc` is not a blocking
     * problem on an AMD/Intel/Apple machine.
     */
    fun notApplicable(flavor: ToolchainFlavor): List<ToolRequirement> =
        if (flavor == ToolchainFlavor.VULKAN) CUDA_TOOLS else emptyList()

    /** N/A labels for the report, e.g. `nvcc (CUDA tools do not apply)`. */
    fun notApplicableLabels(flavor: ToolchainFlavor): List<String> =
        notApplicable(flavor).map { "${it.label} (${it.family.label} tools do not apply)" }

    /** The shader-compiler requirement, or `null` for a CUDA-only profile. */
    fun shaderCompiler(flavor: ToolchainFlavor): ToolRequirement? =
        VULKAN_TOOLS.first().takeIf { flavor.usesVulkan }
}
