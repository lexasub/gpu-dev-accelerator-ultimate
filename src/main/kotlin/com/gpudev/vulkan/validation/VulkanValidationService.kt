/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.vulkan.run.ExternalCommand
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo

/** One validation-enabled run requested by the user. */
internal data class ValidationRunRequest(
    val command: ExternalCommand,
    val loaderDebug: Boolean = false
)

/**
 * Outcome of one validation run.
 *
 * [result] is `null` when the run was not started because the layer is missing; [status] still
 * carries where detection looked so the action can give an actionable message.
 */
internal data class ValidationRunOutcome(
    val profileName: String,
    val status: VulkanValidationLayers.Status,
    val command: List<String>,
    val environment: List<String>,
    val result: ToolResult?,
    val report: ValidationReport?
) {
    val layerMissing: Boolean
        get() = status.state == VulkanValidationLayers.State.MISSING ||
            result?.let { VulkanValidationParser.layerMissing(it.combined) } == true

    val success: Boolean get() = result?.success == true
}

/**
 * Runs a user command with `VK_LAYER_KHRONOS_validation` enabled through the active toolchain
 * profile.
 *
 * Layer detection is a filesystem check locally and one `sh` probe remotely, so a missing layer is
 * reported before a program is launched. A probe failure degrades to [VulkanValidationLayers.State.UNKNOWN]
 * and the run proceeds: the loader's own message is more useful than a false "missing" verdict.
 */
internal object VulkanValidationService {

    const val ACTION_ID = "run-with-validation"
    const val PROBE_TIMEOUT_MS = 15_000

    fun run(project: Project, request: ValidationRunRequest): ValidationRunOutcome {
        val profile = GpuToolchain.activeProfile(project)
        val status = detect(project, profile)
        if (!status.usable) {
            return ValidationRunOutcome(profile.name, status, request.command.argv, emptyList(), null, null)
        }
        val environment = VulkanValidationLayers.environment(
            status = status,
            loaderDebug = request.loaderDebug,
            extraLayerPath = profile.vulkanValidationLayerPath,
            reportFlags = profile.vulkanValidationReportFlags,
            messageIdFilter = profile.vulkanValidationMessageIdFilter
        )
        val invocation = ToolInvocation(
            command = request.command.argv,
            workDir = request.command.workDirFile,
            environment = environment
        )
        val result = GpuToolchain.execute(project, invocation, ACTION_ID)
        return ValidationRunOutcome(
            profileName = profile.name,
            status = status,
            command = request.command.argv,
            environment = environment,
            result = result,
            report = VulkanValidationParser.parse(result.combined)
        )
    }

    private fun detect(project: Project, profile: ToolchainProfile): VulkanValidationLayers.Status {
        val local = !GpuToolchain.isRemote(project)
        val windows = local && SystemInfo.isWindows
        val processEnvironment = if (local) System.getenv() else emptyMap()
        val explicitDirs = VulkanValidationLayers.pathEntries(profile.vulkanValidationLayerPath, windows)
        val configured = VulkanValidationLayers.configuredDirectories(profile.environment, windows)
        val loaderDirectories = (
            VulkanValidationLayers.defaultLoaderDirectories(windows, processEnvironment) + configured + explicitDirs
            ).distinct()
        val sdkRoot = profile.vulkanSdk.ifBlank {
            if (local) processEnvironment[VULKAN_SDK_ENV].orEmpty() else ""
        }
        val sdkDirectories = VulkanValidationLayers.sdkDirectories(sdkRoot, windows)
        if (local) {
            val status = VulkanValidationLayers.status(loaderDirectories, sdkDirectories) {
                VulkanValidationLayers.manifestExists(it)
            }
            // Windows registers layers in the registry, which a manifest-directory scan cannot see.
            return if (windows && status.state == VulkanValidationLayers.State.MISSING) {
                VulkanValidationLayers.unknown(loaderDirectories, sdkDirectories)
            } else {
                status
            }
        }
        return remoteStatus(project, loaderDirectories, sdkDirectories)
    }

    private fun remoteStatus(
        project: Project,
        loaderDirectories: List<String>,
        sdkDirectories: List<String>
    ): VulkanValidationLayers.Status {
        val script = VulkanValidationLayers.probeScript(loaderDirectories, sdkDirectories)
        val probe = runCatching {
            GpuToolchain.execute(
                project,
                ToolInvocation(listOf("sh", "-c", script)),
                timeoutMsOverride = PROBE_TIMEOUT_MS
            )
        }.getOrNull() ?: return VulkanValidationLayers.unknown(loaderDirectories, sdkDirectories)
        val probeFailure = !probe.success && probe.stdout.isBlank() && probe.exitCode != 1
        if (probe.timedOut || probeFailure) {
            return VulkanValidationLayers.unknown(loaderDirectories, sdkDirectories)
        }
        return VulkanValidationLayers.statusFromProbe(probe.stdout, loaderDirectories, sdkDirectories)
    }

    private const val VULKAN_SDK_ENV = "VULKAN_SDK"
}
