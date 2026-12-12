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
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.gpudev.languages.cuda.CudaFileType
import com.gpudev.toolchain.GpuToolchain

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
        CudaCompileFlow.compile(project, file.path, file.name)
    }

    companion object {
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
