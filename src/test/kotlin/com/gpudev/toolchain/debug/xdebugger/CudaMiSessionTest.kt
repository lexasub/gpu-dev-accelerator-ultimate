/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaMiSessionTest {

    private class FakeChannel : CudaMiChannel {
        val sent = mutableListOf<String>()
        lateinit var sink: (String) -> Unit
        private lateinit var exit: () -> Unit
        var closed = false

        override fun start(onLine: (String) -> Unit, onExit: () -> Unit) {
            sink = onLine
            exit = onExit
        }

        override fun send(line: String) {
            sent += line
        }

        override fun close() {
            closed = true
            exit()
        }
    }

    private fun console(channel: FakeChannel, text: String) {
        channel.sink("~\"" + CudaMiText.escape(text) + "\"")
    }

    private fun startSession(): Pair<FakeChannel, CudaMiSession> {
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { }
        session.start()
        channel.sink("^done")
        channel.sink("^done")
        return channel to session
    }

    @Test
    fun `startup disables paging and requests all CUDA tables in order`() {
        val (channel, _) = startSession()

        assertTrue(channel.sent[0].contains("set pagination off"))
        assertTrue(channel.sent[1].contains("set confirm off"))
        assertTrue(channel.sent[2].contains("info cuda devices"))
        assertEquals(3, channel.sent.size)
    }

    @Test
    fun `console output is parsed into a snapshot after every table`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        channel.sink("^done")
        channel.sink("^done")

        console(
            channel,
            "  Dev PCI Bus/Dev ID Name Description SM Type SMs Warps/SM Lanes/Warp " +
                "Max Regs/Lane Mask\n" +
                " 0 01:00.0 NVIDIA RTX 3060 GA106-A sm_86 28 16 32 255 0x0000000000000001\n"
        )
        channel.sink("^done")

        val snapshot = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot
        assertEquals(1, snapshot.devices.size)
        assertEquals("NVIDIA RTX 3060", snapshot.devices.single().name)
        assertTrue(channel.sent[3].contains("info cuda kernels"))
    }

    @Test
    fun `step and continue use the same MI process`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        channel.sink("^done")
        channel.sink("^done")
        repeat(CudaInfoKind.values().size) { channel.sink("^done") }

        session.stepOver()
        assertEquals(CudaMiExecution.STEP_OVER, channel.sent.last())

        channel.sink("^running")
        assertTrue(events.contains(CudaMiEvent.Running))
        assertFalse(channel.sent.last().contains("info cuda"))

        session.refresh()
        assertTrue(events.filterIsInstance<CudaMiEvent.Message>().any { it.text.contains("Interrupt") })
    }

    @Test
    fun `a stop event refreshes the CUDA tree`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        channel.sink("^done")
        channel.sink("^done")
        repeat(CudaInfoKind.values().size) { channel.sink("^done") }

        session.stepInto()
        channel.sink("^running")
        channel.sink("*stopped,reason=\"end-stepping-range\"")

        assertTrue(events.contains(CudaMiEvent.Stopped))
        assertTrue(channel.sent.last().contains("info cuda devices"))
    }

    @Test
    fun `a rejected table becomes a warning and the pipeline continues`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        channel.sink("^done")
        channel.sink("^done")

        channel.sink("^error,msg=\"No CUDA devices\"")
        val snapshot = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot

        assertEquals(1, snapshot.warnings.size)
        assertTrue(snapshot.warnings.single().contains("No CUDA devices"))
        assertTrue(channel.sent[3].contains("info cuda kernels"))
    }

    @Test
    fun `closing the session reports a disconnect once`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()

        session.close()

        assertTrue(channel.closed)
        assertEquals(1, events.count { it == CudaMiEvent.Disconnected })
    }
}
