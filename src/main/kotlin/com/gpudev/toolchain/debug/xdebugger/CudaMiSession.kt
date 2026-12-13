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
 * command at a time, refreshes the CUDA tables after every stop, and exposes the same process for
 * stepping. Command construction stays in `CudaGdbRunSpec`/`CudaGdbCommandBuilder`; this class only
 * speaks MI. All parsing and state assembly is pure so the whole flow is unit-testable with a fake
 * [CudaMiChannel] and no cuda-gdb binary.
 */
internal class CudaMiSession(
    private val channel: CudaMiChannel,
    private val listener: (CudaMiEvent) -> Unit
) : AutoCloseable {

    private val lock = Any()
    private val queue = CudaMiCommandQueue(channel::send)
    private val assembler = CudaSnapshotAssembler()
    private var collector = CudaMiResponseCollector()
    private var running = false
    private var started = false
    private var closed = false
    private var exitNotified = false

    fun start() {
        channel.start(::receiveLine, ::onChannelExit)
        enqueue(CudaMiRequest(CudaFocusCommands.miConsole("set pagination off"), null))
        enqueue(CudaMiRequest(CudaFocusCommands.miConsole("set confirm off"), null))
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
                CudaInfoKind.values().forEach { kind ->
                    queue.enqueue(CudaMiRequest(CudaFocusCommands.miConsole(kind.consoleCommand), kind))
                }
            }
        }
        events.forEach(listener)
    }

    fun stepInto() = execute(CudaMiExecution.STEP_INTO)

    fun stepOver() = execute(CudaMiExecution.STEP_OVER)

    fun continueExecution() = execute(if (started) CudaMiExecution.CONTINUE else CudaMiExecution.RUN)

    fun interrupt() = execute(CudaMiExecution.INTERRUPT)

    /** Sends one MI command; UI focus switches use this with a wrapped console command. */
    fun execute(line: String) {
        if (running && line != CudaMiExecution.INTERRUPT) {
            listener(CudaMiEvent.Message("cuda-gdb is running; interrupt it before sending commands"))
            return
        }
        enqueue(CudaMiRequest(line, null))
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

    private fun handleLocked(record: CudaMiRecord, events: MutableList<CudaMiEvent>) {
        when (record) {
            is CudaMiRecord.Console -> {
                if (queue.current?.kind != null) {
                    collector.accept(record)
                } else if (record.text.isNotBlank()) {
                    events += CudaMiEvent.Message(record.text.trim())
                }
            }

            is CudaMiRecord.Target -> {
                if (queue.current?.kind != null) {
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
            val message = result.message ?: "cuda-gdb rejected ${request.line}"
            if (request.kind != null) {
                assembler.reject(request.kind, message)
                events += CudaMiEvent.Snapshot(assembler.build())
            } else {
                events += CudaMiEvent.Message(message)
            }
        } else if (request.kind != null) {
            assembler.accept(request.kind, collector.text())
            events += CudaMiEvent.Snapshot(assembler.build())
        }
        queue.finish()
        collector.reset()
    }

    private fun handleAsyncLocked(record: CudaMiRecord.Async, events: MutableList<CudaMiEvent>) {
        when (record.name) {
            "stopped" -> {
                running = false
                started = true
                events += CudaMiEvent.Stopped
                assembler.reset()
                CudaInfoKind.values().forEach { kind ->
                    queue.enqueue(CudaMiRequest(CudaFocusCommands.miConsole(kind.consoleCommand), kind))
                }
            }

            "running" -> {
                running = true
                started = true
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
