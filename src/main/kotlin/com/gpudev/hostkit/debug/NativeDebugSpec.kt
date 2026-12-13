/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.debug

import com.gpudev.hostkit.launch.LaunchPlan
import com.gpudev.hostkit.launch.LaunchTarget
import com.gpudev.hostkit.remote.PathMapper
import com.gpudev.hostkit.remote.SshCommandLine
import com.gpudev.hostkit.session.ConsoleLaunchRequest
import java.io.File

/**
 * Pure, IDE-free description of one CPU-side native debugger launch (Vulkan/generic executable).
 *
 * Keeps the Vulkan debug workflow NVIDIA/AMD-neutral: it launches the application under gdb/lldb
 * for CPU-side debugging. GPU shader stepping is intentionally out of scope and belongs to external
 * vendor tools (Nsight Graphics / RenderDoc / AMD RGP) exposed by the caller.
 *
 * The caller says *where* the launch runs through [LaunchTarget], so this component never learns
 * about the application's toolchain settings, CLion or its profile model.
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
            val request: ConsoleLaunchRequest,
            val commandDisplay: String
        ) : Resolution()

        data class Failure(val message: String) : Resolution()
    }

    fun resolve(target: LaunchTarget): Resolution {
        val exe = executable.trim()
        if (exe.isEmpty()) return Resolution.Failure("Choose the executable to debug")
        val debugger = NativeDebuggerResolver.resolve(debuggerPath, kind)
        return when (target) {
            LaunchTarget.Local -> resolveLocal(debugger, exe)
            is LaunchTarget.SharedFilesystem -> resolveRemote(target, debugger, exe)
            is LaunchTarget.Unsupported -> Resolution.Failure(target.reason)
        }
    }

    private fun resolveLocal(debugger: String, exe: String): Resolution {
        val command = NativeDebugCommandBuilder.build(kind, debugger, extraArguments, exe, programArguments)
        val workDirectory = workingDirectory.trim().takeIf { it.isNotEmpty() }?.let(::File) ?: File(exe).parentFile
        val title = "${kind.displayName}: ${File(exe).name}"
        return Resolution.Ready(
            ConsoleLaunchRequest(command, workDirectory, title),
            command.joinToString(" ")
        )
    }

    private fun resolveRemote(target: LaunchTarget.SharedFilesystem, debugger: String, exe: String): Resolution {
        val host = target.remote.host.trim()
        val mapper = target.mapper
        val localDirectory = workingDirectory.trim().takeIf { it.isNotEmpty() } ?: File(exe).parent
        val remoteExecutable = mapAbsolute(mapper, exe)
        val remoteDebugger = mapAbsolute(mapper, debugger)
        val remoteDirectory = localDirectory?.let { mapAbsolute(mapper, it) }
        val mappingFailure = when {
            host.isEmpty() -> Resolution.Failure(
                "Set the host for toolchain \"${target.displayName}\" in " +
                    "Settings | Tools | GPU Dev Accelerator."
            )
            remoteExecutable == null -> unmapped(exe, host)
            remoteDebugger == null -> unmapped(debugger, host)
            localDirectory != null && remoteDirectory == null -> unmapped(localDirectory, host)
            else -> null
        }
        if (mappingFailure != null) return mappingFailure

        val effectiveDirectory = SshCommandLine.workDirectory(remoteDirectory, target.remote.workingRoot)
        val tokens = NativeDebugCommandBuilder.build(
            kind = kind,
            debugger = remoteDebugger!!,
            extraArguments = extraArguments,
            executable = remoteExecutable!!,
            programArguments = programArguments.map { mapProgramArgument(mapper, it) }
        )
        val plan = try {
            LaunchPlan.overSsh(target.remote, tokens, remoteDirectory)
        } catch (e: IllegalArgumentException) {
            return Resolution.Failure(e.message ?: "Invalid SSH settings in the toolchain profile")
        }
        val title = "${kind.displayName}: ${File(remoteExecutable).name} @ $host"
        val header = "Plugin SSH backend (${target.displayName}) · " +
            "host $host · working directory ${effectiveDirectory ?: "ssh login directory"} · no file transfer"
        return Resolution.Ready(
            ConsoleLaunchRequest(plan.command, plan.workDirectory, title, mapper = mapper, header = header),
            plan.display
        )
    }

    companion object {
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
