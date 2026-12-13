/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.ssh

import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.gpudev.toolchain.debug.CudaGdbAttachCommand
import com.gpudev.toolchain.debug.CudaGdbCommandBuilder
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.gpudev.hostkit.remote.PathMapper
import com.gpudev.hostkit.remote.SshCommandLine
import com.gpudev.toolchain.exec.asRemoteTarget

/**
 * Builds the local `ssh` invocation that runs an interactive cuda-gdb on the plugin SSH host.
 *
 * Every input is a local path, exactly as the user sees it in the IDE. The executable, the working
 * directory and unambiguous path-like program arguments are translated to the host's view with the
 * active profile's [PathMapper]; arbitrary arguments are never rewritten. Nothing is transferred:
 * the shared filesystem is expected to expose the same files at the mapped paths, so a missing
 * binary fails inside the remote shell and its error stays visible in the console.
 *
 * Pure by design: no process is started and no host is contacted, so the whole command shape is
 * unit-testable without a server.
 */
internal object CudaGdbRemoteCommand {

    private const val DEFAULT_SSH_EXECUTABLE = "ssh"

    /** Requests a remote pseudo-terminal; without it gdb prompts and line editing would not work. */
    private const val INTERACTIVE_TTY = "-tt"

    private const val NO_HOST_MESSAGE =
        "The active plugin SSH toolchain has no host; set it in Settings | Tools | GPU Dev Accelerator"

    private fun missingGdbMessage(host: String): String =
        "cuda-gdb was not found; install the CUDA Toolkit on '$host' so a non-interactive SSH " +
            "shell can run it, or set its path in the toolchain profile"

    sealed class Plan {
        data class Ready(
            /** Local argv: `ssh -tt [options] <target> '<remote command>'`. */
            val commandLine: List<String>,
            /** The shell command executed on the host, for display and diagnostics. */
            val remoteCommand: String,
            /**
             * Executable path as the host sees it, or `null` for an attach session — attach has no
             * executable, only a PID.
             */
            val remoteExecutable: String?,
            /** `cd` directory on the host, or `null` for the ssh login directory. */
            val remoteDirectory: String?
        ) : Plan()

        data class Failure(val message: String) : Plan()
    }

    @Suppress("LongParameterList")
    fun plan(
        remote: ToolchainRemoteSettings,
        mapper: PathMapper,
        gdb: String,
        extraArguments: String,
        executable: String,
        programArguments: String,
        workDirectory: String?,
        sshExecutable: String = DEFAULT_SSH_EXECUTABLE,
        presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
    ): Plan {
        val host = remote.host.trim()
        val invalid = validate(host, executable, gdb)
        if (invalid != null) return invalid

        val remoteExecutable = mapAbsolute(mapper, executable) ?: return unmapped(executable, host)
        val remoteGdb = mapAbsolute(mapper, gdb) ?: return unmapped(gdb, host)
        val localDirectory = workDirectory?.trim()?.takeIf { it.isNotEmpty() }
        val remoteDirectory = localDirectory?.let { directory ->
            mapAbsolute(mapper, directory) ?: return unmapped(directory, host)
        }
        val effectiveDirectory = SshCommandLine.workDirectory(remoteDirectory, remote.target)

        val tokens = CudaGdbCommandBuilder.build(
            gdb = remoteGdb,
            extraArguments = extraArguments,
            executable = remoteExecutable,
            programArguments = CudaGdbCommandBuilder.parse(programArguments).map {
                mapProgramArgument(mapper, it)
            },
            presets = presets
        )
        return ready(remote, sshExecutable, tokens, effectiveDirectory, remoteExecutable)
    }

    /** First missing input that makes the whole plan impossible, or `null` when all are present. */
    private fun validate(host: String, executable: String, gdb: String): Plan.Failure? = when {
        host.isBlank() -> Plan.Failure(NO_HOST_MESSAGE)
        executable.isBlank() -> Plan.Failure("Choose the CUDA executable to debug")
        gdb.isBlank() -> Plan.Failure(missingGdbMessage(host))
        else -> null
    }

    /**
     * Plans an interactive attach to an existing PID. There is no executable and no program
     * argument to map: the remote shell only needs cuda-gdb, the PID and the profile's working
     * root. A per-session directory is deliberately not accepted — attach should not depend on a
     * local path, and nothing is transferred.
     */
    @Suppress("LongParameterList")
    fun planAttach(
        remote: ToolchainRemoteSettings,
        mapper: PathMapper,
        gdb: String,
        extraArguments: String,
        pid: Long,
        quiet: Boolean = false,
        presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
    ): Plan {
        val host = remote.host.trim()
        if (host.isBlank()) return Plan.Failure(NO_HOST_MESSAGE)
        if (gdb.isBlank()) return Plan.Failure(missingGdbMessage(host))
        if (pid !in 1..CudaGdbAttachCommand.MAX_PID) {
            return Plan.Failure("PID must be a whole number in 1..${CudaGdbAttachCommand.MAX_PID}")
        }

        val remoteGdb = mapAbsolute(mapper, gdb) ?: return unmapped(gdb, host)
        val effectiveDirectory = SshCommandLine.workDirectory(null, remote.target)
        val tokens = CudaGdbAttachCommand.build(remoteGdb, extraArguments, pid, quiet, presets)
        return ready(remote, DEFAULT_SSH_EXECUTABLE, tokens, effectiveDirectory, remoteExecutable = null)
    }

    private fun ready(
        remote: ToolchainRemoteSettings,
        sshExecutable: String,
        tokens: List<String>,
        effectiveDirectory: String?,
        remoteExecutable: String?
    ): Plan {
        val remoteCommand = SshCommandLine.remoteCommand(tokens, effectiveDirectory)
        val connection = try {
            SshCommandLine.connectionArgs(remote.asRemoteTarget(), sshExecutable)
        } catch (e: IllegalArgumentException) {
            return Plan.Failure(e.message ?: "Invalid SSH settings in the toolchain profile")
        }
        // Options must precede the destination; `-tt` belongs with them, not with the remote command.
        val commandLine = connection.take(1) + INTERACTIVE_TTY + connection.drop(1) + remoteCommand
        return Plan.Ready(commandLine, remoteCommand, remoteExecutable, effectiveDirectory)
    }

    /**
     * Maps an absolute path (`/opt/cuda/bin/cuda-gdb`, `C:/ws/app`) and leaves a bare command name,
     * a relative path or a `~`-path untouched so the remote shell resolves it. Returns `null` only
     * when the path is absolute but the active mapping cannot translate it.
     */
    private fun mapAbsolute(mapper: PathMapper, path: String): String? =
        if (isAbsolutePath(path)) mapper.toRemote(path) else path

    /**
     * Rewrites program arguments only when they unambiguously are absolute paths that the mapping
     * covers. An argument outside the mapped tree is kept verbatim: it may be a plain string, and a
     * wrong path must not be invented for the inferior.
     */
    private fun mapProgramArgument(mapper: PathMapper, argument: String): String =
        if (isAbsolutePath(argument)) mapper.toRemote(argument) ?: argument else argument

    private fun isAbsolutePath(value: String): Boolean {
        if (value.startsWith("/")) return true
        return value.length >= 3 && value[1] == ':' && value[0].isLetter() &&
            (value[2] == '/' || value[2] == '\\')
    }

    private fun unmapped(path: String, host: String): Plan.Failure =
        Plan.Failure(
            "No shared-filesystem path mapping for '$path' on '$host'; check this toolchain's " +
                "local and remote roots in Settings | Tools | GPU Dev Accelerator"
        )
}
