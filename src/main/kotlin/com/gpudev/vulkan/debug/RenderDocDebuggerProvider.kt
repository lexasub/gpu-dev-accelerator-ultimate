/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.gpudev.vulkan.renderdoc.RenderDocCaptureOptions
import com.gpudev.vulkan.renderdoc.RenderDocCaptureOutcome
import com.gpudev.vulkan.renderdoc.RenderDocCaptureRequest
import com.gpudev.vulkan.renderdoc.RenderDocCaptureService
import com.gpudev.vulkan.renderdoc.RenderDocCommandBuilder
import com.gpudev.vulkan.renderdoc.RenderDocGui
import com.gpudev.vulkan.renderdoc.RenderDocMessages
import com.gpudev.hostkit.ui.ExternalCommand
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.project.Project
import java.io.File

/**
 * [VulkanDebuggerProvider] backed by RenderDoc.
 *
 * This is an adapter, not a second RenderDoc integration: launching delegates to
 * [RenderDocCaptureService] and every command line is built by [RenderDocCommandBuilder], so the
 * `GPUDev.RenderDocCapture` action and this provider cannot drift apart. The tool, GUI and runner
 * lookups are injectable, which keeps availability and command construction testable on a machine
 * without RenderDoc.
 */
class RenderDocDebuggerProvider internal constructor(
    private val renderDocTool: (Project) -> String?,
    private val renderDocGui: (Project) -> String?,
    private val captureRunner: (Project, RenderDocCaptureRequest) -> RenderDocCaptureOutcome
) : VulkanDebuggerProvider {

    /** No-arg constructor required by the extension point instantiation in plugin.xml. */
    constructor() : this(
        { GpuToolchain.renderdoc(it) },
        { RenderDocGui.resolve(GpuToolchain.renderdoc(it)) },
        RenderDocCaptureService::capture
    )

    override val id: String get() = ID

    override val displayName: String get() = DISPLAY_NAME

    override fun availability(project: Project): VulkanDebuggerAvailability {
        val profile = GpuToolchain.activeProfile(project)
        return availability(
            toolPath = renderDocTool(project),
            flavorReason = GpuActionPresentation.vulkanToolUnavailableReason(profile.flavor),
            profileName = profile.name
        )
    }

    /** Pure availability rule, separated from [Project] so it can be tested directly. */
    internal fun availability(
        toolPath: String?,
        flavorReason: String?,
        profileName: String
    ): VulkanDebuggerAvailability = when {
        flavorReason != null -> VulkanDebuggerAvailability.unavailable(flavorReason)
        toolPath.isNullOrBlank() -> VulkanDebuggerAvailability.unavailable(RenderDocMessages.missingTool(profileName))
        else -> VulkanDebuggerAvailability.ready()
    }

    override fun launch(project: Project, request: VulkanDebugLaunchRequest): VulkanDebuggerOutcome {
        if (request.executable.isBlank()) return failure("Choose the program to capture")
        val captureTemplate = template(project.basePath, request, RenderDocCommandBuilder.timestamp())
        val outcome = captureRunner(
            project,
            RenderDocCaptureRequest(
                command = ExternalCommand(request.executable, request.arguments, request.workingDirectory),
                captureFile = captureTemplate,
                waitForExit = request.waitForExit
            )
        )
        return toOutcome(outcome)
    }

    override fun openCapture(project: Project, capture: File): VulkanDebuggerOutcome {
        val gui = renderDocGui(project) ?: return failure(RenderDocMessages.missingGui())
        if (!capture.isFile) return failure("Capture file not found: ${capture.absolutePath}")
        val command = RenderDocCommandBuilder.openCapture(gui, capture.absolutePath)
        return runCatching { GeneralCommandLine(command).createProcess() }.fold(
            onSuccess = { VulkanDebuggerOutcome(ID, true, "Opened ${capture.name} in RenderDoc", command) },
            onFailure = {
                failure(
                    "Could not open the RenderDoc GUI: ${it.localizedMessage ?: it.javaClass.simpleName}",
                    command
                )
            }
        )
    }

    /** Maps the capture service result to the vendor-neutral outcome; pure and testable. */
    internal fun toOutcome(outcome: RenderDocCaptureOutcome): VulkanDebuggerOutcome {
        val result = outcome.result
        val failure = outcome.failure
        return when {
            failure != null -> failure(failure, outcome.command)
            result == null -> failure("renderdoccmd did not run; see the GPU Dev console.", outcome.command)
            !result.success -> failure(
                "renderdoccmd exited with ${result.exitCode}: " +
                    (result.combined.lineSequence().firstOrNull { it.isNotBlank() } ?: "no output"),
                outcome.command
            )
            outcome.captures.isEmpty() -> failure(RenderDocMessages.noCaptureFound(outcome.template), outcome.command)
            else -> VulkanDebuggerOutcome(
                providerId = ID,
                success = true,
                message = "Captured ${outcome.captures.size} file(s): " +
                    outcome.captures.joinToString(", ") { it.name },
                command = outcome.command,
                captures = outcome.captures
            )
        }
    }

    private fun failure(message: String, command: List<String> = emptyList()): VulkanDebuggerOutcome =
        VulkanDebuggerOutcome(ID, false, message, command)

    companion object {
        const val ID: String = "renderdoc"
        const val DISPLAY_NAME: String = "RenderDoc"

        /**
         * Capture template RenderDoc appends `_frame<N>.rdc` to. An explicit template is normalized
         * exactly like [RenderDocCaptureService] does, so passing it back through the service is
         * idempotent; a blank value falls back to the project build tree.
         */
        fun template(baseDirectory: String?, request: VulkanDebugLaunchRequest, timestamp: String): String =
            request.captureFile?.takeIf(String::isNotBlank)?.let(RenderDocCommandBuilder::normalizeTemplate)
                ?: RenderDocCommandBuilder.defaultTemplate(baseDirectory, request.executable, timestamp)

        /** `renderdoccmd capture` argv for [request]; delegates to the shared command builder. */
        fun captureCommand(
            tool: String,
            baseDirectory: String?,
            request: VulkanDebugLaunchRequest,
            timestamp: String
        ): List<String> = RenderDocCommandBuilder.capture(
            tool = tool,
            executable = request.executable,
            arguments = request.arguments,
            options = RenderDocCaptureOptions(
                workingDirectory = request.workingDirectory,
                captureFile = template(baseDirectory, request, timestamp),
                waitForExit = request.waitForExit
            )
        )
    }
}
