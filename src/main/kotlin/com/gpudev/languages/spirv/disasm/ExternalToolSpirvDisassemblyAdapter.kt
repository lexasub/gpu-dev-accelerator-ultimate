/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.intellij.openapi.project.Project
import java.io.File

internal fun interface SpirvToolPresenceProbe {
    fun isAvailable(project: Project, tool: String): Boolean
}

/** Default probe: checks the active toolchain target PATH via `command -v`. */
internal object CommandVToolPresenceProbe : SpirvToolPresenceProbe {
    override fun isAvailable(project: Project, tool: String): Boolean {
        val probe = GpuToolchain.run(project, listOf("sh", "-lc", "command -v ${shellQuote(tool)}"))
        return probe.success && probe.stdout.lineSequence().any { it.trim().isNotEmpty() }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}

/**
 * Adapter for a SPIR-V binary disassembly target backed by an external CLI tool.
 *
 * The tool is detected by probing candidate executable names. This keeps wiring real and verifiable
 * without baking host-specific paths into committed files. When no candidate is found the adapter
 * returns a clear, honest unavailable reason.
 */
internal class ExternalToolSpirvDisassemblyAdapter(
    override val target: DisassemblyTarget,
    private val candidateTools: List<String>,
    private val unavailableDetail: String,
    private val probe: SpirvToolPresenceProbe = CommandVToolPresenceProbe,
    private val commandBuilder: (tool: String, spvPath: String) -> List<String> = { tool, spv -> listOf(tool, spv) }
) : SpirvBinaryDisassemblyAdapter {

    override fun unavailableReason(project: Project, spvPath: String): String? {
        val tool = detectTool(project)
        return if (tool != null) null else "${target.label} disassembly is not available: $unavailableDetail"
    }

    override fun disassemble(project: Project, spvPath: String): SpirvDisassemblyResult {
        val tool = detectTool(project)
            ?: return SpirvDisassemblyResult(
                emptyList(),
                ToolResult(-1, "", unavailableReason(project, spvPath).orEmpty(), false)
            )
        val command = commandBuilder(tool, spvPath)
        val invocation = ToolInvocation(
            command,
            File(spvPath).parentFile,
            listOf(ToolArtifact(File(spvPath), ToolArtifactKind.INPUT))
        )
        val result = GpuToolchain.execute(project, invocation, SpirvDisassemblyAdapters.DISASSEMBLE_ACTION_ID)
        return SpirvDisassemblyResult(command, result)
    }

    internal fun detectTool(project: Project): String? = detectTool { probe.isAvailable(project, it) }

    internal fun detectTool(isAvailable: (String) -> Boolean): String? {
        for (candidate in candidateTools) {
            if (candidate.isBlank()) continue
            if (isAvailable(candidate)) return candidate
        }
        return null
    }

    internal fun unavailableMessage(): String =
        "${target.label} disassembly is not available: $unavailableDetail"

    internal fun commandFor(tool: String, spvPath: String): List<String> = commandBuilder(tool, spvPath)
}
