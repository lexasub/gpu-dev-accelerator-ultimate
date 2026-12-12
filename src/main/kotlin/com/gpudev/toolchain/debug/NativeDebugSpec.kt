/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.gpudev.toolchain.ssh.SshCommandLine
import com.gpudev.toolchain.exec.PathMapper
import java.io.File

/**
 * Pure, IDE-free description of one CPU-side native debugger launch (Vulkan/generic executable).
 *
 * Keeps the Vulkan debug workflow NVIDIA/AMD-neutral: it launches the application under gdb/lldb
 * for CPU-side debugging. GPU shader stepping is intentionally out of scope and belongs to external
 * vendor tools (Nsight Graphics / RenderDoc / AMD RGP) exposed via [com.gpudev.vulkan.tools].
 */
internal data class NativeDebugSpec(
    val kind: NativeDebuggerKind = NativeDebuggerKind.preferred(),
    val debuggerPath: String = "",
    val extraArguments: String = "",
    val executable: String = "",
    val programArguments: List<String> = emptyList(),
    val workingDirectory: String = ""
) {

    sealed class Resolution {
        data class Ready(
            val request: CudaGdbLaunchRequest,
            val commandDisplay: String
        ) : Resolution()

        data class Failure(val message: String) : Resolution()
    }

    fun resolve(resolved: ResolvedToolchain): Resolution {
        val exe = executable.trim()
        if (exe.isEmpty()) return Resolution.Failure("Choose the executable to debug")
        val debugger = NativeDebuggerResolver.resolve(debuggerPath, kind)
        return when (resolved.profile.kind) {
            ToolchainKind.LOCAL -> resolveLocal(debugger, exe)
            ToolchainKind.PLUGIN_SSH_SHARED_FS -> resolveRemote(resolved, debugger, exe)
            ToolchainKind.CLION_SSH_DEFAULT -> Resolution.Failure(CLION_REMOTE_REFUSAL)
        }
    }

    private fun resolveLocal(debugger: String, exe: String): Resolution {
        val command = NativeDebugCommandBuilder.build(kind, debugger, extraArguments, exe, programArguments)
        val workDirectory = workingDirectory.trim().takeIf { it.isNotEmpty() }?.let(::File) ?: File(exe).parentFile
        val title = "${kind.displayName}: ${File(exe).name}"
        return Resolution.Ready(CudaGdbLaunchRequest(command, workDirectory, title), command.joinToString(" "))
    }

    private fun resolveRemote(resolved: ResolvedToolchain, debugger: String, exe: String): Resolution {
        val host = resolved.profile.remote.host.trim()
        val remote = resolved.profile.remote
        val mapper = resolved.mapper
        val localDirectory = workingDirectory.trim().takeIf { it.isNotEmpty() } ?: File(exe).parent
        val remoteExecutable = mapAbsolute(mapper, exe)
        val remoteDebugger = mapAbsolute(mapper, debugger)
        val remoteDirectory = localDirectory?.let { mapAbsolute(mapper, it) }
        val mappingFailure = when {
            host.isEmpty() -> Resolution.Failure(
                "Set the host for toolchain \"${ToolchainPresentation.displayName(resolved.profile)}\" in " +
                    "Settings | Tools | GPU Dev Accelerator."
            )
            remoteExecutable == null -> unmapped(exe, host)
            remoteDebugger == null -> unmapped(debugger, host)
            localDirectory != null && remoteDirectory == null -> unmapped(localDirectory, host)
            else -> null
        }
        if (mappingFailure != null) return mappingFailure

        val effectiveDirectory = SshCommandLine.workDirectory(remoteDirectory, remote.target)
        val tokens = NativeDebugCommandBuilder.build(
            kind = kind,
            debugger = remoteDebugger!!,
            extraArguments = extraArguments,
            executable = remoteExecutable!!,
            programArguments = programArguments.map { mapProgramArgument(mapper, it) }
        )
        val remoteCommand = SshCommandLine.remoteCommand(tokens, effectiveDirectory)
        val connection = try {
            SshCommandLine.connectionArgs(remote, DEFAULT_SSH_EXECUTABLE)
        } catch (e: IllegalArgumentException) {
            return Resolution.Failure(e.message ?: "Invalid SSH settings in the toolchain profile")
        }
        val commandLine = connection.take(1) + INTERACTIVE_TTY + connection.drop(1) + remoteCommand
        val title = "${kind.displayName}: ${File(remoteExecutable).name} @ $host"
        val header = "Plugin SSH backend (${ToolchainPresentation.displayName(resolved.profile)}) · " +
            "host $host · working directory ${effectiveDirectory ?: "ssh login directory"} · no file transfer"
        return Resolution.Ready(
            CudaGdbLaunchRequest(commandLine, null, title, mapper = resolved.mapper, header = header),
            remoteCommand
        )
    }

    companion object {
        private const val DEFAULT_SSH_EXECUTABLE = "ssh"
        private const val INTERACTIVE_TTY = "-tt"

        const val CLION_REMOTE_REFUSAL: String =
            "The active CLion toolchain is remote and CLion's deployment API cannot host an interactive " +
                "debugger session. Select a Local or Plugin SSH (shared filesystem) toolchain."

        internal fun mapAbsolute(mapper: PathMapper, path: String): String? =
            if (isAbsolutePath(path)) mapper.toRemote(path) else path

        internal fun mapProgramArgument(mapper: PathMapper, argument: String): String =
            if (isAbsolutePath(argument)) mapper.toRemote(argument) ?: argument else argument

        internal fun isAbsolutePath(value: String): Boolean {
            if (value.startsWith("/")) return true
            return value.length >= 3 && value[1] == ':' && value[0].isLetter() &&
                (value[2] == '/' || value[2] == '\\')
        }

        private fun unmapped(path: String, host: String): Resolution.Failure =
            Resolution.Failure(
                "No shared-filesystem path mapping for '$path' on '$host'; check this toolchain's " +
                    "local and remote roots in Settings | Tools | GPU Dev Accelerator"
            )
    }
}
