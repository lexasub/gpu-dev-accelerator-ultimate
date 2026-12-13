/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages

/** Shared, dependency-free UI decisions for the Vulkan debugger actions. */
internal object VulkanDebuggerUi {

    const val NOTIFICATION_GROUP = "GPU Dev Accelerator"

    /** Cheap flavor gate used by `update`; never probes for a tool while a menu is built. */
    fun flavorUnavailableReason(project: Project): String? =
        GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)

    /** One available provider is used directly; a real choice is only asked when several exist. */
    fun choose(project: Project, statuses: List<VulkanDebuggerStatus>): VulkanDebuggerStatus? {
        if (statuses.isEmpty()) return null
        if (statuses.size == 1) return statuses.first()
        val options = statuses.map { it.provider.displayName }.toTypedArray()
        val choice = Messages.showChooseDialog(
            project,
            "Choose the graphics debugger to use:",
            "Debug Vulkan Frame",
            null,
            options,
            options.first()
        )
        return statuses.getOrNull(choice)
    }

    fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP)
            .createNotification(title, content.ifBlank { title }, type)
            .notify(project)
    }
}
