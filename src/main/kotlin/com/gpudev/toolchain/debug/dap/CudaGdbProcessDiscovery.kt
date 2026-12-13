/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.exec.asRemoteTarget
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.hostkit.remote.PluginSshSharedFsTransport
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler

/**
 * Discovers cuda-gdb attach targets on the host behind a resolved toolchain.
 *
 * Local toolchains run `ps`/`nvidia-smi` as local processes; plugin SSH toolchains run the same
 * read-only commands through the shared-filesystem transport in BatchMode. The CLion default SSH
 * toolchain has no plugin transport, so discovery returns its documented refusal instead of
 * pretending to work. Both commands are quick but start processes, so callers must invoke this off
 * the EDT (the picker uses a background task).
 *
 * Parsing is separated into [parse] so tests can feed captured stdout without a host or a GPU.
 */
internal object CudaGdbProcessDiscovery {

    /** Upper bound for one listing command; `ps`/`nvidia-smi` normally answer in milliseconds. */
    const val TIMEOUT_MS: Int = 15_000

    /** A successful listing, including warnings such as "nvidia-smi is not installed". */
    data class Snapshot(
        val processes: List<CudaGdbProcess>,
        /** Remote host the list came from, or `null` for the local machine. */
        val host: String? = null,
        val warnings: List<String> = emptyList()
    ) {
        val gpuProcesses: List<CudaGdbProcess> get() = processes.filter { it.gpu }
        val targetLabel: String get() = host?.let { "host $it" } ?: "this machine"
    }

    sealed class Result {
        data class Ready(val snapshot: Snapshot) : Result()
        data class Failure(val message: String) : Result()
    }

    /** Runs both listing commands for [resolved] and parses their output. Blocking: never on EDT. */
    fun discover(resolved: ResolvedToolchain, timeoutMs: Int = TIMEOUT_MS): Result {
        val profile = resolved.profile
        return when (profile.kind) {
            ToolchainKind.LOCAL -> collect(
                runner = { command -> runLocal(command, timeoutMs) },
                nvidiaSmi = CudaGdbProcessList.nvidiaSmiCommand(profile.nvidiaSmiPath),
                host = null
            )
            ToolchainKind.PLUGIN_SSH_SHARED_FS -> discoverRemote(resolved, timeoutMs)
            ToolchainKind.CLION_SSH_DEFAULT -> Result.Failure(CudaGdbDapRemoteSupport.CLION_REFUSAL)
        }
    }

    /**
     * Pure combination step: [ps] is authoritative for "which processes exist", [nvidiaSmi] only
     * annotates the GPU ones. A missing `nvidia-smi` degrades to a warning plus the full list, while
     * a failed `ps` is a hard failure because the picker would otherwise show nothing useful.
     */
    fun parse(
        ps: ToolResult,
        nvidiaSmi: ToolResult,
        host: String? = null,
        nvidiaSmiName: String = "nvidia-smi"
    ): Result {
        if (ps.timedOut) {
            return Result.Failure(
                "ps timed out on ${targetLabel(host)} while listing processes; raise the toolchain " +
                    "timeout or check that the host is reachable."
            )
        }
        if (!ps.success) {
            return Result.Failure(
                "Could not list processes on ${targetLabel(host)}: " +
                    ps.combined.trim().ifBlank { "ps exited with code ${ps.exitCode}" }
            )
        }
        val warnings = mutableListOf<String>()
        val gpuProcesses = if (nvidiaSmi.success) {
            CudaGdbProcessList.parseNvidiaSmi(nvidiaSmi.stdout)
        } else {
            warnings += nvidiaSmiWarning(nvidiaSmi, host, nvidiaSmiName)
            emptyList()
        }
        val processes = CudaGdbProcessList.merge(gpuProcesses, CudaGdbProcessList.parsePs(ps.stdout))
        return Result.Ready(Snapshot(processes, host, warnings))
    }

    private fun discoverRemote(resolved: ResolvedToolchain, timeoutMs: Int): Result {
        val profile = resolved.profile
        val host = profile.remote.host.trim()
        if (host.isEmpty()) return Result.Failure(CudaGdbDapRemoteSupport.missingHost(profile.name))

        val configuredSmi = profile.nvidiaSmiPath.trim()
        val remoteSmi = if (configuredSmi.isEmpty()) {
            "nvidia-smi"
        } else {
            CudaGdbDapPaths.toRemoteOrNull(resolved.mapper, configuredSmi)
                ?: return Result.Failure(CudaGdbDapRemoteSupport.unmapped(configuredSmi, host))
        }
        val transport = PluginSshSharedFsTransport(profile.remote.asRemoteTarget(), resolved.mapper)
        return collect(
            runner = { command -> transport.run(command, null, timeoutMs, emptyList()) },
            nvidiaSmi = CudaGdbProcessList.nvidiaSmiCommand(remoteSmi),
            host = host
        )
    }

    private fun collect(
        runner: (List<String>) -> ToolResult,
        nvidiaSmi: List<String>,
        host: String?
    ): Result = parse(
        ps = runner(CudaGdbProcessList.PS_COMMAND),
        nvidiaSmi = runner(nvidiaSmi),
        host = host,
        nvidiaSmiName = nvidiaSmi.firstOrNull() ?: "nvidia-smi"
    )

    private fun runLocal(command: List<String>, timeoutMs: Int): ToolResult = try {
        val output = CapturingProcessHandler(
            GeneralCommandLine(command).withCharset(Charsets.UTF_8)
        ).runProcess(timeoutMs)
        ToolResult(output.exitCode, output.stdout, output.stderr, output.isTimeout)
    } catch (e: Exception) {
        ToolResult(-1, "", e.message ?: "Failed to start ${command.firstOrNull()}", false)
    }

    private fun targetLabel(host: String?): String = host?.let { "host $it" } ?: "this machine"

    private fun nvidiaSmiWarning(smi: ToolResult, host: String?, name: String): String {
        val reason = when {
            smi.timedOut -> "timed out"
            else -> smi.combined.trim().ifBlank { "exited with code ${smi.exitCode}" }
        }
        return "$name could not list compute processes on ${targetLabel(host)} ($reason); " +
            "GPU ownership is unknown, so all processes are shown."
    }
}
