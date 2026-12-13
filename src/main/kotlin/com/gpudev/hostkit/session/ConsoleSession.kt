/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.session

import com.gpudev.hostkit.remote.PathMapper
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PtyCommandLine
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.io.File

/**
 * Everything about one interactive console tab except the project: the argv, its working directory,
 * the tab title and the optional source filter/header. Grouped so [ConsoleSession.launch] takes one
 * value.
 */
internal data class ConsoleLaunchRequest(
    val command: List<String>,
    val workDirectory: File?,
    val title: String,
    val mapper: PathMapper? = null,
    val header: String? = null
)

/**
 * Launches an interactive session (a debugger, a shell, any tty-hungry CLI) in a Run tab.
 *
 * A dedicated `RunContentDescriptor` is used instead of a run configuration on purpose: the plugin
 * deliberately ships no ProgramRunner, and the descriptor already gives the console a stop button
 * plus a closable tab without any run-configuration model.
 *
 * The session is interactive, so no tool timeout is applied and the process is never captured:
 * output streams into an attached console, input flows back to the PTY the user types into the
 * console editor.
 */
internal object ConsoleSession {

    private val LOG = Logger.getInstance(ConsoleSession::class.java)

    private const val EXECUTOR_UNAVAILABLE =
        "The Run executor is unavailable, so the session console cannot be shown"

    /** Starts the session; returns a user-facing error message on failure, or `null` on success. */
    fun launch(project: Project, request: ConsoleLaunchRequest): String? {
        val command = request.command
        if (command.isEmpty()) return "The session command is empty"

        val console = ConsoleTab.create(project) { path -> request.mapper?.toLocal(path) ?: path }
        val handler = try {
            createHandler(command, request.workDirectory)
        } catch (e: Exception) {
            Disposer.dispose(console)
            LOG.warn("Could not start the session: ${command.joinToString(" ")}", e)
            return e.localizedMessage ?: "Could not start the session"
        }

        if (request.header != null) console.print("${request.header}\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        console.print("${command.joinToString(" ")}\n\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        console.attachToProcess(handler)
        ProcessTerminatedListener.attach(handler)

        val error = ConsoleTab.show(project, request.title, console, handler, EXECUTOR_UNAVAILABLE)
        if (error != null) {
            handler.destroyProcess()
            return error
        }
        handler.startNotify()
        return null
    }

    private fun createHandler(command: List<String>, workDirectory: File?): ProcessHandler {
        val directory = workDirectory?.takeIf { it.isDirectory }
        try {
            return ColoredProcessHandler(ptyCommandLine(command, directory))
        } catch (e: ExecutionException) {
            // PTY support can be missing (e.g. Windows without ConPTY); a plain pipe still works.
            LOG.warn("PTY launch failed for the session; falling back to a plain pipe", e)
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
