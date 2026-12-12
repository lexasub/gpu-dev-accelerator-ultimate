/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.cuda.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.gpudev.languages.cuda.CudaFileType
import com.gpudev.languages.cuda.ptx.AssemblyShowFlow
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation

class ShowAssemblyAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val isCudaFile = e.getData(CommonDataKeys.VIRTUAL_FILE)?.fileType == CudaFileType.INSTANCE
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = isCudaFile && flavorReason == null
        e.presentation.description = when {
            !isCudaFile -> "Compare CUDA source with generated SASS and optional PTX"
            flavorReason != null -> flavorReason
            else -> "Compare CUDA source with generated SASS and optional PTX"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        if (file.fileType != CudaFileType.INSTANCE) return
        FileDocumentManager.getInstance().saveAllDocuments()
        val sourceText = FileDocumentManager.getInstance().getDocument(file)?.text ?: return
        AssemblyShowFlow.open(project, file.path, file.name, sourceText)
    }
}
