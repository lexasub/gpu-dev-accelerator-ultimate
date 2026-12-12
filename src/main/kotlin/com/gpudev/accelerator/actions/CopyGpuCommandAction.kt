/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.actions

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.gpudev.accelerator.tools.GpuCommandHistoryService
import java.awt.datatransfer.StringSelection

/**
 * Copies the exact line of the last GPU tool command, including its working directory, so it can
 * be pasted into a terminal or attached to a bug report.
 *
 * This action only reads [GpuCommandHistoryService]; it never starts a process. Per-command copies
 * are available by clicking the echoed command line in the GPU Dev console.
 */
class CopyGpuCommandAction : AnAction(), DumbAware {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val command = GpuCommandHistoryService.getInstance(project).last()
        if (command == null) {
            NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
                .createNotification(
                    "No GPU tool command yet",
                    "Run a GPU tool action first; its exact command line will then be available here.",
                    NotificationType.INFORMATION
                )
                .notify(project)
            return
        }
        CopyPasteManager.getInstance().setContents(StringSelection(command.clipboardText()))
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    private companion object {
        const val NOTIFICATION_GROUP = "GPU Dev Accelerator"
    }
}
