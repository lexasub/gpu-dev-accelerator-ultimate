/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.intellij.openapi.project.Project
import java.io.File

/**
 * One executable the adapter is allowed to invoke, plus the checks that prove it is the intended
 * product rather than a same-named look-alike.
 *
 * Presence on `PATH` alone is not evidence: during validation of this adapter, `/usr/bin/rga`
 * resolved to `ripgrep-all`, not to AMD's Radeon GPU Analyzer. [identityMarkers] are matched
 * case-insensitively against `<tool> --version`, so an unrelated binary can never enable a vendor
 * ISA target by name accident. An empty marker list means "presence is enough"; use it only for
 * tools whose name is unambiguous.
 */
internal data class SpirvToolCandidate(
    val executable: String,
    val identityMarkers: List<String> = emptyList(),
    /** Appended to the unavailable diagnostic when no candidate resolves. */
    val installHint: String? = null
)

internal fun interface SpirvToolPresenceProbe {
    fun isAvailable(project: Project, tool: String): Boolean
}

/** Default probe: checks the active toolchain target PATH via `command -v`. */
internal object CommandVToolPresenceProbe : SpirvToolPresenceProbe {
    override fun isAvailable(project: Project, tool: String): Boolean {
        val probe = GpuToolchain.run(project, listOf("sh", "-lc", "command -v ${shellQuote(tool)}"))
        return probe.success && probe.stdout.lineSequence().any { it.trim().isNotEmpty() }
    }
}

internal fun interface SpirvToolIdentityProbe {
    fun matches(project: Project, candidate: SpirvToolCandidate): Boolean
}

/** Confirms a candidate by requiring its `--version` output to contain every identity marker. */
internal object VersionOutputToolIdentityProbe : SpirvToolIdentityProbe {
    override fun matches(project: Project, candidate: SpirvToolCandidate): Boolean {
        if (candidate.identityMarkers.isEmpty()) return true
        val probe = GpuToolchain.run(
            project,
            listOf("sh", "-lc", "${shellQuote(candidate.executable)} --version 2>&1")
        )
        return versionOutputMatchesIdentity(candidate.identityMarkers, probe.combined)
    }
}

/**
 * True when [output] contains every case-insensitive [markers] entry and is not blank.
 * Kept pure so tool-identity decisions can be tested against real `--version` banners.
 */
internal fun versionOutputMatchesIdentity(markers: List<String>, output: String): Boolean {
    if (output.isBlank()) return false
    val haystack = output.lowercase()
    return markers.all { haystack.contains(it.lowercase()) }
}

private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

/**
 * Adapter for a SPIR-V binary disassembly target backed by an external CLI tool.
 *
 * The tool is detected by probing candidate executable names and (when markers are declared)
 * verifying their identity. This keeps wiring real and verifiable without baking host-specific
 * paths into committed files. When no candidate is found the adapter returns a clear, honest
 * unavailable reason instead of fabricating output.
 */
internal class ExternalToolSpirvDisassemblyAdapter(
    override val target: DisassemblyTarget,
    private val candidateTools: List<SpirvToolCandidate>,
    private val unavailableDetail: String,
    private val probe: SpirvToolPresenceProbe = CommandVToolPresenceProbe,
    private val identityProbe: SpirvToolIdentityProbe = VersionOutputToolIdentityProbe,
    private val commandBuilder: (tool: String, spvPath: String) -> List<String> = { tool, spv -> listOf(tool, spv) }
) : SpirvBinaryDisassemblyAdapter {

    override fun unavailableReason(project: Project, spvPath: String): String? =
        if (detectTool(project) != null) null else unavailableMessage()

    override fun disassemble(project: Project, spvPath: String): SpirvDisassemblyResult {
        val tool = detectTool(project)
            ?: return SpirvDisassemblyResult(emptyList(), ToolResult(-1, "", unavailableMessage(), false))
        val command = commandBuilder(tool, spvPath)
        val invocation = ToolInvocation(
            command,
            File(spvPath).parentFile,
            listOf(ToolArtifact(File(spvPath), ToolArtifactKind.INPUT))
        )
        val result = GpuToolchain.execute(project, invocation, SpirvDisassemblyAdapters.DISASSEMBLE_ACTION_ID)
        return SpirvDisassemblyResult(command, result)
    }

    internal fun detectTool(project: Project): String? =
        detectAvailableTool(
            isExpectedTool = { identityProbe.matches(project, it) },
            isAvailable = { probe.isAvailable(project, it) }
        )

    internal fun detectAvailableTool(
        isExpectedTool: (SpirvToolCandidate) -> Boolean = { true },
        isAvailable: (String) -> Boolean
    ): String? = candidateTools.firstOrNull { candidate ->
        candidate.executable.isNotBlank() &&
            isAvailable(candidate.executable) &&
            isExpectedTool(candidate)
    }?.executable

    internal fun unavailableMessage(): String = buildString {
        append("${target.label} disassembly is not available: ")
        append(unavailableDetail)
        val hints = candidateTools.mapNotNull { it.installHint }.distinct()
        if (hints.isNotEmpty()) append(" Install: ").append(hints.joinToString("; ")).append('.')
    }

    internal fun commandFor(tool: String, spvPath: String): List<String> = commandBuilder(tool, spvPath)
}
