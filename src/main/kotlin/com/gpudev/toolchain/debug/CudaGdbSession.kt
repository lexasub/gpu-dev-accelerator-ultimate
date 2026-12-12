/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PtyCommandLine
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.RunContentManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.io.File
import com.gpudev.toolchain.exec.PathMapper
import com.gpudev.ui.console.GpuSourceLineFilter

/**
 * Everything about one cuda-gdb tab except the project: the argv, its working directory, the tab
 * title and the optional source filter/header. Grouped so [CudaGdbSession.launch] takes one value.
 */
internal data class CudaGdbLaunchRequest(
    val command: List<String>,
    val workDirectory: File?,
    val title: String,
    val mapper: PathMapper? = null,
    val header: String? = null
)

/**
 * Launches an interactive cuda-gdb session in a Run tool-window tab.
 *
 * A dedicated `RunContentDescriptor` is used instead of a run configuration on purpose: the plugin
 * deliberately ships no ProgramRunner, and the descriptor already gives the console a stop button
 * plus a closable tab without any run-configuration model.
 *
 * The session is interactive, so the configured `toolTimeoutSeconds` timeout is not applied and the
 * process is never captured: output streams into an attached [ConsoleView], input flows back to the
 * PTY the user types into the console editor.
 */
internal object CudaGdbSession {

    private val LOG = Logger.getInstance(CudaGdbSession::class.java)

    /** Starts the session; returns a user-facing error message on failure, or `null` on success. */
    fun launch(project: Project, request: CudaGdbLaunchRequest): String? {
        val command = request.command
        if (command.isEmpty()) return "cuda-gdb command is empty"

        val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).let { builder ->
            builder.addFilter(GpuSourceLineFilter(project, request.mapper))
            builder.console
        }
        val handler = try {
            createHandler(command, request.workDirectory)
        } catch (e: Exception) {
            Disposer.dispose(console)
            LOG.warn("Could not start cuda-gdb: ${command.joinToString(" ")}", e)
            return e.localizedMessage ?: "Could not start cuda-gdb"
        }

        if (request.header != null) console.print("${request.header}\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        console.print("${command.joinToString(" ")}\n\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        console.attachToProcess(handler)
        ProcessTerminatedListener.attach(handler)

        val descriptor = RunContentDescriptor(console, handler, console.component, request.title)
        Disposer.register(descriptor, console)
        // Closing the tab must not leave a cuda-gdb process (and the GPU it holds) behind.
        Disposer.register(descriptor, Disposable { handler.destroyProcess() })
        val executor = ExecutorRegistry.getInstance().getExecutorById(DefaultRunExecutor.EXECUTOR_ID)
        if (executor == null) {
            handler.destroyProcess()
            Disposer.dispose(descriptor)
            return "The Run executor is unavailable, so the cuda-gdb console cannot be shown"
        }
        RunContentManager.getInstance(project).showRunContent(executor, descriptor)
        handler.startNotify()
        return null
    }

    private fun createHandler(command: List<String>, workDirectory: File?): ProcessHandler {
        val directory = workDirectory?.takeIf { it.isDirectory }
        try {
            return ColoredProcessHandler(ptyCommandLine(command, directory))
        } catch (e: ExecutionException) {
            // PTY support can be missing (e.g. Windows without ConPTY); a plain pipe still works.
            LOG.warn("PTY launch failed for cuda-gdb; falling back to a plain pipe", e)
            return ColoredProcessHandler(generalCommandLine(command, directory))
        }
    }

    private fun ptyCommandLine(command: List<String>, workDirectory: File?): GeneralCommandLine =
        PtyCommandLine(command).apply {
            workDirectory?.let { this.workDirectory = it }
            charset = Charsets.UTF_8
        }

    private fun generalCommandLine(command: List<String>, workDirectory: File?): GeneralCommandLine =
        GeneralCommandLine(command).apply {
            workDirectory?.let { this.workDirectory = it }
            charset = Charsets.UTF_8
        }
}
