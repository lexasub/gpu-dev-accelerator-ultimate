/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** Events the focus panel renders; emitted on the MI reader thread. */
internal sealed interface CudaMiEvent {

    data class Snapshot(val snapshot: CudaFocusSnapshot) : CudaMiEvent

    data class Message(val text: String) : CudaMiEvent

    data object Running : CudaMiEvent

    data object Stopped : CudaMiEvent

    data object Disconnected : CudaMiEvent
}

/**
 * Drives one `cuda-gdb --interpreter=mi2` session.
 *
 * The session is intentionally independent of XDebugger: it owns an MI channel, serializes one
 * command at a time, refreshes the CUDA tables and the MI stack after every stop, and exposes the
 * same process for stepping and variable expansion. Command construction stays in
 * [CudaFocusCommands]; this class only speaks MI. All parsing and state assembly is pure so the
 * whole flow is unit-testable with a fake [CudaMiChannel] and no cuda-gdb binary.
 *
 * The class intentionally keeps one method per MI action instead of folding them into a dispatcher:
 * the command queue correlates results by position, and splitting completion handling across helper
 * objects would hide the one-command-at-a-time invariant.
 */
@Suppress("TooManyFunctions")
internal class CudaMiSession(
    private val channel: CudaMiChannel,
    private val listener: (CudaMiEvent) -> Unit
) : AutoCloseable {

    private val lock = Any()
    private val queue = CudaMiCommandQueue(channel::send)
    private val assembler = CudaSnapshotAssembler()
    private var collector = CudaMiResponseCollector()
    private val requestedExpansions = mutableSetOf<String>()
    private var running = false
    private var started = false
    private var closed = false
    private var exitNotified = false

    fun start() {
        channel.start(::receiveLine, ::onChannelExit)
        enqueue(CudaMiRequest(CudaFocusCommands.miConsole("set pagination off")))
        enqueue(CudaMiRequest(CudaFocusCommands.miConsole("set confirm off")))
        refresh()
    }

    fun refresh() {
        val events = mutableListOf<CudaMiEvent>()
        synchronized(lock) {
            if (closed) return
            if (running) {
                events += CudaMiEvent.Message("Interrupt cuda-gdb before refreshing CUDA focus")
            } else {
                assembler.reset()
                requestedExpansions.clear()
                enqueueRefreshLocked()
            }
        }
        events.forEach(listener)
    }

    fun stepInto() = execute(CudaMiExecution.STEP_INTO)

    fun stepOver() = execute(CudaMiExecution.STEP_OVER)

    fun continueExecution() = execute(if (started) CudaMiExecution.CONTINUE else CudaMiExecution.RUN)

    fun interrupt() = execute(CudaMiExecution.INTERRUPT)

    /** Selects a stack frame and asks cuda-gdb for its arguments/locals. */
    fun selectFrame(level: Int) {
        val events = mutableListOf<CudaMiEvent>()
        synchronized(lock) {
            if (closed) return
            if (running) {
                events += CudaMiEvent.Message("Interrupt cuda-gdb before selecting a frame")
            } else {
                assembler.selectFrame(level)
                requestedExpansions.clear()
                enqueueFrameVariablesLocked(level)
            }
        }
        events.forEach(listener)
    }

    /** Expands a variable: creates an MI var object first when [CudaVariableRef.varObj] is empty. */
    fun expandVariable(ref: CudaVariableRef) {
        val events = mutableListOf<CudaMiEvent>()
        synchronized(lock) {
            if (closed) return
            if (running) {
                events += CudaMiEvent.Message("Interrupt cuda-gdb before expanding variables")
            } else {
                enqueueExpansionLocked(ref)
            }
        }
        events.forEach(listener)
    }

    /** Sends one MI command; UI focus switches use this with a wrapped console command. */
    fun execute(line: String) {
        if (running && line != CudaMiExecution.INTERRUPT) {
            listener(CudaMiEvent.Message("cuda-gdb is running; interrupt it before sending commands"))
            return
        }
        enqueue(CudaMiRequest(line))
    }

    fun receiveLine(line: String) {
        val events = mutableListOf<CudaMiEvent>()
        synchronized(lock) { handleLocked(CudaMiRecords.parse(line), events) }
        events.forEach(listener)
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            queue.clear()
        }
        channel.close()
    }

    private fun enqueue(request: CudaMiRequest) {
        synchronized(lock) {
            if (!closed) queue.enqueue(request)
        }
    }

    private fun enqueueRefreshLocked() {
        CudaInfoKind.values().forEach { kind ->
            queue.enqueue(CudaMiRequest(CudaFocusCommands.miConsole(kind.consoleCommand), CudaMiTask.Info(kind)))
        }
        queue.enqueue(CudaMiRequest(CudaFocusCommands.STACK_FRAMES, CudaMiTask.StackFrames))
    }

    private fun enqueueFrameVariablesLocked(level: Int) {
        queue.enqueue(CudaMiRequest(CudaFocusCommands.selectFrame(level), CudaMiTask.SelectFrame))
        queue.enqueue(CudaMiRequest(CudaFocusCommands.FRAME_VARIABLES, CudaMiTask.FrameVariables(level)))
    }

    private fun enqueueExpansionLocked(ref: CudaVariableRef) {
        if (ref.varObj.isNotBlank()) {
            if (requestedExpansions.add(ref.varObj)) {
                queue.enqueue(
                    CudaMiRequest(CudaFocusCommands.varListChildren(ref.varObj), CudaMiTask.VariableChildren(ref.varObj))
                )
            }
        } else if (ref.expression.isNotBlank() && requestedExpansions.add("${ref.level}:${ref.expression}")) {
            queue.enqueue(
                CudaMiRequest(
                    CudaFocusCommands.varCreate(ref.expression),
                    CudaMiTask.CreateVariable(ref.level, ref.expression)
                )
            )
        }
    }

    private fun handleLocked(record: CudaMiRecord, events: MutableList<CudaMiEvent>) {
        when (record) {
            is CudaMiRecord.Console -> {
                if (queue.current?.task != null) {
                    collector.accept(record)
                } else if (record.text.isNotBlank()) {
                    events += CudaMiEvent.Message(record.text.trim())
                }
            }

            is CudaMiRecord.Target -> {
                if (queue.current?.task != null) {
                    collector.accept(record)
                } else if (record.text.isNotBlank()) {
                    events += CudaMiEvent.Message(record.text.trim())
                }
            }

            is CudaMiRecord.Log -> {
                if (record.text.isNotBlank()) events += CudaMiEvent.Message(record.text.trim())
            }

            is CudaMiRecord.Result -> completeLocked(record, events)
            is CudaMiRecord.Async -> handleAsyncLocked(record, events)
            is CudaMiRecord.Other -> Unit
        }
    }

    private fun completeLocked(result: CudaMiRecord.Result, events: MutableList<CudaMiEvent>) {
        val request = queue.current
        if (request == null) {
            if (result.isError) events += CudaMiEvent.Message(result.message ?: "cuda-gdb error")
            return
        }
        if (result.name == "running") {
            running = true
            started = true
            events += CudaMiEvent.Running
        }
        if (result.isError) {
            rejectLocked(request, result.message ?: "cuda-gdb rejected ${request.line}", events)
        } else {
            acceptLocked(request, result.body, events)
        }
        queue.finish()
        collector.reset()
    }

    private fun acceptLocked(
        request: CudaMiRequest,
        body: String,
        events: MutableList<CudaMiEvent>
    ) {
        when (val task = request.task) {
            null -> Unit
            is CudaMiTask.Info -> {
                assembler.accept(task.kind, collector.text())
                events += CudaMiEvent.Snapshot(assembler.build())
            }

            is CudaMiTask.StackFrames -> {
                assembler.acceptFrames(body)
                events += CudaMiEvent.Snapshot(assembler.build())
                assembler.selectedLevel?.let { enqueueFrameVariablesLocked(it) }
            }

            is CudaMiTask.SelectFrame -> Unit
            is CudaMiTask.FrameVariables -> {
                assembler.acceptVariables(task.level, body)
                events += CudaMiEvent.Snapshot(assembler.build())
            }

            is CudaMiTask.CreateVariable -> {
                val created = assembler.acceptVarObject(task.level, task.expression, body)
                events += CudaMiEvent.Snapshot(assembler.build())
                if (created != null && created.numChildren > 0) {
                    enqueueExpansionLocked(CudaVariableRef(task.level, task.expression, created.name))
                }
            }

            is CudaMiTask.VariableChildren -> {
                val wrapper = assembler.acceptVarChildren(task.varObj, body)
                events += CudaMiEvent.Snapshot(assembler.build())
                if (wrapper != null && requestedExpansions.add(wrapper)) {
                    queue.enqueue(
                        CudaMiRequest(
                            CudaFocusCommands.varListChildren(wrapper),
                            CudaMiTask.VariableChildren(wrapper)
                        )
                    )
                }
            }
        }
    }

    private fun rejectLocked(
        request: CudaMiRequest,
        message: String,
        events: MutableList<CudaMiEvent>
    ) {
        when (val task = request.task) {
            null -> events += CudaMiEvent.Message(message)
            is CudaMiTask.Info -> {
                assembler.reject(task.kind, message)
                events += CudaMiEvent.Snapshot(assembler.build())
            }

            is CudaMiTask.StackFrames -> {
                assembler.acceptFrames("")
                events += CudaMiEvent.Snapshot(assembler.build())
                if (!message.contains("No stack", ignoreCase = true)) {
                    events += CudaMiEvent.Message("Stack unavailable: $message")
                }
            }

            is CudaMiTask.SelectFrame -> events += CudaMiEvent.Message(message)
            is CudaMiTask.FrameVariables -> {
                assembler.acceptVariables(task.level, "")
                events += CudaMiEvent.Snapshot(assembler.build())
            }

            is CudaMiTask.CreateVariable -> {
                requestedExpansions.remove("${task.level}:${task.expression}")
                events += CudaMiEvent.Message(message)
                events += CudaMiEvent.Snapshot(assembler.build())
            }

            is CudaMiTask.VariableChildren -> {
                requestedExpansions.remove(task.varObj)
                events += CudaMiEvent.Message(message)
                events += CudaMiEvent.Snapshot(assembler.build())
            }
        }
    }

    private fun handleAsyncLocked(record: CudaMiRecord.Async, events: MutableList<CudaMiEvent>) {
        when (record.name) {
            "stopped" -> {
                running = false
                started = true
                events += CudaMiEvent.Stopped
                assembler.reset()
                CudaFocusParser.parseStopFocus(record.body)?.let(assembler::acceptFocus)
                requestedExpansions.clear()
                enqueueRefreshLocked()
            }

            "running" -> {
                running = true
                started = true
                assembler.forgetVariables()
                requestedExpansions.clear()
                events += CudaMiEvent.Running
            }

            else -> Unit
        }
    }

    private fun onChannelExit() {
        val notify = synchronized(lock) {
            if (exitNotified) {
                false
            } else {
                exitNotified = true
                closed = true
                queue.clear()
                true
            }
        }
        if (notify) listener(CudaMiEvent.Disconnected)
    }
}
