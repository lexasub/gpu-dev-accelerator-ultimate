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
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.Project

/**
 * Disassembles the current `.spv` file with `spirv-dis` and prints the readable SPIR-V assembly to
 * the GPU Dev console.
 *
 * The console is deliberate: every other external tool's stdout already lands there, and it works
 * identically for LOCAL, CLion SSH and plugin SSH shared-FS profiles without staging the
 * disassembly into an extra file. A dedicated read-only editor tab would need a new file type and
 * editor wiring for a one-off view; the console keeps the exact command next to the output.
 */
class DisassembleSpirvAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val isSpirv = GpuPipelineDispatch.isSpirvBinaryExtension(
            e.getData(CommonDataKeys.VIRTUAL_FILE)?.extension
        )
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = isSpirv && flavorReason == null
        e.presentation.description = when {
            !isSpirv -> "Show the readable disassembly of the current .spv file with spirv-dis"
            flavorReason != null -> flavorReason
            else -> "Show the readable disassembly of the current .spv file with spirv-dis"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        if (!GpuPipelineDispatch.isSpirvBinaryExtension(file.extension)) return
        val flavorReason = GpuActionPresentation.vulkanToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
                .createNotification("SPIR-V disassembly unavailable", flavorReason, NotificationType.WARNING)
                .notify(project)
            return
        }
        val target = GpuPipelineDispatch.defaultDisassemblyTargetForExtension(file.extension)
            ?: DisassemblyTarget.SPIRV_ASM
        GpuConsoleService.getInstance(project).print("Disassembling ${file.name}", "Starting spirv-dis…")
        GpuToolchain.inBackground(project, "Disassembling ${file.name}", { _ ->
            SpirvCompileService.disassemble(project, file.path, target)
        }, { result ->
            report(project, result)
        })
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
