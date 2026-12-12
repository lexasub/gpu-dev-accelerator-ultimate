/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.gpudev.gpu.analysis.PtxasResourceUsage
import com.gpudev.languages.cuda.CudaFileType
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.nvcc.NvccCommandBuilder
import com.gpudev.toolchain.nvcc.NvccCommandOptions
import com.gpudev.toolchain.exec.NvccOutputParser
import com.gpudev.toolchain.exec.PtxasUsageCapture
import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import java.io.File

class CompileCudaAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val isCudaFile = file?.fileType == CudaFileType.INSTANCE
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = isCudaFile && flavorReason == null
        e.presentation.description = when {
            !isCudaFile -> "Compile the current CUDA file with nvcc"
            flavorReason != null -> flavorReason
            else -> "Compile the current CUDA file with nvcc"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        if (file.fileType != CudaFileType.INSTANCE) return
        FileDocumentManager.getInstance().saveAllDocuments()

        val profile = GpuToolchain.activeProfile(project)
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(profile.flavor)
        if (flavorReason != null) {
            notifyNotApplicable(project, "CUDA compile unavailable", flavorReason)
            return
        }
        val filePath = file.path
        GpuConsoleService.getInstance(project)
            .print("Compiling ${file.name} with nvcc", "Starting… (see Progress for status)")
        GpuToolchain.inBackground(project, "Compiling ${file.name} with nvcc", { _ ->
            compileCuda(project, filePath, profile)
        }, { pair ->
            if (pair == null) {
                notifyMissingNvcc(project)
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
                    if (warnings > 0) "$warnings warning(s) — see GPU Dev console" else file.name,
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

    /**
     * Caches the per-kernel `ptxas` report the compile just produced and echoes it to the console.
     * The report belongs to the `-arch` of the profile that produced it, so the arch is stored
     * with it; a later profile switch cannot reuse these numbers. The inlay and inspections read
     * this cache, so one compile upgrades every open hint for the file until its next edit.
     */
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
        return command to GpuToolchain.execute(project, invocation, ACTION_ID)
    }

    companion object {
        private val LOG = Logger.getInstance(CompileCudaAction::class.java)
        const val ACTION_ID = "compile-cuda"

        fun notifyMissingNvcc(project: Project) {
            NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
                .createNotification(
                    "nvcc not found",
                    "Install the CUDA Toolkit and add nvcc to PATH, or set its path in Settings | Tools | GPU Dev Accelerator.",
                    NotificationType.WARNING
                ).notify(project)
        }

        fun notifyNotApplicable(project: Project, title: String, message: String) {
            NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
                .createNotification(title, message, NotificationType.WARNING)
                .notify(project)
        }
    }
}
