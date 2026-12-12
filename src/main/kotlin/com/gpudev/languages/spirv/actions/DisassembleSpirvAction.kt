/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.actions

import com.gpudev.languages.spirv.SpirvCompileService
import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.gpudev.toolchain.pipeline.GpuPipelineDispatch
import com.gpudev.ui.console.GpuConsoleService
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
        e.presentation.isEnabled = GpuPipelineDispatch.isSpirvBinaryExtension(
            e.getData(CommonDataKeys.VIRTUAL_FILE)?.extension
        )
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        if (!GpuPipelineDispatch.isSpirvBinaryExtension(file.extension)) return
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
