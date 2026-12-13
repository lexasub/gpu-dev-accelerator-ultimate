/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.hostkit.session.ConsoleRun
import com.gpudev.hostkit.session.ConsoleRunHooks
import com.gpudev.hostkit.session.ConsoleRunRequest
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.exec.ExecutedCommandReporter
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.project.Project

/** A local run's first-hand data: the captured result plus whether a user stop ended it. */
internal data class ProfilerLocalExecution(val result: ToolResult, val canceled: Boolean)

/**
 * Runs one profiler session locally with a live console.
 *
 * The streaming itself lives in [ConsoleRun]; this class only supplies the profiler-specific
 * inputs: the active profile's environment and timeout, the console prologue with its cancel link,
 * the path translation and the history entry written when the run finishes.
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
    private var run: ConsoleRun? = null

    @Volatile
    private var cancelRequested = false

    /** Stops the profiler process tree; safe from the EDT and from the console hyperlink. */
    fun cancel() {
        cancelRequested = true
        run?.cancel()
    }

    fun execute(): ProfilerLocalExecution {
        if (cancelRequested) return ProfilerLocalExecution(ToolResult(-1, "", "", false), canceled = true)

        val profile = ToolchainResolver.resolve(project).profile
        val environment = invocation.environment + profile.environment
        val timeoutMs = (profile.toolTimeoutSeconds * 1000L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

        val consoleRun = ConsoleRun(
            project = project,
            request = ConsoleRunRequest(
                command = invocation.command,
                workDirectory = invocation.workDir,
                environment = environment,
                timeoutMs = timeoutMs,
                title = title,
                hooks = ConsoleRunHooks(
                    localPath = { path -> runCatching { GpuToolchain.localPath(project, path) }.getOrNull() },
                    prologue = ::printPrologue,
                    onFinished = { result ->
                        ExecutedCommandReporter.record(project, actionId, invocation.command, result)
                    }
                )
            )
        )
        run = consoleRun
        if (cancelRequested) consoleRun.cancel()

        val outcome = consoleRun.execute()
        return ProfilerLocalExecution(outcome.result, outcome.canceled)
    }

    private fun printPrologue(console: ConsoleView) {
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
    }

    /** Stops the run from the console hyperlink, on the EDT, without touching the tab model. */
    private inner class CancelHyperlink : HyperlinkInfo {
        override fun navigate(project: Project) = cancel()
    }
}
