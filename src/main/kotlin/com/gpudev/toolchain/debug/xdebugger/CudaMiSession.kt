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

    /**
     * The refresh pipeline finished, so [Snapshot] now holds the complete picture for the stop
     * (tables, frames and the selected frame's variables). A view that suspends the IDE must wait
     * for this event instead of the first [Snapshot], which may still be missing frames.
     */
    data object Refreshed : CudaMiEvent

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

    /**
     * Raw body of a `^done` response to a command sent through [execute] (breakpoint inserts and
     * deletes), so the XDebugger layer can read `bkpt={number=…}` without owning the MI transport.
     */
    var onCommandResult: ((String) -> Unit)? = null

    /** Counterpart of [onCommandResult] for `^error`, so a rejected insert does not shift the queue. */
    var onCommandError: ((String) -> Unit)? = null

    fun start() {
        channel.start(::receiveLine, ::onChannelExit)
        enqueue(CudaMiRequest(CudaFocusCommands.miConsole("set pagination off")))
        enqueue(CudaMiRequest(CudaFocusCommands.miConsole("set confirm off")))
        // Probe instead of refreshing blindly: with a `run` startup preset the inferior is already
        // executing, and the tables would arrive as errors. The probe tells which world we are in;
        // a running target is refreshed by its first stop instead.
        enqueue(CudaMiRequest(CudaFocusCommands.LANGUAGE_PROBE, CudaMiTask.Ready))
    }

    fun refresh() {
        val events = mutableListOf<CudaMiEvent>()
        synchronized(lock) {
            if (closed) return
            if (running) {
                // The tables are only valid after the next stop, and stopping refreshes them.
                events += CudaMiEvent.Message("cuda-gdb is running; the CUDA tables refresh at the next stop")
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

    /**
     * Evaluates an expression in the selected frame.
     *
     * Evaluation is only legal while the inferior is stopped, just like frame/variable inspection;
     * a running target gets the same user-facing message and a callback error so the UI can finish.
     */
    fun evaluate(expression: String, onResult: (String?) -> Unit, onError: (String) -> Unit) {
        val events = mutableListOf<CudaMiEvent>()
        synchronized(lock) {
            if (closed) return
            if (running) {
                val message = "Interrupt cuda-gdb before evaluating expressions"
                events += CudaMiEvent.Message(message)
                onError(message)
            } else {
                queue.enqueue(
                    CudaMiRequest(
                        CudaFocusCommands.evaluate(expression),
                        CudaMiTask.Evaluate(expression, onResult, onError)
                    )
                )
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

    /**
     * Queues an MI command that stays legal while the inferior runs (breakpoint insert/delete).
     * [execute] refuses unmanaged commands in that state; breakpoints must not wait for a stop.
     */
    fun sendBreakpointCommand(line: String) {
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

    private fun enqueueRegistersLocked() {
        queue.enqueue(
            CudaMiRequest(CudaFocusCommands.miConsole(CudaFocusCommands.INFO_REGISTERS), CudaMiTask.Registers)
        )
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
            null -> onCommandResult?.invoke(body)
            is CudaMiTask.Ready -> handleReadyLocked()

            is CudaMiTask.Info -> {
                assembler.accept(task.kind, collector.text())
                events += CudaMiEvent.Snapshot(assembler.build())
            }

            is CudaMiTask.StackFrames -> {
                assembler.acceptFrames(body)
                events += CudaMiEvent.Snapshot(assembler.build())
                val level = assembler.selectedLevel
                if (level != null) {
                    enqueueFrameVariablesLocked(level)
                } else {
                    enqueueRegistersLocked()
                }
            }

            is CudaMiTask.SelectFrame -> Unit
            is CudaMiTask.FrameVariables -> {
                assembler.acceptVariables(task.level, body)
                events += CudaMiEvent.Snapshot(assembler.build())
                enqueueRegistersLocked()
            }

            is CudaMiTask.Registers -> {
                assembler.acceptRegisters(collector.text())
                events += CudaMiEvent.Snapshot(assembler.build())
                events += CudaMiEvent.Refreshed
            }

            is CudaMiTask.CreateVariable -> handleCreateVariableLocked(task, body, events)

            is CudaMiTask.Evaluate -> handleEvaluateLocked(task, body)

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

    /**
     * Handles the reply to the startup probe. A target that is already executing is refreshed by
     * its first stop, so only a stopped target gets the tables queued immediately.
     */
    private fun handleReadyLocked() {
        if (!running) {
            assembler.reset()
            requestedExpansions.clear()
            enqueueRefreshLocked()
        }
    }

    /** Publishes the `value="…"` field of a successful `-data-evaluate-expression` reply. */
    private fun handleEvaluateLocked(task: CudaMiTask.Evaluate, body: String) {
        task.onResult(CudaMiValueParser.parseFields(body).text("value"))
    }

    /** Keeps [acceptLocked] below the detekt complexity limit without changing expansion order. */
    private fun handleCreateVariableLocked(
        task: CudaMiTask.CreateVariable,
        body: String,
        events: MutableList<CudaMiEvent>
    ) {
        val created = assembler.acceptVarObject(task.level, task.expression, body)
        events += CudaMiEvent.Snapshot(assembler.build())
        if (created != null && created.numChildren > 0) {
            enqueueExpansionLocked(CudaVariableRef(task.level, task.expression, created.name))
        }
    }

    private fun rejectLocked(
        request: CudaMiRequest,
        message: String,
        events: MutableList<CudaMiEvent>
    ) {
        when (val task = request.task) {
            null -> {
                onCommandError?.invoke(message)
                events += CudaMiEvent.Message(message)
            }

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
                enqueueRegistersLocked()
            }

            is CudaMiTask.SelectFrame -> events += CudaMiEvent.Message(message)
            is CudaMiTask.FrameVariables -> {
                assembler.acceptVariables(task.level, "")
                events += CudaMiEvent.Snapshot(assembler.build())
                enqueueRegistersLocked()
            }

            is CudaMiTask.Registers -> {
                assembler.acceptRegisters("")
                events += CudaMiEvent.Snapshot(assembler.build())
                events += CudaMiEvent.Refreshed
                if (!message.contains("not available", ignoreCase = true)) {
                    events += CudaMiEvent.Message("Registers unavailable: $message")
                }
            }

            is CudaMiTask.Ready -> events += CudaMiEvent.Message(message)

            is CudaMiTask.Evaluate -> task.onError(message)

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
                assembler.forgetRegisters()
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
