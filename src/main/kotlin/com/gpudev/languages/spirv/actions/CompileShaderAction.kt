/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.actions

import com.gpudev.languages.spirv.ShaderFiles
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager

/**
 * Compiles the current shader to SPIR-V with glslc (fallback glslangValidator).
 *
 * Output goes to `<shader dir>/build/spirv/<name>.spv`; the exact command, compiler diagnostics and
 * an optional `spirv-val` result are printed to the GPU Dev console, the plugin's single output
 * sink for every external tool.
 */
class CompileShaderAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val isShader = e.getData(CommonDataKeys.VIRTUAL_FILE)?.let { ShaderFiles.isShader(it.path) } == true
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = isShader && flavorReason == null
        e.presentation.description = when {
            !isShader -> "Compile the current GLSL/HLSL shader to SPIR-V"
            flavorReason != null -> flavorReason
            else -> "Compile the current GLSL/HLSL shader to SPIR-V"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        if (!ShaderFiles.isShader(file.path)) return
        val flavorReason = GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
                .createNotification("SPIR-V compile unavailable", flavorReason, NotificationType.WARNING)
                .notify(project)
            return
        }
        FileDocumentManager.getInstance().saveAllDocuments()
        ShaderCompileFlow.compile(project, file.path, file.name)
    }
}
