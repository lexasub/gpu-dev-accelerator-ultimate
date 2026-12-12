/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.toolchain.settings.ToolchainFlavor

/**
 * Pure presentation/enablement decisions for GPU actions.
 *
 * Keeps UI gating flavor-aware without duplicating domain rules in each action.
 */
object GpuActionPresentation {

    fun cudaToolUnavailableReason(flavor: ToolchainFlavor): String? =
        if (flavor.usesCuda) null
        else "Active GPU toolchain profile '${flavor.label}' does not include CUDA tools."

    fun vulkanToolUnavailableReason(flavor: ToolchainFlavor): String? =
        if (flavor.usesVulkan) null
        else "Active GPU toolchain profile '${flavor.label}' does not include Vulkan tools."
}
