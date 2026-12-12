/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.renderdoc

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.HostShell
import com.gpudev.toolchain.exec.ShellCommandLine
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.vulkan.run.ConsoleOutput
import com.gpudev.vulkan.run.ExternalCommandForm
import com.gpudev.vulkan.run.ExternalCommandMemory
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.ide.actions.RevealFileAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.datatransfer.StringSelection
import java.io.File
import javax.swing.JComponent

/**
 * Launches a program under `renderdoccmd capture` and offers the produced `.rdc` for opening.
 *
 * This is deliberately a launcher, not a capture browser: it runs the configured tool, resolves
 * the file RenderDoc just wrote, and hands the path to the local GUI, the file manager, or the
 * clipboard. Profiling and replay UIs would need their own modules and are out of scope.
 */
class RenderDocCaptureAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let {
            com.gpudev.toolchain.actions.GpuActionPresentation.vulkanToolUnavailableReason(
                GpuToolchain.activeProfile(it).flavor
            )
        }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Launch a program under renderdoccmd capture and open the produced .rdc"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val flavorReason = com.gpudev.toolchain.actions.GpuActionPresentation.vulkanToolUnavailableReason(
            GpuToolchain.activeProfile(project).flavor
        )
        if (flavorReason != null) {
            notify(project, "RenderDoc capture unavailable", flavorReason, NotificationType.WARNING)
            return
        }
        val dialog = RenderDocCaptureDialog(project)
        if (!dialog.showAndGet()) return
        val request = dialog.request
        GpuConsoleService.getInstance(project).print(
            "RenderDoc capture",
            "Launching ${request.command.argv.joinToString(" ")}\n" +
                "Capture template: ${request.captureFile ?: "(default)"}"
        )
        GpuToolchain.inBackground(
            project,
            "Capturing ${File(request.command.executable).name} with RenderDoc",
            { indicator -> runAndStopOnCancel(project, request, indicator) },
            { outcome -> if (outcome == null) reportCancelled(project) else report(project, request, outcome) }
        )
    }

    private fun runAndStopOnCancel(
        project: Project,
        request: RenderDocCaptureRequest,
        indicator: ProgressIndicator
    ): RenderDocCaptureOutcome? {
        val outcome = RenderDocCaptureService.capture(project, request)
        return if (indicator.isCanceled) null else outcome
    }

    private fun reportCancelled(project: Project) {
        GpuConsoleService.getInstance(project).print(
            "RenderDoc capture cancelled",
            "The background task was cancelled; a process that already started may still finish.",
            error = true
        )
    }

    private fun report(project: Project, request: RenderDocCaptureRequest, outcome: RenderDocCaptureOutcome) {
        val console = GpuConsoleService.getInstance(project)
        val result = outcome.result
        val body = buildString {
            outcome.failure?.let { appendLine(it).appendLine() }
            if (result != null) {
                appendLine("Capture template: ${outcome.template}")
                appendLine("Exit code: ${result.exitCode}" + if (result.timedOut) " (timed out)" else "")
                appendLine("Captures:")
                if (outcome.captures.isEmpty()) appendLine("  (no new .rdc found)") else {
                    outcome.captures.forEach { append("  ").appendLine(it.absolutePath) }
                }
                appendLine()
                appendLine("Output:")
                append(ConsoleOutput.truncate(result.combined.ifBlank { "(no output)" }))
            }
        }
        console.print(
            "RenderDoc capture: ${File(request.command.executable).name}",
            body,
            error = outcome.failure != null || result?.success == false ||
                (result != null && outcome.captures.isEmpty())
        )
        notifyUser(project, request, outcome)
    }

    private fun notifyUser(project: Project, request: RenderDocCaptureRequest, outcome: RenderDocCaptureOutcome) {
        val result = outcome.result
        when {
            outcome.failure != null -> notify(project, "RenderDoc capture unavailable", outcome.failure, NotificationType.WARNING)
            result == null -> notify(project, "RenderDoc capture did not start", "See the GPU Dev console.", NotificationType.WARNING)
            result.timedOut -> notify(
                project,
                "RenderDoc capture timed out",
                "The program did not finish within the profile timeout. Increase it in Settings | Tools | GPU Dev Accelerator.",
                NotificationType.WARNING
            )
            !result.success -> notify(
                project,
                "RenderDoc capture failed",
                ConsoleOutput.firstLine(result.combined).ifBlank { "renderdoccmd exited with ${result.exitCode}" },
                NotificationType.ERROR
            )
            outcome.captures.isEmpty() -> notify(
                project,
                "RenderDoc capture produced no .rdc",
                RenderDocMessages.noCaptureFound(outcome.template),
                NotificationType.WARNING
            )
            else -> offerCapture(project, request, outcome)
        }
    }

    private fun offerCapture(project: Project, request: RenderDocCaptureRequest, outcome: RenderDocCaptureOutcome) {
        val capture = outcome.captures.first()
        val gui = RenderDocGui.resolve(outcome.tool)
        val content = if (gui == null) {
            "${capture.absolutePath}\n${RenderDocMessages.missingGui()}"
        } else {
            capture.absolutePath
        }
        val notification = NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(
                "RenderDoc capture complete",
                content,
                NotificationType.INFORMATION
            )
        if (capture.exists()) {
            gui?.let { executable ->
                notification.addAction(
                    NotificationAction.createSimpleExpiring("Open in RenderDoc") {
                        openInRenderDoc(project, executable, capture)
                    }
                )
            }
            notification.addAction(
                NotificationAction.createSimpleExpiring("Reveal in File Manager") { reveal(capture) }
            )
        }
        notification.addAction(
            NotificationAction.createSimpleExpiring("Copy Command") {
                copy(commandText(request, outcome))
            }
        )
        notification.notify(project)
    }

    private fun openInRenderDoc(project: Project, gui: String, capture: File) {
        try {
            GeneralCommandLine(gui, capture.absolutePath).createProcess()
        } catch (e: Exception) {
            notify(
                project,
                "Could not open the RenderDoc GUI",
                e.message ?: "Failed to start $gui",
                NotificationType.WARNING
            )
        }
    }

    private fun reveal(capture: File) {
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(capture)
        RevealFileAction.openFile(capture)
    }

    private fun copy(text: String) {
        CopyPasteManager.getInstance().setContents(StringSelection(text + "\n"))
    }

    /** The exact line that ran when the transport knows it; otherwise a faithful local rendering. */
    private fun commandText(request: RenderDocCaptureRequest, outcome: RenderDocCaptureOutcome): String =
        outcome.result?.executedCommand?.text
            ?: ShellCommandLine.line(outcome.command, request.command.workingDirectory, HostShell.current)

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content.ifBlank { title }, type)
            .notify(project)
    }

    private class RenderDocCaptureDialog(project: Project) : DialogWrapper(project) {

        private val form = ExternalCommandForm(
            project = project,
            memory = ExternalCommandMemory(project, MEMORY_PREFIX),
            defaultWorkingDirectory = project.basePath.orEmpty(),
            checkLocalFiles = !GpuToolchain.isRemote(project)
        )
        private val captureFileField = JBTextField(
            RenderDocCommandBuilder.defaultTemplate(
                project.basePath,
                executable = "",
                timestamp = RenderDocCommandBuilder.timestamp()
            )
        )
        private val waitForExitBox = JBCheckBox("Wait for the program to exit (-w)", true)
        private val apiValidationBox = JBCheckBox("Record API validation messages (--opt-api-validation)")

        init {
            title = "Capture with RenderDoc"
            captureFileField.toolTipText =
                "RenderDoc appends _frame<N>.rdc to this template; the produced file is detected automatically"
            waitForExitBox.toolTipText =
                "Without -w renderdoccmd returns immediately and the .rdc may still be written later"
            init()
        }

        val request: RenderDocCaptureRequest
            get() = RenderDocCaptureRequest(
                command = form.read(),
                captureFile = captureFileField.text.trim().takeIf(String::isNotEmpty),
                waitForExit = waitForExitBox.isSelected,
                apiValidation = apiValidationBox.isSelected
            )

        override fun doValidate(): ValidationInfo? = form.validate()
            ?: if (captureFileField.text.isBlank()) {
                ValidationInfo("Choose a capture file template", captureFileField)
            } else {
                null
            }

        override fun doOKAction() {
            form.save()
            super.doOKAction()
        }

        override fun createCenterPanel(): JComponent = form.addFields(FormBuilder.createFormBuilder())
            .addLabeledComponent("Capture file (template):", captureFileField)
            .addVerticalGap(8)
            .addComponent(waitForExitBox)
            .addComponent(apiValidationBox)
            .addComponent(
                JBLabel(
                    "<html>Runs <code>renderdoccmd capture -w -c &lt;template&gt; -d &lt;workdir&gt; …</code>.<br>" +
                        "The resulting <code>.rdc</code> can be opened in RenderDoc, revealed, or copied as a command.<br>" +
                        "Supported for local and plugin SSH shared-filesystem profiles.</html>"
                )
            )
            .panel

        private companion object {
            const val MEMORY_PREFIX = "gpudev.renderdoc"
        }
    }
}
