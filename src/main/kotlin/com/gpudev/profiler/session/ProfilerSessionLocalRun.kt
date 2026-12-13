/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.exec.EnvironmentVariables
import com.gpudev.toolchain.exec.ExecutedCommandLine
import com.gpudev.toolchain.exec.ExecutedCommandReporter
import com.gpudev.toolchain.exec.LocalToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.ui.console.GpuSourceLineFilter
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.RunContentManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key

/** A local run's first-hand data: the captured result plus whether a user stop ended it. */
internal data class ProfilerLocalExecution(val result: ToolResult, val canceled: Boolean)

/**
 * Runs one profiler session locally with a live console.
 *
 * The process handler is attached to a normal Run tool-window tab, which is the established plugin
 * pattern (see `CudaGdbSession`): the tab supplies the Stop button, the console renders ANSI output,
 * and closing the tab disposes the process tree. Output is also accumulated so the completed run
 * can be classified with the same stdout/stderr split as a captured remote run.
 *
 * Only local runs stream. The remote adapters stage artifacts and run the tool through
 * `CapturingProcessHandler`; duplicating their mapping here just to stream SSH output would put
 * remote path handling in two places, so remote runs keep the printed-after-exit behaviour.
 */
internal class ProfilerSessionLocalRun(
    private val project: Project,
    private val invocation: ToolInvocation,
    private val title: String,
    private val actionId: String
) {
    @Volatile
    private var handler: ProfilerProcessHandler? = null

    @Volatile
    private var cancelRequested = false

    /** Stops the profiler process tree; safe from the EDT and from the console hyperlink. */
    fun cancel() {
        cancelRequested = true
        handler?.destroyProcess()
    }

    fun execute(): ProfilerLocalExecution {
        if (cancelRequested) return ProfilerLocalExecution(ToolResult(-1, "", "", false), canceled = true)

        val profile = ToolchainResolver.resolve(project).profile
        val environment = invocation.environment + profile.environment
        val timeoutMs = (profile.toolTimeoutSeconds * 1000L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        val executed = LocalToolExecutionAdapter()
            .describe(invocation.command, invocation.workDir, environment)

        val processHandler = try {
            createHandler(environment)
        } catch (e: Exception) {
            val message = e.localizedMessage ?: "Failed to start ${invocation.command.firstOrNull()}"
            return ProfilerLocalExecution(ToolResult(-1, "", message, false, executed), canceled = false)
        }
        handler = processHandler
        if (cancelRequested) processHandler.destroyProcess()

        val output = ProfilerSessionOutputSink()
        processHandler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                output.append(event.text, ProfilerSessionOutputSink.streamOf(outputType))
            }
        })

        val consoleError = showConsole(processHandler)
        if (consoleError != null) {
            processHandler.destroyProcess()
            LOG.warn("Could not open the profiling console: $consoleError")
            return ProfilerLocalExecution(
                ToolResult(-1, output.stdoutText(), consoleError, false, executed),
                canceled = false
            )
        }

        processHandler.startNotify()
        return awaitCompletion(processHandler, output, executed, timeoutMs)
    }

    private fun awaitCompletion(
        processHandler: ProfilerProcessHandler,
        output: ProfilerSessionOutputSink,
        executed: ExecutedCommandLine,
        timeoutMs: Int
    ): ProfilerLocalExecution {
        val finished = processHandler.waitFor(timeoutMs.toLong())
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
        ExecutedCommandReporter.record(project, actionId, invocation.command, result)
        val canceled = processHandler.cancelRequested && !timedOut
        return ProfilerLocalExecution(result, canceled)
    }

    private fun createHandler(environment: List<String>): ProfilerProcessHandler {
        val commandLine = GeneralCommandLine(invocation.command).apply {
            invocation.workDir?.let { workDirectory = it }
            EnvironmentVariables.parse(environment).forEach { withEnvironment(it.name, it.value) }
            charset = Charsets.UTF_8
        }
        return ProfilerProcessHandler(commandLine).apply {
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
                    val builder = TextConsoleBuilderFactory.getInstance().createBuilder(project)
                    builder.addFilter(GpuSourceLineFilter(project))
                    val console = builder.console
                    console.print(
                        "${ProfilerSessionCommand.renderForDisplay(invocation.command)}\n",
                        ConsoleViewContentType.SYSTEM_OUTPUT
                    )
                    console.print(
                        "Cancel with the Stop button in this tab or ",
                        ConsoleViewContentType.SYSTEM_OUTPUT
                    )
                    console.printHyperlink("stop the profiler", CancelHyperlink())
                    console.print(
                        "; a stopped run is not imported.\n\n",
                        ConsoleViewContentType.SYSTEM_OUTPUT
                    )
                    console.attachToProcess(processHandler)
                    ProcessTerminatedListener.attach(processHandler)

                    val descriptor = RunContentDescriptor(console, processHandler, console.component, title)
                    Disposer.register(descriptor, console)
                    Disposer.register(descriptor, Disposable { processHandler.destroyProcess() })
                    val executor = ExecutorRegistry.getInstance().getExecutorById(DefaultRunExecutor.EXECUTOR_ID)
                    if (executor == null) {
                        Disposer.dispose(descriptor)
                        error = "The Run executor is unavailable, so the profiling console cannot be shown"
                        return@invokeAndWait
                    }
                    RunContentManager.getInstance(project).showRunContent(executor, descriptor)
                } catch (e: Exception) {
                    error = e.localizedMessage ?: "Could not open the profiling console"
                }
            }
        } catch (e: Exception) {
            error = e.localizedMessage ?: "Could not open the profiling console"
        }
        return error
    }

    /** Stops the run from the console hyperlink, on the EDT, without touching the tab model. */
    private inner class CancelHyperlink : HyperlinkInfo {
        override fun navigate(project: Project) = cancel()
    }

    /** Marks user-initiated destruction so a stopped run is reported as cancelled, not failed. */
    private class ProfilerProcessHandler(commandLine: GeneralCommandLine) : ColoredProcessHandler(commandLine) {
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
        val LOG = Logger.getInstance(ProfilerSessionLocalRun::class.java)
        const val KILL_GRACE_MS = 5_000L
    }
}
