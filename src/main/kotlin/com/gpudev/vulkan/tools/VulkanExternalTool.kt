/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.tools

import com.intellij.openapi.project.Project

/**
 * Extension point for external Vulkan GPU tools (frame/debug/capture) that are not owned by this
 * plugin's debugger UI.
 *
 * CPU-side debugging is handled by [com.gpudev.vulkan.debug.VulkanDebugAction] (gdb/lldb).
 * GPU shader stepping / frame capture is delegated to vendor tools via these adapters.
 */
interface VulkanExternalTool {
    /** Stable id used by the registry/tests. */
    val id: String

    /** Name shown in UI/docs. */
    val displayName: String

    /** Short NVIDIA/AMD-neutral description of what the tool provides. */
    val description: String

    /** Existing IDE action id, when the tool is already wired into plugin.xml. */
    val actionId: String?

    /** Whether the tool is integrated in this plugin (not just a stub). */
    val integrated: Boolean

    /** Best-effort local availability check; stubs may return false. */
    fun isAvailable(project: Project): Boolean

    /** Human-readable availability/setup note. */
    fun availabilityNote(project: Project): String
}
