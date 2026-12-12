/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.debug.CudaGdbLaunchRequest
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PtyCommandLine
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.io.File

/**
 * Runs a cuda-gdb run configuration as an interactive terminal process in the Run console.
 *
 * This is the IC-232-compatible execution path (terminal/PTY backend). It is intentionally the
 * fallback/backend even if a richer debugger frontend is added later: the [CudaGdbRunSpec] is the
 * stable source of truth for what to launch.
 *
 * DAP extension point: a future DebugRunner can resolve the same [CudaGdbRunSpec] and start a
 * DAP/MI-capable debugger session instead of this PTY-backed CommandLineState.
 */
internal class CudaGdbCommandLineState(
    environment: ExecutionEnvironment,
    private val project: Project,
    private val spec: CudaGdbRunSpec
) : CommandLineState(environment) {

    private companion object {
        private val LOG = Logger.getInstance(CudaGdbCommandLineState::class.java)
    }

    override fun startProcess(): OSProcessHandler {
        val request = resolveRequest()
        val command = request.command
        if (command.isEmpty()) throw ExecutionException("cuda-gdb command is empty")

        val handler = try {
            ColoredProcessHandler(ptyCommandLine(request))
        } catch (e: ExecutionException) {
            // PTY support can be missing (e.g. Windows without ConPTY); a plain pipe still works.
            LOG.warn("PTY launch failed for cuda-gdb run configuration; falling back to a plain pipe", e)
            ColoredProcessHandler(generalCommandLine(request))
        }
        ProcessTerminatedListener.attach(handler)
        return handler
    }

    private fun resolveRequest(): CudaGdbLaunchRequest {
        val resolved = ToolchainResolver.resolve(project)
        val gdb = GpuToolchain.cudaGdb(project)
        val ready = when (val resolution = spec.resolve(resolved, gdb)) {
            is CudaGdbRunSpec.Resolution.Failure -> throw ExecutionException(resolution.message)
            is CudaGdbRunSpec.Resolution.Ready -> resolution
        }
        return applyProjectFallback(ready.request)
    }

    private fun applyProjectFallback(request: CudaGdbLaunchRequest): CudaGdbLaunchRequest {
        if (request.workDirectory != null) return request
        val isLocalAttach = request.command.contains("-p") && request.command.firstOrNull() != "ssh"
        if (!isLocalAttach) return request
        val base = project.basePath?.let(::File)?.takeIf { it.isDirectory } ?: return request
        return request.copy(workDirectory = base)
    }

    private fun ptyCommandLine(request: CudaGdbLaunchRequest): GeneralCommandLine =
        PtyCommandLine(request.command).apply {
            request.workDirectory?.let { workDirectory = it }
            charset = Charsets.UTF_8
        }

    private fun generalCommandLine(request: CudaGdbLaunchRequest): GeneralCommandLine =
        GeneralCommandLine(request.command).apply {
            request.workDirectory?.let { workDirectory = it }
            charset = Charsets.UTF_8
        }
}
