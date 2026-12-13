/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.CudaToolkitPaths
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainFlavor
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.hostkit.remote.SshCommandLine
import com.gpudev.toolchain.exec.asRemoteTarget

/** One command line a probe will run, plus the machine it runs on. Pure data for the UI. */
internal data class ProbeCommand(val label: String, val text: String) {
    /** Copyable block: the machine label followed by the exact line. */
    val display: String get() = "$label:\n$text"
}

/**
 * Renders what a probe is about to execute, so a slow probe is diagnosable instead of mysterious.
 *
 * The rendering reuses [SshCommandLine] — the same code the plugin SSH transport uses to build the
 * real invocation — rather than inventing a second command builder. Local profiles get a short
 * description because there is no ssh line to reproduce; CLion profiles get a note because CLion
 * owns its own command line and the plugin cannot state it truthfully.
 *
 * Pure: no process is started, no state is read, nothing is cached.
 */
internal object ProbeCommandPreview {

    private val ARCH_QUERY = listOf("--query-gpu=name,compute_cap", "--format=csv,noheader")

    /** First command of the wizard's "Test connection" probe. */
    fun wizard(profile: ToolchainProfile): ProbeCommand? = when (profile.kind) {
        ToolchainKind.LOCAL -> ProbeCommand(
            "Runs on this machine (no ssh)",
            localProbeSummary(profile)
        )
        ToolchainKind.CLION_SSH_DEFAULT -> ProbeCommand(
            "CLion's default SSH toolchain",
            "CLion owns this connection, so the plugin cannot show its ssh line."
        )
        ToolchainKind.PLUGIN_SSH_SHARED_FS -> pluginSsh(
            profile,
            listOf("true"),
            "Plugin SSH connection check (local ssh line)"
        )
    }

    /** The single command behind the editor's "Detect now" (GPU compute capability). */
    fun archDetection(profile: ToolchainProfile): ProbeCommand? = when (profile.kind) {
        ToolchainKind.LOCAL -> ProbeCommand(
            "Runs on this machine (no ssh)",
            "nvidia-smi " + ARCH_QUERY.joinToString(" ")
        )
        ToolchainKind.CLION_SSH_DEFAULT -> ProbeCommand(
            "CLion's default SSH toolchain",
            "CLion owns this connection, so the plugin cannot show its ssh line."
        )
        ToolchainKind.PLUGIN_SSH_SHARED_FS -> pluginSsh(
            profile,
            listOf(nvidiaSmi(CudaToolkitPaths.effectivePath(profile, CudaTool.NVIDIA_SMI))) + ARCH_QUERY,
            "Plugin SSH detection command (local ssh line)"
        )
    }

    private fun nvidiaSmi(effectivePath: String): String =
        effectivePath.ifBlank { "nvidia-smi" }

    private fun localProbeSummary(profile: ToolchainProfile): String = when (profile.flavor) {
        ToolchainFlavor.CUDA -> "nvcc --version, then nvidia-smi --query-gpu=…"
        ToolchainFlavor.VULKAN -> "glslc --version (or glslangValidator --version), then spirv-dis --version"
        ToolchainFlavor.BOTH -> "nvcc --version, glslc --version, then nvidia-smi --query-gpu=…"
    }

    /**
     * The exact local `ssh … '<remote command>'` invocation the transport will start, or `null`
     * when the draft connection settings cannot form one (no host, invalid port, bad quoting).
     */
    private fun pluginSsh(profile: ToolchainProfile, command: List<String>, label: String): ProbeCommand? {
        if (profile.remote.host.isBlank()) return null
        val target = SshCommandLine.workDirectory(null, profile.remote.target)
        val text = runCatching {
            val args = SshCommandLine.connectionArgs(profile.remote.asRemoteTarget(), "ssh") +
                SshCommandLine.remoteCommand(command, target)
            SshCommandLine.line(args)
        }.getOrNull() ?: return null
        return ProbeCommand(label, text)
    }
}
