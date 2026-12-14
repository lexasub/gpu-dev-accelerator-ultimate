/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.gpudev.toolchain.debug.CudaGdbLaunchRequest
import com.gpudev.hostkit.remote.PathMapper
import java.io.File

/** A cuda-gdb invocation rewritten for GDB/MI, or the reason it cannot be rewritten. */
internal sealed class CudaMiLaunchPlan {

    data class Ready(
        val argv: List<String>,
        val workDirectory: File?,
        val title: String,
        val mapper: PathMapper?,
        val header: String?
    ) : CudaMiLaunchPlan()

    data class Failure(val message: String) : CudaMiLaunchPlan()
}

/**
 * Converts an already-resolved [CudaGdbLaunchRequest] (from `CudaGdbRunSpec`) into an MI session.
 *
 * Command construction stays in one place: only `--interpreter=mi2` is injected, immediately after
 * the cuda-gdb executable. Local argv is a plain token list; the plugin SSH backend keeps the
 * remote shell command in the last token, so the flag is injected into that shell string instead.
 */
internal object CudaMiLaunchPlanner {

    private const val INTERPRETER_ARGUMENT = "--interpreter=mi2"

    private val SHELL_GDB_TOKEN = Regex(
        """'[^']*cuda-gdb[^']*'|"[^"]*cuda-gdb[^"]*"|[^\s;|&()<>]*cuda-gdb[^\s;|&()<>]*"""
    )

    private val CUDA_GDB_EXECUTABLE = Regex("""cuda-gdb(\.exe)?""")

    fun plan(request: CudaGdbLaunchRequest): CudaMiLaunchPlan {
        val argv = inject(request.command)
            ?: return CudaMiLaunchPlan.Failure(
                "Cannot start a cuda-gdb MI session: no cuda-gdb executable in the resolved command"
            )
        return CudaMiLaunchPlan.Ready(
            argv = argv,
            workDirectory = request.workDirectory,
            title = request.title,
            mapper = request.mapper,
            header = request.header
        )
    }

    /** Returns [command] with `--interpreter=mi2`, or `null` when no cuda-gdb token exists. */
    fun inject(command: List<String>): List<String>? {
        if (command.isEmpty()) return null
        if (command.any { it.contains(INTERPRETER_ARGUMENT) }) return command
        val localIndex = command.indexOfFirst(::isCudaGdbToken)
        if (localIndex >= 0) {
            return command.take(localIndex + 1) + INTERPRETER_ARGUMENT + command.drop(localIndex + 1)
        }
        val shellCommand = injectIntoShell(command.last()) ?: return null
        return command.dropLast(1) + shellCommand
    }

    private fun isCudaGdbToken(token: String): Boolean {
        val name = token.substringAfterLast('/').substringAfterLast('\\')
        return CUDA_GDB_EXECUTABLE.matches(name)
    }

    private fun injectIntoShell(shellCommand: String): String? {
        val match = SHELL_GDB_TOKEN.findAll(shellCommand).firstOrNull { isShellCudaGdbToken(it.value) } ?: return null
        val end = match.range.last + 1
        return shellCommand.substring(0, end) + " " + INTERPRETER_ARGUMENT + shellCommand.substring(end)
    }

    private fun isShellCudaGdbToken(token: String): Boolean {
        val unquoted = token.removeSurrounding("'", "'").removeSurrounding("\"", "\"")
        return isCudaGdbToken(unquoted)
    }
}
