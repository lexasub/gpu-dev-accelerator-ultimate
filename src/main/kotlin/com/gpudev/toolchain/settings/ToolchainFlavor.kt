/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

/**
 * Which GPU toolchain a [ToolchainProfile] describes.
 *
 * The flavor decides which tools are applicable at all, so a Vulkan-only machine never reports a
 * missing `nvcc` as a blocking problem. [CUDA] is the default so XML written before the flavor
 * existed keeps its historical behaviour.
 */
enum class ToolchainFlavor(val label: String, val description: String) {
    CUDA(
        "CUDA",
        "NVIDIA CUDA Toolkit. nvcc is required; the Vulkan shader tools do not apply."
    ),
    VULKAN(
        "Vulkan",
        "Vulkan / SPIR-V shader toolchain. A shader compiler is required; CUDA tools do not apply."
    ),
    BOTH(
        "CUDA + Vulkan",
        "Both toolchains on one machine. nvcc and a shader compiler are required."
    );

    /** CUDA tools (nvcc, ncu, nsys, compute-sanitizer, cuda-gdb, ...) apply to this profile. */
    val usesCuda: Boolean get() = this != VULKAN

    /** Vulkan tools (shader compiler, spirv-dis, spirv-val, vulkaninfo, ...) apply to this profile. */
    val usesVulkan: Boolean get() = this != CUDA
}
