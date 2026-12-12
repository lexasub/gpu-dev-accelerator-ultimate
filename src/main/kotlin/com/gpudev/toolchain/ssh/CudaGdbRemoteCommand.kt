/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.ssh

import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.gpudev.toolchain.debug.CudaGdbCommandBuilder
import com.gpudev.toolchain.exec.PathMapper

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

    sealed class Plan {
        data class Ready(
            /** Local argv: `ssh -tt [options] <target> '<remote command>'`. */
            val commandLine: List<String>,
            /** The shell command executed on the host, for display and diagnostics. */
            val remoteCommand: String,
            /** Executable path as the host sees it. */
            val remoteExecutable: String,
            /** `cd` directory on the host, or `null` for the ssh login directory. */
            val remoteDirectory: String?
        ) : Plan()

        data class Failure(val message: String) : Plan()
    }

    fun plan(
        remote: ToolchainRemoteSettings,
        mapper: PathMapper,
        gdb: String,
        extraArguments: String,
        executable: String,
        programArguments: String,
        workDirectory: String?,
        sshExecutable: String = DEFAULT_SSH_EXECUTABLE
    ): Plan {
        val host = remote.host.trim()
        if (host.isBlank()) {
            return Plan.Failure(
                "The active plugin SSH toolchain has no host; set it in Settings | Tools | GPU Dev Accelerator"
            )
        }
        if (executable.isBlank()) return Plan.Failure("Choose the CUDA executable to debug")
        if (gdb.isBlank()) {
            return Plan.Failure(
                "cuda-gdb was not found; install the CUDA Toolkit on '$host' so a non-interactive SSH " +
                    "shell can run it, or set its path in the toolchain profile"
            )
        }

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
            }
        )
        val remoteCommand = SshCommandLine.remoteCommand(tokens, effectiveDirectory)
        val connection = try {
            SshCommandLine.connectionArgs(remote, sshExecutable)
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
