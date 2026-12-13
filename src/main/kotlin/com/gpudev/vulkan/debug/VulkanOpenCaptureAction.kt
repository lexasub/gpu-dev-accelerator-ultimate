/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.gpudev.toolchain.GpuToolchain
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.project.Project
import java.io.File

/**
 * Opens an existing capture (`.rdc`) in the GUI of an available graphics debugger.
 *
 * The counterpart of [VulkanGraphicsDebugAction]: no tool probing happens while the menu is built,
 * and when no provider is usable the user gets the same actionable message instead of an error.
 */
class VulkanOpenCaptureAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let { VulkanDebuggerUi.flavorUnavailableReason(it) }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Open an existing RenderDoc .rdc capture in the graphics debugger GUI"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        GpuToolchain.inBackground(
            project,
            "Checking Vulkan graphics debuggers",
            { VulkanDebuggerRegistry.evaluate(project) },
            { statuses -> pickAndOpen(project, statuses) }
        )
    }

    private fun pickAndOpen(project: Project, statuses: List<VulkanDebuggerStatus>) {
        val available = VulkanDebuggerRegistry.available(statuses).filter { it.provider.supportsOpenCapture }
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
        val capture = chooseCaptureFile(project) ?: return
        GpuToolchain.inBackground(
            project,
            "Opening ${capture.name}",
            { provider.openCapture(project, capture) },
            { outcome ->
                VulkanDebuggerUi.notify(
                    project,
                    if (outcome.success) "Capture opened" else "Could not open the capture",
                    outcome.message,
                    if (outcome.success) NotificationType.INFORMATION else NotificationType.WARNING
                )
            }
        )
    }

    private fun chooseCaptureFile(project: Project): File? {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle("Open Vulkan Capture")
            .withFileFilter { it.extension.equals("rdc", ignoreCase = true) }
        val chosen = FileChooser.chooseFile(descriptor, project, null) ?: return null
        return File(chosen.path)
    }
}
