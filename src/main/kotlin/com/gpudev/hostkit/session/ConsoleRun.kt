/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.session

import com.gpudev.hostkit.remote.EnvironmentVariables
import com.gpudev.hostkit.remote.ExecutedCommandLine
import com.gpudev.hostkit.remote.LocalCommandLine
import com.gpudev.hostkit.remote.ToolResult
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import java.io.File

/** A finished streamed run: the captured result plus whether the user stopped it. */
internal data class ConsoleRunResult(val result: ToolResult, val canceled: Boolean)

/**
 * Application hooks of one streamed run: how printed paths are translated, what the tab shows
 * before the output, and who is told once the run finished.
 */
internal data class ConsoleRunHooks(
    /** Translates a printed path to the IDE filesystem; the identity keeps it untouched. */
    val localPath: (String) -> String? = { it },
    /** Writes the tab header before the process output; runs on the EDT. */
    val prologue: (ConsoleView) -> Unit = {},
    /** Receives the captured result once the run finished; used for history and reporting. */
    val onFinished: (ToolResult) -> Unit = {}
)

/** Everything one local streamed run needs, apart from the project that owns the tab. */
internal data class ConsoleRunRequest(
    val command: List<String>,
    val workDirectory: File? = null,
    val environment: List<String> = emptyList(),
    val timeoutMs: Int,
    val title: String,
    val hooks: ConsoleRunHooks = ConsoleRunHooks()
)

/**
 * Runs one command locally with a live console, capturing the same result a batch run would give.
 *
 * The process handler is attached to a normal Run tool-window tab via [ConsoleTab], so the tab
 * supplies the Stop button, the console renders ANSI output, and closing the tab disposes the
 * process tree. Output is also accumulated so the completed run can be classified with the same
 * stdout/stderr split as a captured remote run.
 *
 * Everything application-specific is a parameter: the argv, its environment, the timeout, the
 * console header and the path translation. That is what makes this the streaming half of the
 * remote story rather than one profiler's launcher.
 */
internal class ConsoleRun(
    private val project: Project,
    private val request: ConsoleRunRequest
) {

    @Volatile
    private var handler: CancelAwareProcessHandler? = null

    @Volatile
    private var cancelRequested = false

    /** Stops the process tree; safe from the EDT and from a console hyperlink. */
    fun cancel() {
        cancelRequested = true
        handler?.destroyProcess()
    }

    fun execute(): ConsoleRunResult {
        if (cancelRequested) return ConsoleRunResult(ToolResult(-1, "", "", false), canceled = true)

        val executed = LocalCommandLine.describe(request.command, request.workDirectory, request.environment)
        val processHandler = try {
            createHandler()
        } catch (e: Exception) {
            val message = e.localizedMessage ?: "Failed to start ${request.command.firstOrNull()}"
            return ConsoleRunResult(ToolResult(-1, "", message, false, executed), canceled = false)
        }
        handler = processHandler
        if (cancelRequested) processHandler.destroyProcess()

        val output = SessionOutputSink()
        processHandler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                output.append(event.text, SessionOutputSink.streamOf(outputType))
            }
        })

        val consoleError = showConsole(processHandler)
        if (consoleError != null) {
            processHandler.destroyProcess()
            LOG.warn("Could not open the console tab: $consoleError")
            return ConsoleRunResult(
                ToolResult(-1, output.stdoutText(), consoleError, false, executed),
                canceled = false
            )
        }

        processHandler.startNotify()
        return awaitCompletion(processHandler, output, executed)
    }

    private fun awaitCompletion(
        processHandler: CancelAwareProcessHandler,
        output: SessionOutputSink,
        executed: ExecutedCommandLine
    ): ConsoleRunResult {
        val finished = processHandler.waitFor(request.timeoutMs.toLong())
        var timedOut = false
        if (!finished) {
            timedOut = true
            processHandler.destroyProcess()
            processHandler.waitFor(KILL_GRACE_MS)
        }
        val result = ToolResult(
            exitCode = processHandler.exitCode ?: -1,
            stdout = output.stdoutText(),
            stderr = output.stderrText(),
            timedOut = timedOut,
            executedCommand = executed
        )
        request.hooks.onFinished(result)
        val canceled = processHandler.cancelRequested && !timedOut
        return ConsoleRunResult(result, canceled)
    }

    private fun createHandler(): CancelAwareProcessHandler {
        val variables = EnvironmentVariables.parse(request.environment)
        val commandLine = GeneralCommandLine(request.command).apply {
            request.workDirectory?.let { this.workDirectory = it }
            variables.forEach { withEnvironment(it.name, it.value) }
            charset = Charsets.UTF_8
        }
        return CancelAwareProcessHandler(commandLine).apply {
            setShouldDestroyProcessRecursively(true)
        }
    }

    /**
     * Creates the Run tab on the EDT and attaches the handler there. The process already exists;
     * waiting and output accumulation stay on the background task.
     */
    private fun showConsole(processHandler: ProcessHandler): String? {
        var error: String? = null
        try {
            ApplicationManager.getApplication().invokeAndWait {
                try {
                    val console = ConsoleTab.create(project, request.hooks.localPath)
                    request.hooks.prologue(console)
                    console.attachToProcess(processHandler)
                    ProcessTerminatedListener.attach(processHandler)
                    error = ConsoleTab.show(project, request.title, console, processHandler, EXECUTOR_UNAVAILABLE)
                } catch (e: Exception) {
                    error = e.localizedMessage ?: "Could not open the console tab"
                }
            }
        } catch (e: Exception) {
            error = e.localizedMessage ?: "Could not open the console tab"
        }
        return error
    }

    /** Marks user-initiated destruction so a stopped run is reported as cancelled, not failed. */
    private class CancelAwareProcessHandler(commandLine: GeneralCommandLine) : ColoredProcessHandler(commandLine) {
        @Volatile
        var cancelRequested: Boolean = false
            private set

        override fun destroyProcess() {
            cancelRequested = true
            super.destroyProcess()
        }

        override fun killProcess() {
            cancelRequested = true
            super.killProcess()
        }

        override fun destroyProcessGracefully(): Boolean {
            cancelRequested = true
            return super.destroyProcessGracefully()
        }
    }

    private companion object {
        val LOG = Logger.getInstance(ConsoleRun::class.java)
        const val KILL_GRACE_MS = 5_000L
        const val EXECUTOR_UNAVAILABLE =
            "The Run executor is unavailable, so the console cannot be shown"
    }
}
