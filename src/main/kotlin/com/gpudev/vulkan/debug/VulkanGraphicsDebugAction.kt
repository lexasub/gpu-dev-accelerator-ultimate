/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.hostkit.ui.ExternalCommandForm
import com.gpudev.hostkit.ui.ExternalCommandMemory
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import javax.swing.JComponent

/**
 * Captures a Vulkan frame with whichever graphics debugger is installed.
 *
 * The action is vendor-neutral: it asks [VulkanDebuggerRegistry] which providers are available and
 * delegates to one of them. With nothing installed it reports the per-provider reasons (and how to
 * install RenderDoc) instead of failing, so it is safe on a CUDA-only or tool-less machine.
 */
class VulkanGraphicsDebugAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let { VulkanDebuggerUi.flavorUnavailableReason(it) }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Capture a Vulkan frame with an installed graphics debugger (RenderDoc)"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        // Tool detection may probe a remote profile, so it never runs on the EDT (and never in update).
        GpuToolchain.inBackground(
            project,
            "Checking Vulkan graphics debuggers",
            { VulkanDebuggerRegistry.evaluate(project) },
            { statuses -> startCapture(project, statuses) }
        )
    }

    private fun startCapture(project: Project, statuses: List<VulkanDebuggerStatus>) {
        val available = VulkanDebuggerRegistry.available(statuses)
        if (available.isEmpty()) {
            VulkanDebuggerUi.notify(
                project,
                "Vulkan graphics debugger unavailable",
                VulkanDebuggerRegistry.degradationMessage(statuses),
                NotificationType.WARNING
            )
            return
        }
        val provider = VulkanDebuggerUi.choose(project, available)?.provider ?: return
        val dialog = VulkanGraphicsDebugDialog(project, provider)
        if (!dialog.showAndGet()) return
        val request = dialog.request
        GpuConsoleService.getInstance(project).print(
            "Vulkan capture (${provider.displayName})",
            "Launching ${request.programArgv.joinToString(" ")}"
        )
        GpuToolchain.inBackground(
            project,
            "Capturing a Vulkan frame with ${provider.displayName}",
            { provider.launch(project, request) },
            { outcome -> report(project, provider, outcome) }
        )
    }

    private fun report(project: Project, provider: VulkanDebuggerProvider, outcome: VulkanDebuggerOutcome) {
        GpuConsoleService.getInstance(project).print(
            "Vulkan capture (${provider.displayName})",
            outcome.message,
            error = !outcome.success
        )
        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup(VulkanDebuggerUi.NOTIFICATION_GROUP)
            .createNotification(
                if (outcome.success) "Vulkan capture complete" else "Vulkan capture failed",
                outcome.message,
                if (outcome.success) NotificationType.INFORMATION else NotificationType.WARNING
            )
        val capture = outcome.captures.firstOrNull()
        if (outcome.success && capture != null && provider.supportsOpenCapture) {
            notification.addAction(
                NotificationAction.createSimpleExpiring("Open in ${provider.displayName}") {
                    val opened = provider.openCapture(project, capture)
                    if (!opened.success) {
                        VulkanDebuggerUi.notify(
                            project,
                            "Could not open the capture",
                            opened.message,
                            NotificationType.WARNING
                        )
                    }
                }
            )
        }
        notification.notify(project)
    }

    private class VulkanGraphicsDebugDialog(project: Project, provider: VulkanDebuggerProvider) :
        DialogWrapper(project) {

        private val form = ExternalCommandForm(
            project = project,
            memory = ExternalCommandMemory(project, MEMORY_PREFIX),
            defaultWorkingDirectory = project.basePath.orEmpty(),
            checkLocalFiles = !GpuToolchain.isRemote(project)
        )
        private val captureFileField = JBTextField()

        init {
            title = "Capture Vulkan Frame with ${provider.displayName}"
            captureFileField.emptyText.text = "Default: build/renderdoc/<program>-<timestamp>"
            init()
        }

        val request: VulkanDebugLaunchRequest
            get() = form.read().let { command ->
                VulkanDebugLaunchRequest(
                    executable = command.executable,
                    arguments = command.arguments,
                    workingDirectory = command.workingDirectory,
                    captureFile = captureFileField.text.trim().takeIf(String::isNotEmpty)
                )
            }

        override fun doValidate(): ValidationInfo? = form.validate()

        override fun doOKAction() {
            form.save()
            super.doOKAction()
        }

        override fun createCenterPanel(): JComponent = form.addFields(FormBuilder.createFormBuilder())
            .addLabeledComponent("Capture file (template):", captureFileField)
            .addComponent(
                JBLabel(
                    "<html>The provider appends <code>_frame&lt;N&gt;.rdc</code> to this template and " +
                        "reports where the capture landed.<br>Leave blank to capture into " +
                        "<code>&lt;project&gt;/build/renderdoc/</code>.</html>"
                )
            )
            .panel

        private companion object {
            const val MEMORY_PREFIX = "gpudev.vulkan.graphicsDebug"
        }
    }
}
