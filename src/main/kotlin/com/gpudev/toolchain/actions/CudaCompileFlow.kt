/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.gpu.analysis.PtxasResourceUsage
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.NvccOutputParser
import com.gpudev.toolchain.exec.PtxasUsageCapture
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.nvcc.NvccCommandBuilder
import com.gpudev.toolchain.nvcc.NvccCommandOptions
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.ui.console.GpuConsoleService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.io.File

internal object CudaCompileFlow {
    private val LOG = Logger.getInstance(CudaCompileFlow::class.java)

    fun compile(project: Project, filePath: String, displayName: String) {
        val profile = GpuToolchain.activeProfile(project)
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(profile.flavor)
        if (flavorReason != null) {
            CompileCudaAction.notifyNotApplicable(project, "CUDA compile unavailable", flavorReason)
            return
        }
        GpuConsoleService.getInstance(project)
            .print("Compiling $displayName with nvcc", "Starting… (see Progress for status)")
        GpuToolchain.inBackground(project, "Compiling $displayName with nvcc", { _ ->
            compileCuda(project, filePath, profile)
        }, { pair ->
            if (pair == null) {
                CompileCudaAction.notifyMissingNvcc(project)
                return@inBackground
            }
            val (command, result) = pair
            val console = GpuConsoleService.getInstance(project)
            console.print("nvcc: ${command.joinToString(" ")}", result.combined.ifBlank { "(no output)" }, !result.success)
            if (result.success) cachePtxasUsage(project, filePath, profile.gpuArch, result, console)
            val errors = NvccOutputParser.errorCount(result.combined)
            val warnings = NvccOutputParser.warningCount(result.combined)
            val group = NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            if (result.success) {
                group.createNotification(
                    "CUDA compilation succeeded",
                    if (warnings > 0) "$warnings warning(s) — see GPU Dev console" else displayName,
                    NotificationType.INFORMATION
                ).notify(project)
            } else {
                group.createNotification(
                    "CUDA compilation failed",
                    if (result.timedOut) "nvcc timed out" else "$errors error(s) — see GPU Dev console",
                    NotificationType.ERROR
                ).notify(project)
            }
        })
    }

    private fun cachePtxasUsage(
        project: Project,
        filePath: String,
        arch: String,
        result: ToolResult,
        console: GpuConsoleService
    ) {
        val usages = PtxasUsageCapture.record(project, filePath, arch, result)
        if (usages.isNotEmpty()) console.print("ptxas resource usage", PtxasResourceUsage.summary(usages))
    }

    private fun compileCuda(
        project: Project,
        filePath: String,
        profile: ToolchainProfile
    ): Pair<List<String>, ToolResult>? {
        val nvcc = GpuToolchain.nvcc(project)
        if (nvcc == null) {
            LOG.warn("nvcc not found (configured='${profile.nvccPath}', arch='${profile.gpuArch}')")
            return null
        }
        val localOutput = "$filePath.o"
        val includeRoot = project.basePath ?: File(filePath).parentFile.path
        val command = NvccCommandBuilder.compile(
            nvcc,
            filePath,
            localOutput,
            NvccCommandOptions.fromProfile(profile).copy(includeDirectories = listOf(includeRoot))
        )
        val invocation = ToolInvocation(
            command,
            File(filePath).parentFile,
            listOf(
                ToolArtifact(File(filePath), ToolArtifactKind.INPUT),
                ToolArtifact(File(localOutput), ToolArtifactKind.OUTPUT),
                ToolArtifact(File(includeRoot), ToolArtifactKind.PATH_REFERENCE)
            )
        )
        return command to GpuToolchain.execute(project, invocation, CompileCudaAction.ACTION_ID)
    }
}
