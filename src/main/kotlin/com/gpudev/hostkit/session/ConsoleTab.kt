/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.session

import com.gpudev.hostkit.ui.SourceLineFilter
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.RunContentManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer

/**
 * The one place that turns a running [ProcessHandler] into a Run tool-window tab.
 *
 * Every long-running host command (an interactive debugger, a streamed profiler) needs exactly this:
 * a console whose source references are clickable, a closable tab that shows the output live, and a
 * Stop button that destroys the process tree. Hosting it once keeps the two call sites from drifting
 * apart — the tab must never outlive the process it owns.
 */
internal object ConsoleTab {

    /** Console whose `file(line)` references open the mapped file; [localPath] translates paths. */
    fun create(project: Project, localPath: (String) -> String?): ConsoleView {
        val builder = TextConsoleBuilderFactory.getInstance().createBuilder(project)
        builder.addFilter(SourceLineFilter(project, localPath))
        return builder.console
    }

    /**
     * Shows [console] attached to [handler] in a new Run tab.
     *
     * Closing the tab disposes the console and destroys the process, so a debugger cannot keep a host
     * busy after its tab is gone. Returns a user-facing message when the Run executor is missing.
     */
    fun show(
        project: Project,
        title: String,
        console: ConsoleView,
        handler: ProcessHandler,
        executorUnavailable: String
    ): String? {
        val descriptor = RunContentDescriptor(console, handler, console.component, title)
        Disposer.register(descriptor, console)
        Disposer.register(descriptor, Disposable { handler.destroyProcess() })
        val executor = ExecutorRegistry.getInstance().getExecutorById(DefaultRunExecutor.EXECUTOR_ID)
        if (executor == null) {
            Disposer.dispose(descriptor)
            return executorUnavailable
        }
        RunContentManager.getInstance(project).showRunContent(executor, descriptor)
        return null
    }
}
