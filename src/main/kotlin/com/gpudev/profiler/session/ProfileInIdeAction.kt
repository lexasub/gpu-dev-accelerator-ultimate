/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.profiler.ui.NcuImportRequest
import com.gpudev.profiler.ui.ProfilerUiService
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.ui.console.GpuConsoleService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

/**
 * Runs Nsight Compute or Nsight Systems from the IDE and imports the report it produced.
 *
 * This is the session-oriented counterpart to the one-shot [com.gpudev.toolchain.actions.ProfileKernelAction]:
 * the profiler writes a real report under `<project>/.gpudev/profiler/`, the VFS is refreshed, and
 * the existing importer opens it in the GPU Profiler tool window. A failed or empty run keeps the
 * artifact on disk for inspection and never replaces the currently imported report.
 */
class ProfileInIdeAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Run Nsight Compute or Nsight Systems from the IDE and import the produced report"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        profile(project)
    }

    private fun profile(project: Project) {
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(
            GpuToolchain.activeProfile(project).flavor
        )
        if (flavorReason != null) {
            notify(project, "Profiling unavailable", flavorReason, NotificationType.WARNING)
            return
        }
        if (project.basePath == null) {
            notify(project, "Profiling unavailable", "Open a project directory first.", NotificationType.WARNING)
            return
        }
        val request = requestFromDialog(project) ?: return
        val runRequest = request.copy(
            outputDirectory = ProfilerSessionLayout.uniqueOutputDirectory(request.outputDirectory)
        )
        val toolPath = toolPath(project, runRequest.tool)
        if (toolPath == null) {
            notifyMissingTool(project, runRequest.tool)
            return
        }
        val invocation = ProfilerSessionCommand.invocation(toolPath, runRequest)
        val title = "Profiling ${File(runRequest.executable).name} with ${runRequest.tool.label}"
        GpuToolchain.inBackground(project, title, { _ ->
            execute(project, runRequest, invocation)
        }, { run -> finish(project, runRequest, invocation, run) })
    }

    /**
     * Directory creation, the tool run and report classification happen on the background task.
     * Only console output, notifications and the VFS lookup handed to the importer touch the EDT.
     */
    private fun execute(
        project: Project,
        request: ProfilerSessionRequest,
        invocation: ToolInvocation
    ): ProfilerSessionRun {
        val directoryError = ProfilerSessionOutcomes.ensureOutputDirectory(request.outputDirectory)
        val result = if (directoryError != null) {
            ToolResult(-1, "", directoryError, false)
        } else {
            GpuToolchain.execute(project, invocation, ACTION_ID)
        }
        val outcome = ProfilerSessionOutcomes.classify(request, result)
        val reportFile = (outcome as? ProfilerSessionOutcome.Importable)?.let {
            LocalFileSystem.getInstance().refreshAndFindFileByIoFile(it.report)
        }
        return ProfilerSessionRun(result, outcome, reportFile)
    }

    private fun requestFromDialog(project: Project): ProfilerSessionRequest? {
        val dialog = ProfilerSessionDialog(project)
        if (!dialog.showAndGet()) return null
        val request = dialog.currentRequest
        val error = request.validationErrors().firstOrNull()
        if (error != null) {
            notify(project, "Profiling request is incomplete", error, NotificationType.WARNING)
            return null
        }
        return request
    }

    private fun finish(
        project: Project,
        request: ProfilerSessionRequest,
        invocation: ToolInvocation,
        run: ProfilerSessionRun
    ) {
        printResult(project, request, invocation, run.result, run.outcome)
        when (val outcome = run.outcome) {
            is ProfilerSessionOutcome.Failed ->
                notify(project, "Profiling failed", outcome.message, NotificationType.ERROR)
            is ProfilerSessionOutcome.Importable -> {
                val reportFile = run.reportFile
                if (reportFile == null) {
                    notify(
                        project,
                        "Profiling finished but the report is not visible",
                        "${outcome.report.absolutePath} was written but the VFS could not open it.",
                        NotificationType.WARNING
                    )
                } else {
                    importReport(project, request, reportFile)
                }
            }
        }
    }

    private fun printResult(
        project: Project,
        request: ProfilerSessionRequest,
        invocation: ToolInvocation,
        result: ToolResult,
        outcome: ProfilerSessionOutcome
    ) {
        val commandText = result.executedCommand?.text
            ?: ProfilerSessionCommand.renderForDisplay(invocation.command)
        val body = buildString {
            appendLine("Command: $commandText")
            appendLine("Exit code: ${result.exitCode}" + if (result.timedOut) " (timed out)" else "")
            appendLine("Report: ${request.reportFile.absolutePath}")
            appendLine()
            appendLine("Output:")
            append(result.combined.trimEnd().ifBlank { "(no output)" })
        }
        GpuConsoleService.getInstance(project).print(
            "Profile from the IDE · ${request.tool.label}",
            body,
            error = outcome is ProfilerSessionOutcome.Failed
        )
    }

    private fun importReport(project: Project, request: ProfilerSessionRequest, report: VirtualFile) {
        val service = ProfilerUiService.getInstance(project)
        service.showMessage("Importing ${report.name}…")
        val onFailure: (String?) -> Unit = { message ->
            if (message != null) {
                service.showMessage(message)
                notify(project, "Report import failed", message, NotificationType.ERROR)
            }
        }
        when (request.tool) {
            ProfilerSessionTool.NCU -> service.importNcuAsync(
                NcuImportRequest(context = null, report = report, openDetails = true),
                onComplete = {},
                onFailure = onFailure
            )
            ProfilerSessionTool.NSYS -> service.importNsysAsync(
                report = report,
                onComplete = {},
                onFailure = onFailure
            )
        }
    }

    private fun toolPath(project: Project, tool: ProfilerSessionTool): String? = when (tool) {
        ProfilerSessionTool.NCU -> GpuToolchain.ncuForReports(project)
        ProfilerSessionTool.NSYS -> GpuToolchain.nsys(project)
    }

    private fun notifyMissingTool(project: Project, tool: ProfilerSessionTool) {
        val (name, packageHint) = when (tool) {
            ProfilerSessionTool.NCU -> "Nsight Compute (ncu)" to "it ships with the CUDA Toolkit"
            ProfilerSessionTool.NSYS -> "Nsight Systems (nsys)" to "it ships with the CUDA Toolkit"
        }
        notify(
            project,
            "$name not found",
            "Install $name — $packageHint — or set its path in Settings | Tools | GPU Dev Accelerator.",
            NotificationType.WARNING
        )
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content, type)
            .notify(project)
    }

    private companion object {
        const val ACTION_ID = "profile-in-ide"
    }
}

/** One finished background run: the raw tool result, the import decision and the VFS handle. */
internal data class ProfilerSessionRun(
    val result: ToolResult,
    val outcome: ProfilerSessionOutcome,
    val reportFile: VirtualFile?
)
