/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.languages.cuda.ptx.AssemblyShowFlow
import com.gpudev.languages.spirv.actions.SpirvDisassembleFlow
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.pipeline.GpuPipelineDispatch
import com.gpudev.toolchain.pipeline.SourceArtifactKind
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager

/**
 * Unified disassembly entry point that dispatches by current source/artifact kind.
 *
 * CUDA sources open the SASS/PTX comparison flow; SPIR-V binaries disassemble to readable SPIR-V.
 * Existing actions remain registered for compatibility.
 */
class DisassembleGpuArtifactAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val kind = GpuPipelineDispatch.sourceKindForExtension(file?.extension)
        val canDisassemble = kind != null && GpuPipelineDispatch.implementedDisassemblyTargetsForExtension(file?.extension).isNotEmpty()
        val project = e.project
        val flavorReason = project?.let { flavorUnavailableReason(kind, it) }
        e.presentation.isEnabled = canDisassemble && flavorReason == null
        e.presentation.text = "Disassemble GPU Artifact"
        e.presentation.description = when {
            !canDisassemble -> "Disassemble the current GPU artifact (CUDA SASS/PTX or SPIR-V)"
            flavorReason != null -> flavorReason
            else -> GpuPipelineDispatch.disassembleLabelForExtension(file?.extension)
                ?: "Disassemble the current GPU artifact"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val kind = GpuPipelineDispatch.sourceKindForExtension(file.extension) ?: return
        if (GpuPipelineDispatch.implementedDisassemblyTargetsForExtension(file.extension).isEmpty()) return
        when (kind) {
            SourceArtifactKind.CUDA_SOURCE -> {
                FileDocumentManager.getInstance().saveAllDocuments()
                val sourceText = FileDocumentManager.getInstance().getDocument(file)?.text ?: return
                AssemblyShowFlow.open(project, file.path, file.name, sourceText)
            }
            SourceArtifactKind.SPIRV_BINARY -> {
                SpirvDisassembleFlow.disassemble(project, file.path, file.name, file.extension)
            }
            else -> Unit
        }
    }

    private fun flavorUnavailableReason(kind: SourceArtifactKind?, project: com.intellij.openapi.project.Project): String? {
        val flavor = GpuToolchain.activeProfile(project).flavor
        return when (kind) {
            SourceArtifactKind.CUDA_SOURCE -> GpuActionPresentation.cudaToolUnavailableReason(flavor)
            SourceArtifactKind.SPIRV_BINARY -> GpuActionPresentation.vulkanToolUnavailableReason(flavor)
            else -> null
        }
    }
}
