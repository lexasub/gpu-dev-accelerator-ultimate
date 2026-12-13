/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** One MI command waiting for its `^done`/`^error` result record. */
internal data class CudaMiRequest(val line: String, val kind: CudaInfoKind?)

/**
 * Serializes GDB/MI commands.
 *
 * cuda-gdb accepts pipelined commands, but the focus panel needs one console table per result, so
 * the session sends one command and waits for its terminating result before writing the next.
 * The queue is not thread-safe on its own; [CudaMiSession] guards it with its lock.
 */
internal class CudaMiCommandQueue(private val send: (String) -> Unit) {

    private val pending = ArrayDeque<CudaMiRequest>()

    var current: CudaMiRequest? = null
        private set

    fun enqueue(request: CudaMiRequest) {
        pending.addLast(request)
        if (current == null) advance()
    }

    /** Completes [current] and writes the next queued command; returns the request just finished. */
    fun finish(): CudaMiRequest? {
        val finished = current
        current = null
        advance()
        return finished
    }

    fun clear() {
        pending.clear()
        current = null
    }

    private fun advance() {
        val next = pending.removeFirstOrNull() ?: return
        current = next
        send(next.line)
    }
}
