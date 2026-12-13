/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.ExecutedCommand
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.hostkit.remote.ToolResult

/**
 * Records every finished tool command in [GpuCommandHistoryService] and echoes it into the GPU Dev
 * console, so the exact invocation is available for bug reports and CI reproduction.
 *
 * Recording is synchronous and safe from pooled threads; the console echo is scheduled on the EDT
 * because obtaining the console view touches the tool window. Commands that never reached an
 * adapter (for example a transport failure before `exec`) have no [ToolResult.executedCommand] and
 * are skipped rather than guessed.
 */
internal object ExecutedCommandReporter {

    fun record(project: Project, toolName: String?, command: List<String>, result: ToolResult) {
        val line = result.executedCommand ?: return
        val entry = ExecutedCommand(
            toolName = toolName?.takeIf(String::isNotBlank) ?: programName(command),
            commandLine = line,
            exitCode = result.exitCode,
            timestampMs = System.currentTimeMillis()
        )
        runCatching { GpuCommandHistoryService.getInstance(project).record(entry) }
        val application = ApplicationManager.getApplication() ?: return
        application.invokeLater {
            if (!project.isDisposed) GpuConsoleService.getInstance(project).printCommand(entry)
        }
    }

    private fun programName(command: List<String>): String {
        val program = command.firstOrNull().orEmpty()
        return program.substringAfterLast('/').substringAfterLast('\\').ifBlank { "tool" }
    }
}
