/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.languages.spirv.actions.ShaderCompileFlow
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.pipeline.GpuPipelineDispatch
import com.gpudev.toolchain.pipeline.SourceArtifactKind
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager

/**
 * Unified compile entry point that dispatches by current source kind.
 *
 * Keeps existing compile actions registered for compatibility; this action provides a single
 * flavor/artifact-aware command for CUDA and Vulkan shader sources.
 */
class CompileGpuSourceAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val kind = GpuPipelineDispatch.sourceKindForExtension(file?.extension)
            ?.takeIf { it.isCompilableSource }
        val project = e.project
        val flavorReason = project?.let { flavorUnavailableReason(kind, it) }
        e.presentation.isEnabled = kind != null && flavorReason == null
        e.presentation.text = "Compile GPU Source"
        e.presentation.description = when {
            kind == null -> "Compile the current GPU source file (CUDA or Vulkan shader)"
            flavorReason != null -> flavorReason
            else -> GpuPipelineDispatch.compileLabel(kind) ?: "Compile the current GPU source file"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val kind = GpuPipelineDispatch.sourceKindForExtension(file.extension)
            ?.takeIf { it.isCompilableSource } ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        when (kind) {
            SourceArtifactKind.CUDA_SOURCE -> CudaCompileFlow.compile(project, file.path, file.name)
            SourceArtifactKind.SHADER_SOURCE -> ShaderCompileFlow.compile(project, file.path, file.name)
            else -> Unit
        }
    }

    private fun flavorUnavailableReason(kind: SourceArtifactKind?, project: com.intellij.openapi.project.Project): String? {
        val flavor = GpuToolchain.activeProfile(project).flavor
        return when (kind) {
            SourceArtifactKind.CUDA_SOURCE -> GpuActionPresentation.cudaToolUnavailableReason(flavor)
            SourceArtifactKind.SHADER_SOURCE -> GpuActionPresentation.vulkanToolUnavailableReason(flavor)
            else -> null
        }
    }
}
