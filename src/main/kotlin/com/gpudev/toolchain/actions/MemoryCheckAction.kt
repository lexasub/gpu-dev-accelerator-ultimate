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
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.ui.FormBuilder
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.SanitizerCheck
import com.gpudev.toolchain.exec.SanitizerCommand
import com.gpudev.toolchain.exec.SanitizerOptions
import com.gpudev.toolchain.exec.SanitizerOutputParser
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.ui.console.GpuConsoleService
import java.io.File
import javax.swing.DefaultComboBoxModel
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel

/**
 * Runs compute-sanitizer (fallback: cuda-memcheck) against an executable picked by the user.
 *
 * The dialog chooses the check type — memcheck, racecheck, initcheck or synccheck — and optional
 * tool switches. The raw report and a structured summary (per-type counts, first occurrences with
 * `file:line` and function) are printed to the GPU console; the console's source filter turns the
 * absolute frames into clickable links.
 */
class MemoryCheckAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Run compute-sanitizer or cuda-memcheck on an executable"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            notifyNotApplicable(project, flavorReason)
            return
        }
        val dialog = MemoryCheckDialog(project)
        if (!dialog.showAndGet()) return
        val request = dialog.request

        GpuToolchain.inBackground(
            project,
            "Running compute-sanitizer ${request.check.displayName.lowercase()} on ${File(request.executable).name}",
            { _ -> runCheck(project, request) },
            { result ->
                if (result == null) {
                    notifyMissingSanitizer(project)
                    return@inBackground
                }
                val (command, toolResult) = result
                val summary = SanitizerOutputParser.parse(toolResult.combined)
                report(project, command, toolResult, summary, request)
            }
        )
    }

    /** Resolves the sanitizer and runs it; `null` means the tool is not installed. */
    private fun runCheck(project: Project, request: Request): Pair<List<String>, ToolResult>? {
        val sanitizer = GpuToolchain.sanitizer(project) ?: return null
        val command = SanitizerCommand.build(
            tool = sanitizer,
            executable = request.executable,
            options = SanitizerOptions(
                check = request.check,
                programArguments = request.programArguments,
                targetProcessesAll = request.targetProcessesAll,
                printLimit = request.printLimit
            )
        )
        val executable = File(request.executable)
        val invocation = ToolInvocation(
            command,
            workDir = executable.parentFile,
            artifacts = listOf(ToolArtifact(executable, ToolArtifactKind.INPUT))
        )
        return command to GpuToolchain.execute(project, invocation, ACTION_ID)
    }

    private fun report(
        project: Project,
        command: List<String>,
        result: ToolResult,
        summary: SanitizerOutputParser.Summary,
        request: Request
    ) {
        val executed = command.firstOrNull()?.let { File(it).name } ?: "compute-sanitizer"
        val body = buildString {
            append(result.combined.ifBlank { "(no output)" })
            append("\n\n")
            append(SanitizerOutputParser.consoleReport(summary, request.check))
        }
        GpuConsoleService.getInstance(project).print(
            "$executed · ${request.check.displayName}: ${request.executable}",
            body,
            !result.success
        )

        val group = NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
        val checkName = request.check.displayName
        when {
            summary.errorCount == 0 -> group.createNotification(
                "$checkName check passed",
                "No errors detected in ${File(request.executable).name}",
                NotificationType.INFORMATION
            ).notify(project)

            summary.errorCount > 0 -> group.createNotification(
                "$checkName found ${summary.headline}",
                summary.occurrences.take(3)
                    .joinToString("\n") { occurrence -> occurrenceLine(occurrence) }
                    .ifBlank { "See the GPU Dev console for the full report" },
                NotificationType.ERROR
            ).notify(project)

            else -> group.createNotification(
                "$checkName finished without a summary",
                summary.headline + " — see the GPU Dev console",
                NotificationType.WARNING
            ).notify(project)
        }
    }

    private fun occurrenceLine(occurrence: SanitizerOutputParser.Occurrence): String = buildString {
        append(occurrence.message)
        occurrence.location?.let { append(" — ").append(it) }
        occurrence.function?.let { append(" (").append(it).append(')') }
    }

    private fun notifyMissingSanitizer(project: Project) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(
                "compute-sanitizer not found",
                "Install the CUDA Toolkit (compute-sanitizer, or the legacy cuda-memcheck) or set its path " +
                    "in Settings | Tools | GPU Dev Accelerator.",
                NotificationType.WARNING
            ).notify(project)
    }

    private fun notifyNotApplicable(project: Project, reason: String) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification("Memory check unavailable", reason, NotificationType.WARNING)
            .notify(project)
    }

    private data class Request(
        val executable: String,
        val programArguments: List<String>,
        val check: SanitizerCheck,
        val targetProcessesAll: Boolean,
        val printLimit: Int?
    )

    private class MemoryCheckDialog(project: Project) : DialogWrapper(project) {

        private val executableField = TextFieldWithBrowseButton()
        private val programArgumentsField = JBTextField()
        private val checkCombo = JComboBox(DefaultComboBoxModel(SanitizerCheck.values()))
        private val targetProcessesBox = JCheckBox("Check child processes too (--target-processes all)")
        private val printLimitField = JBTextField()
        private val checkDescription = JBLabel()

        init {
            title = "Compute-sanitizer Check"
            executableField.addBrowseFolderListener(
                "Select Executable to Check", null, project,
                FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
                    .withTitle("Select Executable to Check")
            )
            programArgumentsField.emptyText.text = "Program arguments passed after the executable"
            checkCombo.selectedIndex = SanitizerCheck.MEMCHECK.ordinal
            checkCombo.addActionListener { updateCheckDescription() }
            printLimitField.emptyText.text = "Tool default (100)"
            targetProcessesBox.toolTipText =
                "Track the executable and every process it launches; leave off to check only the executable."
            updateCheckDescription()
            init()
        }

        val request: Request
            get() = Request(
                executable = executableField.text.trim(),
                programArguments = if (programArgumentsField.text.isBlank()) {
                    emptyList()
                } else {
                    ParametersListUtil.parse(programArgumentsField.text).filter(String::isNotBlank)
                },
                check = checkCombo.selectedItem as? SanitizerCheck ?: SanitizerCheck.MEMCHECK,
                targetProcessesAll = targetProcessesBox.isSelected,
                printLimit = printLimitField.text.trim().toIntOrNull()?.takeIf { it > 0 }
            )

        private fun updateCheckDescription() {
            val check = checkCombo.selectedItem as? SanitizerCheck ?: return
            checkDescription.text = "<html><b>${check.displayName}</b> checks: ${check.description.lowercase()}.<br>" +
                "Runs <code>--tool ${check.toolFlag}</code>. compute-sanitizer 11+ and cuda-memcheck 8.0–10.2 " +
                "accept all four tools; older cuda-memcheck builds only run memcheck.</html>"
        }

        override fun doValidate(): ValidationInfo? {
            val executable = executableField.text.trim()
            if (executable.isEmpty()) return ValidationInfo("Choose the executable to check", executableField)
            if (!File(executable).isFile) return ValidationInfo("Executable not found: $executable", executableField)
            val limit = printLimitField.text.trim()
            if (limit.isNotEmpty() && (limit.toIntOrNull()?.takeIf { it > 0 } == null)) {
                return ValidationInfo("Print limit must be a positive number (or empty for the tool default)", printLimitField)
            }
            return null
        }

        override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Executable:", executableField)
            .addLabeledComponent("Program arguments:", programArgumentsField)
            .addLabeledComponent("Check type:", checkCombo)
            .addComponent(checkDescription)
            .addVerticalGap(6)
            .addComponent(targetProcessesBox)
            .addLabeledComponent("Print limit:", printLimitField)
            .addComponent(
                JLabel(
                    "<html>Reports are written to the GPU Dev console; frames are clickable when the<br>" +
                        "executable was built with <code>-lineinfo</code> or <code>-G</code>.</html>"
                )
            )
            .panel
    }

    private companion object {
        const val ACTION_ID = "memory-check"
    }
}
