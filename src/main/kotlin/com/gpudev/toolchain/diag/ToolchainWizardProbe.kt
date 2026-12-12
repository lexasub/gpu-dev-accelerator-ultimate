/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.intellij.openapi.project.Project
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.diag.ToolchainArchDetection
import com.gpudev.toolchain.diag.ToolchainDiagnostics
import com.gpudev.toolchain.exec.ExecutedCommandLine
import com.gpudev.toolchain.exec.LocalToolExecutionAdapter
import com.gpudev.toolchain.exec.RemoteToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.CudaToolResolver
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.vulkan.VulkanToolResolver
import com.gpudev.toolchain.ssh.ClionRemoteToolchain
import com.gpudev.toolchain.ssh.PluginSshSharedFsTransport

/**
 * Everything a draft profile probe learned about the target machine.
 *
 * [detail] is the connection line: a short "Connected to ..." on success, or the ssh error text
 * (first meaningful stderr line, timeout, ...) on failure. When [connected] is false, [probes],
 * [devices] and [archChoices] are empty because nothing could be run. [executedCommand] is the
 * exact connection-check line that ran (already redacted), when a process was started.
 */
internal data class WizardProbeOutcome(
    val connected: Boolean,
    val detail: String,
    val probes: List<ToolProbe> = emptyList(),
    val devices: List<GpuDevice> = emptyList(),
    val archChoices: List<DetectedGpu> = emptyList(),
    val executedCommand: ExecutedCommandLine? = null,
    /** Flavor-specific tools that were deliberately skipped, rendered as `N/A`. */
    val notApplicable: List<String> = emptyList()
) {
    /** Probes of tools the profile's flavor requires (nvcc, or a shader compiler, or both). */
    val missingRequired: List<ToolProbe> get() = probes.filter { it.required && !it.ok }

    companion object {
        fun failed(detail: String, executedCommand: ExecutedCommandLine? = null): WizardProbeOutcome =
            WizardProbeOutcome(false, detail, executedCommand = executedCommand)
    }
}

/**
 * Probes a **draft** [ToolchainProfile] before it is saved: opens the connection the profile
 * describes, asks every CUDA tool for its version, and runs `nvidia-smi` for the GPU inventory.
 *
 * LOCAL profiles run locally. PLUGIN_SSH_SHARED_FS profiles open their own ssh connection with
 * that profile's settings and mapping. CLION_SSH_DEFAULT profiles go through CLion's default SSH
 * toolchain so the wizard never duplicates CLion's connection configuration.
 *
 * Every call is synchronous and bounded by a per-step timeout; callers must run it off the EDT.
 * Failures are returned as data ([WizardProbeOutcome]), never thrown: the wizard stays usable.
 */
internal object ToolchainWizardProbe {

    private const val CLION_CONNECT_TIMEOUT_MS = 20_000
    private const val LOCAL_CONNECT_GRACE_SECONDS = 5
    private const val MAX_CONNECT_TIMEOUT_MS = 60_000

    private data class Setup(
        val adapter: ToolExecutionAdapter?,
        val where: String,
        val problem: String? = null
    )

    private data class SmiProbe(
        val probe: ToolProbe,
        val devices: List<GpuDevice>,
        val archChoices: List<DetectedGpu>
    )

    private val GPU_QUERY = listOf(
        "--query-gpu=name,driver_version,compute_cap,memory.total",
        "--format=csv,noheader"
    )

    fun run(profile: ToolchainProfile, project: Project?): WizardProbeOutcome {
        val setup = setupFor(profile, project)
        val adapter = setup.adapter
            ?: return WizardProbeOutcome.failed(setup.problem ?: "No execution backend is available.")
        var connectionCommand: ExecutedCommandLine? = null
        if (profile.kind != ToolchainKind.LOCAL) {
            val timeoutMs = connectTimeoutMs(profile)
            val connection = runCatching {
                adapter.execute(ToolInvocation(listOf("true")), timeoutMs, transferFiles = false)
            }.getOrElse { ToolResult(-1, "", it.message ?: it.javaClass.simpleName, false) }
            connectionCommand = connection.executedCommand
            if (!connection.success) {
                return WizardProbeOutcome.failed(
                    connectionFailure(connection, timeoutMs),
                    connection.executedCommand
                )
            }
        }
        val probes = FlavorToolMatrix.probed(profile.flavor).map { probeRequirement(adapter, profile, it) }
        val smi = if (profile.flavor.usesCuda) {
            probeNvidiaSmi(adapter, profile)
        } else {
            SmiProbe(ToolProbe(NVIDIA_SMI, false, null, null, null), emptyList(), emptyList())
        }
        return WizardProbeOutcome(
            connected = true,
            detail = "Connected to ${setup.where}",
            probes = probes + if (profile.flavor.usesCuda) listOf(smi.probe) else emptyList(),
            devices = smi.devices,
            archChoices = smi.archChoices,
            executedCommand = connectionCommand,
            notApplicable = FlavorToolMatrix.notApplicableLabels(profile.flavor)
        )
    }

    /** One-line target description used by the wizard's progress and result labels. */
    fun targetLabel(profile: ToolchainProfile): String = when (profile.kind) {
        ToolchainKind.LOCAL -> "the local machine"
        ToolchainKind.CLION_SSH_DEFAULT -> "CLion's default SSH toolchain"
        ToolchainKind.PLUGIN_SSH_SHARED_FS -> {
            val host = profile.remote.host.ifBlank { "(no host)" }
            val user = profile.remote.user.takeIf { it.isNotBlank() }?.let { "$it@" }.orEmpty()
            val port = if (profile.remote.port != 22) ":${profile.remote.port}" else ""
            "$user$host$port"
        }
    }

    /** Per-step timeout: the configured ssh ConnectTimeout plus a little slack for auth. */
    fun connectTimeoutMs(profile: ToolchainProfile): Int {
        if (profile.kind != ToolchainKind.PLUGIN_SSH_SHARED_FS) return CLION_CONNECT_TIMEOUT_MS
        val seconds = profile.remote.connectTimeoutSeconds.coerceIn(1, 300)
        return ((seconds + LOCAL_CONNECT_GRACE_SECONDS) * 1000).coerceAtMost(MAX_CONNECT_TIMEOUT_MS)
    }

    /** Human-readable detection summary for the wizard's read-only text area. Pure. */
    fun summarize(outcome: WizardProbeOutcome): String {
        if (!outcome.connected) {
            return buildString {
                appendLine("Connection failed")
                appendLine()
                appendLine(outcome.detail)
                appendCommand(outcome.executedCommand)
            }.trimEnd()
        }
        return buildString {
            appendLine(outcome.detail)
            appendCommand(outcome.executedCommand)
            if (outcome.probes.isNotEmpty()) {
                appendLine()
                appendLine("Tools")
                outcome.probes.forEach { appendLine(it.line()) }
            }
            if (outcome.notApplicable.isNotEmpty()) {
                appendLine()
                appendLine("Not applicable")
                outcome.notApplicable.forEach { appendLine("  N/A  $it") }
            }
            if (outcome.devices.isNotEmpty()) {
                appendLine()
                appendLine("GPU")
                outcome.devices.forEachIndexed { index, gpu ->
                    append("  GPU ").append(index).append(": ").append(gpu.name)
                    gpu.computeCapability?.let { append(" · CC ").append(it) }
                    gpu.memory?.let { append(" · ").append(it) }
                    appendLine()
                }
            } else if (outcome.probes.any { it.name == NVIDIA_SMI }) {
                appendLine()
                appendLine("GPU")
                appendLine("  nvidia-smi reported no devices (driver missing or no GPU visible)")
            }
        }.trimEnd()
    }

    /** Appends the exact line that ran, so a failed or slow probe can be reproduced verbatim. */
    private fun StringBuilder.appendCommand(command: ExecutedCommandLine?) {
        if (command == null) return
        appendLine()
        appendLine()
        appendLine("Command (${command.origin.label}):")
        append(command.text)
    }

    private fun setupFor(profile: ToolchainProfile, project: Project?): Setup = when (profile.kind) {
        ToolchainKind.LOCAL -> Setup(LocalToolExecutionAdapter(), "the local machine")

        ToolchainKind.PLUGIN_SSH_SHARED_FS ->
            if (profile.remote.host.isBlank()) {
                Setup(
                    null,
                    targetLabel(profile),
                    "The draft profile has no host; fill in the connection step first."
                )
            } else {
                val mapper = ToolchainResolver.mapperFor(profile, project?.basePath)
                Setup(
                    RemoteToolExecutionAdapter(PluginSshSharedFsTransport(profile.remote, mapper)),
                    targetLabel(profile)
                )
            }

        ToolchainKind.CLION_SSH_DEFAULT ->
            if (project == null) {
                Setup(
                    null,
                    targetLabel(profile),
                    "Open a project that uses CLion's default SSH toolchain, then test again."
                )
            } else {
                ClionRemoteToolchain.current(project)?.let { Setup(it, targetLabel(profile)) }
                    ?: Setup(
                        null,
                        targetLabel(profile),
                        "CLion's default toolchain is not an SSH toolchain. Configure it in CLion, " +
                            "or choose Plugin SSH (shared filesystem) here."
                    )
            }
    }

    /**
     * Probes a requirement's alternatives in preference order and returns the first success, so
     * "glslc or glslangValidator" is satisfied by either. When none is usable, the preferred
     * alternative's failure is reported under the requirement's label.
     */
    private fun probeRequirement(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        requirement: ToolRequirement
    ): ToolProbe {
        var firstFailure: ToolProbe? = null
        for (alternative in requirement.alternatives) {
            val resolved = runCatching { resolve(adapter, profile, alternative) }.getOrNull()
                ?: continue
            val result = runCatching {
                adapter.execute(
                    ToolInvocation(listOf(resolved.path, "--version"), environment = profile.environment),
                    ToolchainDiagnostics.PROBE_TIMEOUT_MS,
                    transferFiles = false
                )
            }.getOrNull()
            val probe = ToolchainDiagnostics.probeResult(
                alternative.executableName,
                requirement.required,
                resolved.path,
                result,
                source = resolved.source
            )
            if (probe.ok) return probe
            if (firstFailure == null) firstFailure = probe
        }
        return firstFailure ?: ToolchainDiagnostics.probeResult(
            requirement.label,
            requirement.required,
            null,
            null,
            missingHint = missingHint(requirement)
        )
    }

    private fun resolve(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        tool: FlavorTool
    ): ResolvedTool? = when (tool) {
        is FlavorTool.Cuda -> CudaToolResolver.resolve(adapter, profile, tool.tool, tool.tool.aliases())
        is FlavorTool.Vulkan -> VulkanToolResolver.resolve(adapter, profile, tool.tool, tool.tool.aliases())
    }

    private fun missingHint(requirement: ToolRequirement): String =
        if (requirement.family == ToolFamily.VULKAN) {
            "not found — install the Vulkan SDK (glslc or glslangValidator) or set " +
                "${requirement.label} in the toolchain profile"
        } else {
            "not found — install the CUDA Toolkit or set ${requirement.label} in the toolchain profile"
        }

    @Suppress("ReturnCount")
    private fun probeNvidiaSmi(adapter: ToolExecutionAdapter, profile: ToolchainProfile): SmiProbe {
        val resolved = runCatching {
            CudaToolResolver.resolve(adapter, profile, CudaTool.NVIDIA_SMI, listOf(NVIDIA_SMI))
        }.getOrNull()
        val executable = resolved?.path
            ?: return SmiProbe(
                ToolchainDiagnostics.probeResult(NVIDIA_SMI, false, null, null),
                emptyList(),
                emptyList()
            )
        val query = runCatching {
            adapter.execute(
                ToolInvocation(listOf(executable) + GPU_QUERY, environment = profile.environment),
                ToolchainDiagnostics.PROBE_TIMEOUT_MS,
                transferFiles = false
            )
        }.getOrNull()
        val devices = if (query?.success == true) {
            ToolchainDiagnostics.parseGpuDevices(query.stdout)
        } else {
            emptyList()
        }
        val archChoices = if (query?.success == true) {
            ToolchainArchDetection.detectArchFromNvidiaSmiOutput(query.stdout)
        } else {
            emptyList()
        }
        devices.firstNotNullOfOrNull { it.driverVersion }?.let { driver ->
            return SmiProbe(
                ToolProbe(NVIDIA_SMI, false, executable, driver, null, source = resolved.source),
                devices,
                archChoices
            )
        }
        val versionResult = runCatching {
            adapter.execute(
                ToolInvocation(listOf(executable, "--version"), environment = profile.environment),
                ToolchainDiagnostics.PROBE_TIMEOUT_MS,
                transferFiles = false
            )
        }.getOrNull()
        val version = versionResult
            ?.takeIf { it.success }
            ?.let { ToolchainDiagnostics.parseVersion(NVIDIA_SMI, it.stdout, it.stderr) }
            ?.ifBlank { null }
        val failure = when {
            version != null -> null
            query != null && !query.success -> ToolchainDiagnostics.failureDetail(query)
            versionResult != null && !versionResult.success -> ToolchainDiagnostics.failureDetail(versionResult)
            else -> "query produced no GPU rows"
        }
        return SmiProbe(
            ToolProbe(NVIDIA_SMI, false, executable, version, failure, source = resolved.source),
            devices,
            archChoices
        )
    }

    private fun connectionFailure(result: ToolResult, timeoutMs: Int): String {
        if (result.timedOut) return "No answer within ${timeoutMs / 1000} s."
        val detail = ToolchainDiagnostics.failureDetail(result)
        return if (detail.isBlank()) "ssh exited with code ${result.exitCode}." else detail
    }

    private const val NVIDIA_SMI = "nvidia-smi"
}
