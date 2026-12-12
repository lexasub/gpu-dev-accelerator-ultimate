/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.vulkan.run.ExternalCommandForm
import com.gpudev.vulkan.run.ExternalCommandMemory
import com.gpudev.vulkan.validation.VulkanValidationLayers.LAYER_NAME
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.FormBuilder
import java.io.File
import javax.swing.JComponent

/**
 * Runs a user-chosen program with `VK_LAYER_KHRONOS_validation` enabled and reports the parsed
 * Khronos messages in the GPU Dev console.
 *
 * The console is the same output sink every other GPU tool uses, so the profile banner, the exact
 * command line and the clickable `file:line` filter work without extra wiring. The command itself
 * is intentionally a small dialog rather than a run configuration: the feature is about launching
 * one already-built Vulkan program, not about modelling build systems.
 */
class RunWithValidationAction : AnAction() {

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
            ?: "Launch a program with VK_LAYER_KHRONOS_validation and summarize validation messages"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val flavorReason = com.gpudev.toolchain.actions.GpuActionPresentation.vulkanToolUnavailableReason(
            GpuToolchain.activeProfile(project).flavor
        )
        if (flavorReason != null) {
            notify(project, "Vulkan validation unavailable", flavorReason, NotificationType.WARNING)
            return
        }
        val dialog = RunWithValidationDialog(project)
        if (!dialog.showAndGet()) return
        val request = dialog.request
        GpuConsoleService.getInstance(project).print(
            "Running with Vulkan validation",
            "${request.command.argv.joinToString(" ")}\n" +
                "Layer: $LAYER_NAME\n" +
                "The program starts only after the layer check finishes."
        )
        GpuToolchain.inBackground(
            project,
            "Running ${File(request.command.executable).name} with Vulkan validation",
            { indicator -> runAndStopOnCancel(project, request, indicator) },
            { outcome -> if (outcome == null) reportCancelled(project) else report(project, request, outcome) }
        )
    }

    private fun runAndStopOnCancel(
        project: Project,
        request: ValidationRunRequest,
        indicator: ProgressIndicator
    ): ValidationRunOutcome? {
        val outcome = VulkanValidationService.run(project, request)
        return if (indicator.isCanceled) null else outcome
    }

    private fun reportCancelled(project: Project) {
        GpuConsoleService.getInstance(project).print(
            "Vulkan validation cancelled",
            "The background task was cancelled; a process that already started may still finish.",
            error = true
        )
    }

    private fun report(project: Project, request: ValidationRunRequest, outcome: ValidationRunOutcome) {
        val console = GpuConsoleService.getInstance(project)
        val report = outcome.report
        val result = outcome.result
        val body = buildString {
            if (outcome.layerMissing) {
                appendLine(VulkanValidationLayers.missingMessage(outcome.profileName, outcome.status.searched))
                appendLine()
            }
            if (result != null && outcome.environment.isNotEmpty()) {
                appendLine("Environment: ${outcome.environment.joinToString(" ")}")
                appendLine()
            }
            append(report?.consoleBody() ?: "(the program was not started)")
        }
        console.print(
            "Vulkan validation: ${File(request.command.executable).name}",
            body,
            error = outcome.layerMissing || result?.success == false || (report?.errorCount ?: 0) > 0
        )
        notifyUser(project, outcome, report)
    }

    private fun notifyUser(project: Project, outcome: ValidationRunOutcome, report: ValidationReport?) {
        val result = outcome.result
        when {
            outcome.layerMissing -> notify(
                project,
                "Vulkan validation layer not available",
                "See the GPU Dev console for the install command and the directories that were searched.",
                NotificationType.WARNING
            )
            result == null -> notify(
                project,
                "Vulkan validation did not start",
                "The program was not launched. See the GPU Dev console.",
                NotificationType.WARNING
            )
            result.timedOut -> notify(
                project,
                "Vulkan validation run timed out",
                "The program did not finish within the profile timeout; increase it in Settings | Tools | " +
                    "GPU Dev Accelerator if the run is legitimate.",
                NotificationType.WARNING
            )
            (report?.errorCount ?: 0) > 0 -> notify(
                project,
                "Vulkan validation found ${report?.errorCount} error(s)",
                report?.headline().orEmpty(),
                NotificationType.ERROR
            )
            (report?.warningCount ?: 0) > 0 -> notify(
                project,
                "Vulkan validation warnings",
                report?.headline().orEmpty(),
                NotificationType.WARNING
            )
            else -> notify(
                project,
                "Vulkan validation finished",
                report?.headline() ?: "No Khronos validation messages",
                NotificationType.INFORMATION
            )
        }
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content.ifBlank { title }, type)
            .notify(project)
    }

    private class RunWithValidationDialog(project: Project) : DialogWrapper(project) {

        private val form = ExternalCommandForm(
            project = project,
            memory = ExternalCommandMemory(project, MEMORY_PREFIX),
            defaultWorkingDirectory = project.basePath.orEmpty(),
            checkLocalFiles = !GpuToolchain.isRemote(project)
        )
        private val loaderDebugBox = JBCheckBox(
            "Loader diagnostics ($VulkanValidationLayers.LOADER_DEBUG_ENV=" +
                "${VulkanValidationLayers.LOADER_DEBUG_VALUE})"
        )

        init {
            title = "Run with Vulkan Validation"
            loaderDebugBox.toolTipText =
                "Prints the Vulkan loader's own warnings. Leave off unless the layer itself is suspect."
            init()
        }

        val request: ValidationRunRequest
            get() = ValidationRunRequest(form.read(), loaderDebugBox.isSelected)

        override fun doValidate(): ValidationInfo? = form.validate()

        override fun doOKAction() {
            form.save()
            super.doOKAction()
        }

        override fun createCenterPanel(): JComponent = form.addFields(FormBuilder.createFormBuilder())
            .addVerticalGap(8)
            .addComponent(loaderDebugBox)
            .addComponent(
                JBLabel(
                    "<html>Launches the program with <code>VK_INSTANCE_LAYERS=$LAYER_NAME</code>.<br>" +
                        "Validation messages are summarised in the GPU Dev console; <code>file:line</code><br>" +
                        "locations become clickable when the program was built with debug information.</html>"
                )
            )
            .panel

        private companion object {
            const val MEMORY_PREFIX = "gpudev.validation"
        }
    }
}
