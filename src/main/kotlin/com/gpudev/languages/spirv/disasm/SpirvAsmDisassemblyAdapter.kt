/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvCommandBuilder
import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.io.File

/** Disassembles a SPIR-V binary to readable SPIR-V assembly via `spirv-dis`. */
internal object SpirvAsmDisassemblyAdapter : SpirvBinaryDisassemblyAdapter {

    private val LOG = Logger.getInstance(SpirvAsmDisassemblyAdapter::class.java)

    override val target: DisassemblyTarget = DisassemblyTarget.SPIRV_ASM

    override fun unavailableReason(project: Project, spvPath: String): String? =
        if (GpuToolchain.spirvDis(project) == null) {
            "spirv-dis was not found for the active toolchain profile"
        } else {
            null
        }

    override fun disassemble(project: Project, spvPath: String): SpirvDisassemblyResult {
        val spirvDis = GpuToolchain.spirvDis(project)
            ?: return unavailable("spirv-dis was not found for the active toolchain profile")
        val command = SpirvCommandBuilder.disassemble(spirvDis, spvPath)
        val invocation = ToolInvocation(
            command,
            File(spvPath).parentFile,
            listOf(ToolArtifact(File(spvPath), ToolArtifactKind.INPUT))
        )
        val result = GpuToolchain.execute(project, invocation, SpirvDisassemblyAdapters.DISASSEMBLE_ACTION_ID)
        if (!result.success) {
            LOG.warn("spirv-dis failed for $spvPath: exit=${result.exitCode}, timedOut=${result.timedOut}")
        }
        return SpirvDisassemblyResult(command, result)
    }

    private fun unavailable(message: String): SpirvDisassemblyResult =
        SpirvDisassemblyResult(emptyList(), ToolResult(-1, "", message, false))
}
