/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandHistory
import com.gpudev.hostkit.remote.ExecutedCommand
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project

/**
 * Project-scoped memory of executed GPU tool commands.
 *
 * It is the single source for "Copy Command" and for a future recent-commands UI. Entries are
 * already redacted by [ExecutedCommandReporter], so holding them in memory does not keep secrets
 * around for longer than the console does. The ring is bounded by
 * [com.gpudev.hostkit.remote.CommandHistory.DEFAULT_LIMIT] and safe to write from pooled execution threads.
 */
@Service(Service.Level.PROJECT)
class GpuCommandHistoryService(@Suppress("UNUSED_PARAMETER") project: Project) : Disposable {

    private val history = CommandHistory()

    internal fun record(command: ExecutedCommand) = history.record(command)

    /** Most recently executed command, or `null` when no GPU tool has run in this project yet. */
    internal fun last(): ExecutedCommand? = history.last()

    /** Oldest first, at most [CommandHistory.DEFAULT_LIMIT] entries. */
    internal fun snapshot(): List<ExecutedCommand> = history.snapshot()

    internal fun clear() = history.clear()

    override fun dispose() = history.clear()

    companion object {
        fun getInstance(project: Project): GpuCommandHistoryService =
            project.getService(GpuCommandHistoryService::class.java)
    }
}
