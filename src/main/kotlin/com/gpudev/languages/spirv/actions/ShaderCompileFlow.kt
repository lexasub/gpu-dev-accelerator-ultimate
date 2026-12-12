/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.actions

import com.gpudev.languages.spirv.ShaderCompileResult
import com.gpudev.languages.spirv.SpirvCompileService
import com.gpudev.languages.spirv.SpirvDiagnostic
import com.gpudev.languages.spirv.SpirvOutputParser
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.gpudev.ui.console.GpuConsoleService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project

internal object ShaderCompileFlow {

    fun compile(project: Project, filePath: String, displayName: String) {
        val flavorReason = GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            notify(project, "SPIR-V compile unavailable", flavorReason, NotificationType.WARNING)
            return
        }
        GpuConsoleService.getInstance(project)
            .print("Compiling $displayName to SPIR-V", "Starting the shader compiler… (see Progress for status)")
        GpuToolchain.inBackground(project, "Compiling $displayName to SPIR-V", { _ ->
            SpirvCompileService.compile(project, filePath)
        }, { result ->
            report(project, displayName, result)
        })
    }

    fun report(project: Project, displayName: String, result: ShaderCompileResult) {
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
