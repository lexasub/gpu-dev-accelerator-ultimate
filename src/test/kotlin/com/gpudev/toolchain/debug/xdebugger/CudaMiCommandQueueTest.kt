/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaMiCommandQueueTest {

    private val sent = mutableListOf<String>()

    private fun queue() = CudaMiCommandQueue { sent += it }

    private fun request(line: String) = CudaMiRequest(line)

    @Test
    fun `first enqueued command is sent at once while later ones stay pending`() {
        val queue = queue()
        val first = request("-interpreter-exec console \"info cuda devices\"")
        val second = request("-interpreter-exec console \"info cuda kernels\"")
        val third = request("-interpreter-exec console \"info cuda sm\"")
        queue.enqueue(first)
        queue.enqueue(second)
        queue.enqueue(third)

        assertEquals(listOf(first.line), sent)
        assertEquals(first, queue.current)
    }

    @Test
    fun `finish sends pending commands in FIFO order`() {
        val queue = queue()
        val first = request("first")
        val second = request("second")
        val third = request("third")
        queue.enqueue(first)
        queue.enqueue(second)
        queue.enqueue(third)

        assertEquals(first, queue.finish())
        assertEquals(listOf(first.line, second.line), sent)
        assertEquals(second, queue.current)

        assertEquals(second, queue.finish())
        assertEquals(listOf(first.line, second.line, third.line), sent)
        assertEquals(third, queue.current)

        assertEquals(third, queue.finish())
        assertNull(queue.current)
        assertEquals(3, sent.size)
    }

    @Test
    fun `empty queue reports nothing to finish and sends nothing`() {
        val queue = queue()

        assertNull(queue.finish())
        assertNull(queue.current)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `clear drops the in-flight and pending commands`() {
        val queue = queue()
        queue.enqueue(request("in flight"))
        queue.enqueue(request("pending"))

        queue.clear()

        assertNull(queue.current)
        assertNull(queue.finish())
        assertEquals(listOf("in flight"), sent)

        val afterClear = request("after clear")
        queue.enqueue(afterClear)
        assertEquals(afterClear, queue.current)
        assertEquals(listOf("in flight", afterClear.line), sent)
    }

    @Test
    fun `a duplicated late result completes the command now in flight`() {
        val queue = queue()
        val first = request("first")
        val second = request("second")
        queue.enqueue(first)
        queue.enqueue(second)

        assertEquals(first, queue.finish())
        assertEquals(second, queue.current)

        // The queue correlates results by position, not by command text: a second result record
        // describing the already finished `first` command would be attributed to `second`.
        assertEquals(second, queue.finish())
        assertNull(queue.current)
        assertEquals(listOf(first.line, second.line), sent)
    }

    @Test
    fun `enqueue after the pipeline drained sends immediately`() {
        val queue = queue()
        queue.enqueue(request("only"))
        assertEquals("only", queue.finish()?.line)
        assertNull(queue.current)

        val next = request("next")
        queue.enqueue(next)
        assertEquals(next, queue.current)
        assertEquals(listOf("only", "next"), sent)
    }
}
