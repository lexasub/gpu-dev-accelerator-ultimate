/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.actions

import com.gpudev.languages.spirv.ShaderCompileResult
import com.gpudev.languages.spirv.ShaderFiles
import com.gpudev.languages.spirv.SpirvCompileService
import com.gpudev.languages.spirv.SpirvDiagnostic
import com.gpudev.languages.spirv.SpirvOutputParser
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.gpudev.ui.console.GpuConsoleService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project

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
            notify(project, "SPIR-V compile unavailable", flavorReason, NotificationType.WARNING)
            return
        }
        FileDocumentManager.getInstance().saveAllDocuments()
        GpuConsoleService.getInstance(project)
            .print("Compiling ${file.name} to SPIR-V", "Starting the shader compiler… (see Progress for status)")
        GpuToolchain.inBackground(project, "Compiling ${file.name} to SPIR-V", { _ ->
            SpirvCompileService.compile(project, file.path)
        }, { result ->
            report(project, file.name, result)
        })
    }

    private fun report(project: Project, displayName: String, result: ShaderCompileResult) {
        val console = GpuConsoleService.getInstance(project)
        val compiler = result.compiler
        if (compiler == null || result.command.isEmpty()) {
            console.print("SPIR-V compile unavailable", result.result.combined.ifBlank { "No compiler was found" }, error = true)
            notify(project, "SPIR-V compile unavailable", result.result.combined, NotificationType.ERROR)
            return
        }
        console.print(
            "${compiler.kind.label}: ${result.command.joinToString(" ")}",
            result.result.combined.ifBlank { "(no output)" },
            !result.result.success
        )
        if (result.diagnostics.isNotEmpty()) {
            console.print(
                "SPIR-V diagnostics",
                SpirvOutputParser.firstDiagnostics(result.result.combined).joinToString("\n"),
                error = result.diagnostics.any { it.severity == SpirvDiagnostic.Severity.ERROR }
            )
        }
        result.validation?.let { validation ->
            console.print(
                "spirv-val",
                validation.combined.ifBlank { "SPIR-V validation passed" },
                !validation.success
            )
        }
        if (result.success) {
            console.print("SPIR-V written", result.outputPath.orEmpty())
            val warnings = SpirvOutputParser.warningCount(result.result.combined)
            notify(
                project,
                "SPIR-V compile succeeded",
                if (warnings > 0) "$warnings warning(s) — see GPU Dev console" else displayName,
                NotificationType.INFORMATION
            )
        } else {
            val errors = SpirvOutputParser.errorCount(result.result.combined)
            notify(
                project,
                "SPIR-V compile failed",
                if (result.result.timedOut) "shader compiler timed out" else "$errors error(s) — see GPU Dev console",
                NotificationType.ERROR
            )
        }
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content.ifBlank { title }, type)
            .notify(project)
    }
}
