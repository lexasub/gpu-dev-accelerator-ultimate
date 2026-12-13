/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import java.io.File

/**
 * One launch requested from a graphics debugger: start a program under the tool and/or open a
 * capture it produced.
 *
 * [captureFile] is a capture *template* (RenderDoc appends `_frame<N>.rdc` to it), not a finished
 * path; a provider that writes a capture resolves the real file. A blank value means "use the
 * provider default".
 */
data class VulkanDebugLaunchRequest(
    val executable: String,
    val arguments: List<String> = emptyList(),
    val workingDirectory: String? = null,
    val captureFile: String? = null,
    val waitForExit: Boolean = true
) {
    /** The program's own argv, without the debugger front-end; empty when no program was chosen. */
    val programArgv: List<String>
        get() = if (executable.isBlank()) emptyList() else listOf(executable) + arguments
}

/** Whether one provider can run for this project, plus the user-facing reason when it cannot. */
data class VulkanDebuggerAvailability(val available: Boolean, val reason: String? = null) {

    companion object {
        fun ready(): VulkanDebuggerAvailability = VulkanDebuggerAvailability(true)

        fun unavailable(reason: String): VulkanDebuggerAvailability = VulkanDebuggerAvailability(false, reason)
    }
}

/**
 * Result of a provider action. [command] is the argv that ran (or would have run) and [captures]
 * holds the files the tool produced or opened, so the console can explain a failure without the
 * caller knowing anything about the vendor tool.
 */
data class VulkanDebuggerOutcome(
    val providerId: String,
    val success: Boolean,
    val message: String,
    val command: List<String> = emptyList(),
    val captures: List<File> = emptyList()
)

/**
 * A vendor-neutral Vulkan graphics debugger: frame capture, capture replay, or both.
 *
 * Implementations are contributed through the `com.jakubjirak.gpudev.ultimate.vulkanDebuggerProvider`
 * extension point and discovered by [VulkanDebuggerRegistry]. The plugin ships
 * [RenderDocDebuggerProvider]; AMD Radeon GPU Profiler is the intended second implementation and
 * only has to implement this interface. There is deliberately no RGP stub provider, so a machine
 * without RGP never shows a broken entry.
 *
 * Implementations must degrade without throwing: [availability] runs whenever a debug action is
 * invoked, and the registry turns a thrown exception into an unavailable status. Nothing here is
 * called at plugin startup.
 *
 * This is the GUI/frame-debugging seam. CPU-side debugging of a Vulkan app lives in
 * [VulkanDebugAction] and is intentionally not part of this contract.
 */
interface VulkanDebuggerProvider {

    /** Stable identifier used in logs, settings and tests; never localize it. */
    val id: String

    /** Name shown in menus and notifications. */
    val displayName: String

    /** True when [openCapture] is backed by a replay UI. */
    val supportsOpenCapture: Boolean get() = true

    /** Tool detection plus a reason that can be shown verbatim when the tool is missing. */
    fun availability(project: Project): VulkanDebuggerAvailability

    fun isAvailable(project: Project): Boolean = availability(project).available

    /**
     * Launch [request] under the tool and return what happened. Synchronous: the caller runs it on
     * a background task. Providers that write a capture fill [VulkanDebuggerOutcome.captures].
     */
    fun launch(project: Project, request: VulkanDebugLaunchRequest): VulkanDebuggerOutcome

    /** Open an existing capture file in the tool's GUI. */
    fun openCapture(project: Project, capture: File): VulkanDebuggerOutcome

    companion object {
        @JvmField
        val EP_NAME: ExtensionPointName<VulkanDebuggerProvider> =
            ExtensionPointName.create("com.jakubjirak.gpudev.ultimate.vulkanDebuggerProvider")
    }
}
