/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.debug.CudaGdbAttachCommand
import com.gpudev.toolchain.debug.CudaGdbCommandBuilder
import com.gpudev.toolchain.debug.CudaGdbLaunchRequest
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.ssh.CudaGdbRemoteCommand
import java.io.File

/** Launch mode for a CUDA GDB run configuration. */
internal enum class CudaGdbRunMode {
    /** Start cuda-gdb with an inferior executable (`--args ...`). */
    LAUNCH,

    /** Attach cuda-gdb to an already running process (`-p <pid>`). */
    ATTACH
}

/**
 * Pure, IDE-free description of one cuda-gdb run-configuration execution.
 *
 * This is the testable seam between the persisted [CudaGdbRunConfiguration] and the actual process
 * launch. It deliberately reuses the same command builders as the existing terminal actions so a
 * run configuration and the "Debug with cuda-gdb"/"Attach cuda-gdb" actions cannot drift.
 *
 * DAP extension point: a future DAP/MI debugger backend can consume the same spec (or the resolved
 * command) to start a `cuda-gdb --interpreter=dap`/MI adapter instead of a terminal PTY session.
 * The config model does not need to change for that; only the state/runner layer does.
 */
internal data class CudaGdbRunSpec(
    val mode: CudaGdbRunMode = CudaGdbRunMode.LAUNCH,
    val executable: String = "",
    val programArguments: String = "",
    val workingDirectory: String = "",
    val pid: String = "",
    val gdbPath: String = "",
    val extraArguments: String = "",
    val quiet: Boolean = false,
    val presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
) {

    sealed class Resolution {
        data class Ready(
            val request: CudaGdbLaunchRequest,
            /** Human-readable command for error messages / tests. */
            val commandDisplay: String
        ) : Resolution()

        data class Failure(val message: String) : Resolution()
    }

    fun resolve(resolved: ResolvedToolchain, resolvedGdb: String?): Resolution {
        val gdb = gdbPath.trim().ifBlank { resolvedGdb.orEmpty() }
        return when (resolved.profile.kind) {
            ToolchainKind.CLION_SSH_DEFAULT ->
                Resolution.Failure(CudaGdbRunMessages.CLION_REMOTE_REFUSAL)

            ToolchainKind.PLUGIN_SSH_SHARED_FS ->
                resolveRemote(resolved, gdb)

            ToolchainKind.LOCAL ->
                resolveLocal(gdb)
        }
    }

    private fun resolveLocal(gdb: String): Resolution {
        if (gdb.isBlank()) return Resolution.Failure(CudaGdbRunMessages.missingCudaGdb(null))
        return when (mode) {
            CudaGdbRunMode.LAUNCH -> resolveLocalLaunch(gdb)
            CudaGdbRunMode.ATTACH -> resolveLocalAttach(gdb)
        }
    }

    private fun resolveLocalLaunch(gdb: String): Resolution {
        val exe = executable.trim()
        if (exe.isEmpty()) return Resolution.Failure("Choose the CUDA executable to debug")
        val command = CudaGdbCommandBuilder.build(gdb, extraArguments, exe, programArguments, presets)
        val workDirectory = workingDirectory.trim().takeIf { it.isNotEmpty() }?.let(::File)
            ?: File(exe).parentFile
        val title = "cuda-gdb: ${File(exe).name}"
        return Resolution.Ready(
            CudaGdbLaunchRequest(command, workDirectory, title),
            command.joinToString(" ")
        )
    }

    private fun resolveLocalAttach(gdb: String): Resolution {
        val parsedPid = CudaGdbAttachCommand.parsePid(pid)
            ?: return Resolution.Failure(CudaGdbAttachCommand.validationError(pid) ?: "Enter a valid PID")
        val command = CudaGdbAttachCommand.build(gdb, extraArguments, parsedPid, quiet, presets)
        val title = "cuda-gdb: attach PID $parsedPid"
        val header = "Attach to PID $parsedPid (local)"
        return Resolution.Ready(
            CudaGdbLaunchRequest(command, null, title, header = header),
            command.joinToString(" ")
        )
    }

    private fun resolveRemote(resolved: ResolvedToolchain, gdb: String): Resolution {
        val host = resolved.profile.remote.host.trim()
        if (host.isEmpty()) return Resolution.Failure(CudaGdbRunMessages.missingHost(resolved))
        if (gdb.isBlank()) return Resolution.Failure(CudaGdbRunMessages.missingCudaGdb(host))
        return when (mode) {
            CudaGdbRunMode.LAUNCH -> resolveRemoteLaunch(resolved, gdb, host)
            CudaGdbRunMode.ATTACH -> resolveRemoteAttach(resolved, gdb, host)
        }
    }

    private fun resolveRemoteLaunch(resolved: ResolvedToolchain, gdb: String, host: String): Resolution {
        val exe = executable.trim()
        if (exe.isEmpty()) return Resolution.Failure("Choose the CUDA executable to debug")
        val workDir = workingDirectory.trim().takeIf { it.isNotEmpty() } ?: File(exe).parent
        val plan = CudaGdbRemoteCommand.plan(
            remote = resolved.profile.remote,
            mapper = resolved.mapper,
            gdb = gdb,
            extraArguments = extraArguments,
            executable = exe,
            programArguments = programArguments,
            workDirectory = workDir,
            presets = presets
        )
        return when (plan) {
            is CudaGdbRemoteCommand.Plan.Failure -> Resolution.Failure(plan.message)
            is CudaGdbRemoteCommand.Plan.Ready -> {
                val name = plan.remoteExecutable?.let { File(it).name } ?: "cuda-gdb"
                val title = "cuda-gdb: $name @ $host"
                val header = "Plugin SSH backend (${ToolchainPresentation.displayName(resolved.profile)}) · " +
                    "host $host · working directory ${plan.remoteDirectory ?: "ssh login directory"} · no file transfer"
                Resolution.Ready(
                    CudaGdbLaunchRequest(
                        command = plan.commandLine,
                        workDirectory = null,
                        title = title,
                        mapper = resolved.mapper,
                        header = header
                    ),
                    plan.remoteCommand
                )
            }
        }
    }

    private fun resolveRemoteAttach(resolved: ResolvedToolchain, gdb: String, host: String): Resolution {
        val parsedPid = CudaGdbAttachCommand.parsePid(pid)
            ?: return Resolution.Failure(CudaGdbAttachCommand.validationError(pid) ?: "Enter a valid PID")
        val plan = CudaGdbRemoteCommand.planAttach(
            remote = resolved.profile.remote,
            mapper = resolved.mapper,
            gdb = gdb,
            extraArguments = extraArguments,
            pid = parsedPid,
            quiet = quiet,
            presets = presets
        )
        return when (plan) {
            is CudaGdbRemoteCommand.Plan.Failure -> Resolution.Failure(plan.message)
            is CudaGdbRemoteCommand.Plan.Ready -> {
                val title = "cuda-gdb: attach PID $parsedPid @ $host"
                val header = "Plugin SSH backend (${ToolchainPresentation.displayName(resolved.profile)}) · " +
                    "host $host · working directory ${plan.remoteDirectory ?: "ssh login directory"} · " +
                    "no file transfer · attach to PID $parsedPid"
                Resolution.Ready(
                    CudaGdbLaunchRequest(
                        command = plan.commandLine,
                        workDirectory = null,
                        title = title,
                        mapper = resolved.mapper,
                        header = header
                    ),
                    plan.remoteCommand
                )
            }
        }
    }
}

internal object CudaGdbRunMessages {
    const val CLION_REMOTE_REFUSAL: String =
        "The active CLion toolchain is remote and CLion's deployment API cannot host an interactive " +
            "cuda-gdb session. Select a Local or Plugin SSH (shared filesystem) toolchain, or use the " +
            "terminal cuda-gdb actions with a supported backend."

    fun missingHost(resolved: ResolvedToolchain): String =
        "Set the host for toolchain \"${ToolchainPresentation.displayName(resolved.profile)}\" in " +
            "Settings | Tools | GPU Dev Accelerator."

    fun missingCudaGdb(host: String?): String = if (host == null) {
        "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in the run configuration."
    } else {
        "Install the CUDA Toolkit on '$host' so a non-interactive SSH shell can run cuda-gdb, " +
            "or set its path in the run configuration."
    }
}
