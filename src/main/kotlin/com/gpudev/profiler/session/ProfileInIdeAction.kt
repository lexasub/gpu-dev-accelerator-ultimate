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

    /** Entry point shared by the Tools action and the Profiler tool-window button. */
    internal fun profile(project: Project) {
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
        val target = runRequest.attachPid?.let { "PID $it" } ?: File(runRequest.executable).name
        val title = "Profiling $target with ${runRequest.tool.label}"
        GpuToolchain.inBackground(project, title, { _ ->
            execute(project, runRequest, invocation, toolPath, title)
        }, { run -> finish(project, runRequest, invocation, run) })
    }

    /**
     * Directory creation, the tool run and report classification happen on the background task.
     * Only console output, notifications and the VFS lookup handed to the importer touch the EDT.
     *
     * Local runs stream into a Run tab; remote runs keep the captured adapter because staging and
     * path mapping must stay in one place. Attach mode asks the installed CLI first: the switch is
     * not portable across Nsight releases and an unsupported shape must fail before a run starts.
     */
    private fun execute(
        project: Project,
        request: ProfilerSessionRequest,
        invocation: ToolInvocation,
        toolPath: String,
        title: String
    ): ProfilerSessionRun {
        val attachError = attachError(project, request, toolPath)
        if (attachError != null) return failedRun(attachError)

        val directoryError = ProfilerSessionOutcomes.ensureOutputDirectory(request.outputDirectory)
        if (directoryError != null) return failedRun(directoryError)

        val remote = GpuToolchain.isRemote(project)
        val completed = if (remote) {
            ProfilerLocalExecution(GpuToolchain.execute(project, invocation, ACTION_ID), canceled = false)
        } else {
            GpuToolchain.recordProfileUsage(project, ACTION_ID)
            ProfilerSessionLocalRun(project, invocation, title, ACTION_ID).execute()
        }
        val outcome = ProfilerSessionOutcomes.classify(request, completed.result, completed.canceled)
        val reportFile = (outcome as? ProfilerSessionOutcome.Importable)?.let {
            LocalFileSystem.getInstance().refreshAndFindFileByIoFile(it.report)
        }
        return ProfilerSessionRun(completed.result, outcome, reportFile, streamed = !remote)
    }

    private fun attachError(
        project: Project,
        request: ProfilerSessionRequest,
        toolPath: String
    ): String? {
        val pid = request.attachPid ?: return null
        val help = GpuToolchain.run(project, ProfilerSessionAttach.helpCommand(toolPath, request.tool))
        if (!help.success) {
            val detail = help.combined.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
                ?: "exit code ${help.exitCode}"
            return "Could not verify whether ${request.tool.label} supports attaching to PID $pid: " +
                "$detail."
        }
        if (ProfilerSessionAttach.supports(request.tool, help.combined)) return null
        return ProfilerSessionAttach.unsupportedMessage(request.tool)
    }

    private fun failedRun(message: String): ProfilerSessionRun = ProfilerSessionRun(
        ToolResult(-1, "", message, false),
        ProfilerSessionOutcome.Failed(message),
        reportFile = null
    )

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
        printResult(project, request, invocation, run)
        when (val outcome = run.outcome) {
            is ProfilerSessionOutcome.Failed ->
                notify(project, "Profiling failed", outcome.message, NotificationType.ERROR)
            is ProfilerSessionOutcome.Canceled ->
                notify(project, "Profiling stopped", outcome.message, NotificationType.WARNING)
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
        run: ProfilerSessionRun
    ) {
        val result = run.result
        val commandText = result.executedCommand?.text
            ?: ProfilerSessionCommand.renderForDisplay(invocation.command)
        val body = buildString {
            appendLine("Command: $commandText")
            appendLine("Exit code: ${result.exitCode}" + if (result.timedOut) " (timed out)" else "")
            appendLine("Report: ${request.reportFile.absolutePath}")
            appendLine()
            if (run.streamed) {
                append("Output: streamed live in the Run tab while the profiler was running.")
            } else {
                appendLine("Output:")
                append(result.combined.trimEnd().ifBlank { "(no output)" })
            }
        }
        GpuConsoleService.getInstance(project).print(
            "Profile from the IDE · ${request.tool.label}",
            body,
            error = run.outcome is ProfilerSessionOutcome.Failed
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
    val reportFile: VirtualFile?,
    val streamed: Boolean = false
)
