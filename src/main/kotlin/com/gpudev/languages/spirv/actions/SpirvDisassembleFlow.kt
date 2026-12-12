/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.actions

import com.gpudev.languages.spirv.SpirvCompileService
import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.actions.GpuActionPresentation
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.gpudev.toolchain.pipeline.GpuPipelineDispatch
import com.gpudev.ui.console.GpuConsoleService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project

internal object SpirvDisassembleFlow {

    fun disassemble(project: Project, filePath: String, displayName: String, extension: String?) {
        val flavorReason = GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            notifyUnavailable(project, flavorReason)
            return
        }
        val target = GpuPipelineDispatch.defaultDisassemblyTargetForExtension(extension)
            ?: DisassemblyTarget.SPIRV_ASM
        GpuConsoleService.getInstance(project).print("Disassembling $displayName", "Starting spirv-dis…")
        GpuToolchain.inBackground(project, "Disassembling $displayName", { _ ->
            SpirvCompileService.disassemble(project, filePath, target)
        }, { result ->
            report(project, result)
        })
    }

    fun notifyUnavailable(project: Project, reason: String) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification("SPIR-V disassembly unavailable", reason, NotificationType.WARNING)
            .notify(project)
    }

    private fun report(project: Project, result: SpirvDisassemblyResult) {
        val console = GpuConsoleService.getInstance(project)
        if (result.command.isEmpty()) {
            console.print("spirv-dis unavailable", result.result.stderr, error = true)
            return
        }
        console.print(
            "spirv-dis: ${result.command.joinToString(" ")}",
            result.text ?: result.result.combined.ifBlank { "(no output)" },
            !result.result.success
        )
    }
}
