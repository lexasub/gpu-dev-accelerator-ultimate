/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import java.io.File

/**
 * Last-resort local locations for `vulkaninfo` when it is not on `PATH`.
 *
 * The order mirrors the documented fallback: distribution paths first, then the Vulkan SDK
 * selected through `$VULKAN_SDK`, then the Arch `vulkan-tools` layout. Only executables that
 * actually exist are returned, so a missing path is never reported as a device source.
 */
object VulkanInfoLocations {

    private const val SYSTEM_VULKANINFO = "/usr/bin/vulkaninfo"
    private const val LOCAL_VULKANINFO = "/usr/local/bin/vulkaninfo"
    private const val VULKAN_TOOLS_VULKANINFO = "/usr/lib/vulkan-tools/vulkaninfo"

    fun candidates(vulkanSdk: String?): List<String> = buildList {
        add(SYSTEM_VULKANINFO)
        add(LOCAL_VULKANINFO)
        val sdk = vulkanSdk?.trim()?.takeIf { it.isNotEmpty() }
        if (sdk != null) add("$sdk/bin/vulkaninfo")
        add(VULKAN_TOOLS_VULKANINFO)
    }

    fun firstExecutable(
        vulkanSdk: String?,
        canExecute: (String) -> Boolean = { File(it).canExecute() }
    ): String? = candidates(vulkanSdk).firstOrNull(canExecute)
}
