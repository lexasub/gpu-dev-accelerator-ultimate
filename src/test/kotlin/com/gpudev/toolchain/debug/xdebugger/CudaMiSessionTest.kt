/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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

    /** Answers the two console setups and the readiness probe, so the table pipeline starts. */
    private fun ready(channel: FakeChannel) {
        channel.sink("^done")
        channel.sink("^done")
        channel.sink("^done")
    }

    /** Completes every queued MI command with an empty `^done` until the pipeline is idle. */
    private fun drain(channel: FakeChannel) {
        repeat(64) {
            val before = channel.sent.size
            channel.sink("^done")
            if (channel.sent.size == before) return
        }
    }

    @Test
    fun `startup disables paging, probes the target and then requests all CUDA tables`() {
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { }
        session.start()
        channel.sink("^done")
        channel.sink("^done")

        assertTrue(channel.sent[0].contains("set pagination off"))
        assertTrue(channel.sent[1].contains("set confirm off"))
        assertTrue(channel.sent[2].contains("-gdb-show language"))
        // The probe is what protects a `run` startup preset: tables wait for its reply.
        assertEquals(3, channel.sent.size)

        channel.sink("^done")

        assertTrue(channel.sent[3].contains("info cuda devices"))
        assertEquals(4, channel.sent.size)
    }

    @Test
    fun `an inferior started by a preset refreshes at its first stop, not during startup`() {
        val channel = FakeChannel()
        val events = mutableListOf<CudaMiEvent>()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        channel.sink("^done")
        channel.sink("^done")

        // `-ex run`: gdb reports the target as running before the readiness probe is answered.
        channel.sink("*running,thread-id=\"all\"")
        channel.sink("^done")

        assertEquals(3, channel.sent.size)
        assertTrue(events.none { it is CudaMiEvent.Snapshot })

        channel.sink("*stopped,reason=\"breakpoint-hit\"")

        assertTrue(channel.sent[3].contains("info cuda devices"))
    }

    @Test
    fun `console output is parsed into a snapshot after every table`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)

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
        assertTrue(channel.sent[4].contains("info cuda kernels"))
    }

    @Test
    fun `step and continue use the same MI process`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)

        session.stepOver()
        assertEquals(CudaMiExecution.STEP_OVER, channel.sent.last())

        channel.sink("^running")
        assertTrue(events.contains(CudaMiEvent.Running))
        assertFalse(channel.sent.last().contains("info cuda"))

        session.refresh()
        // The tables are only valid after the next stop; the session says so instead of queueing
        // commands that cuda-gdb would reject while the inferior runs.
        assertTrue(events.filterIsInstance<CudaMiEvent.Message>().any { it.text.contains("next stop") })
    }

    @Test
    fun `a stop event refreshes the CUDA tree`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)

        session.stepInto()
        channel.sink("^running")
        channel.sink("*stopped,reason=\"end-stepping-range\"")

        assertTrue(events.contains(CudaMiEvent.Stopped))
        assertTrue(channel.sent.last().contains("info cuda devices"))
    }

    @Test
    fun `focus comes from the structured stop field before the tables arrive`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)

        channel.sink(
            "*stopped,CudaFocus={device=\"1\",sm=\"2\",warp=\"3\",lane=\"4\",kernel=\"0\",grid=\"1\"," +
                "blockIdx=\"(0,0,0)\",threadIdx=\"(4,0,0)\"},reason=\"breakpoint-hit\""
        )
        repeat(CudaInfoKind.values().size) { channel.sink("^done") }

        val focus = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot.focus
        assertEquals(1, focus.device)
        assertEquals(2, focus.sm)
        assertEquals(3, focus.warp)
        assertEquals(4, focus.lane)
        assertEquals(CudaDim3(4, 0, 0), focus.thread)
    }

    @Test
    fun `a rejected table becomes a warning and the pipeline continues`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)

        channel.sink("^error,msg=\"No CUDA devices\"")
        val snapshot = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot

        assertEquals(1, snapshot.warnings.size)
        assertTrue(snapshot.warnings.single().contains("No CUDA devices"))
        assertTrue(channel.sent[4].contains("info cuda kernels"))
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

    @Test
    fun `stack frames and frame variables are requested after a stop`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)

        channel.sink("*stopped,reason=\"breakpoint-hit\"")
        repeat(CudaInfoKind.values().size) { channel.sink("^done") }
        assertEquals(CudaFocusCommands.STACK_FRAMES, channel.sent.last())

        channel.sink(
            "^done,stack=[frame={level=\"0\",addr=\"0x4011\",func=\"main\",file=\"main.cu\",line=\"12\"}," +
                "frame={level=\"1\",addr=\"0x4010\",func=\"start\"}]"
        )
        assertEquals("-stack-select-frame 0", channel.sent.last())

        channel.sink("^done")
        assertEquals(CudaFocusCommands.FRAME_VARIABLES, channel.sent.last())

        channel.sink(
            "^done,variables=[{name=\"x\",arg=\"1\",type=\"int\",value=\"3\"}," +
                "{name=\"buf\",type=\"float *\",value=\"0x0\"}]"
        )
        assertTrue(channel.sent.last().contains("info registers"))
        console(channel, "R0             0x0     0\nR1             0x1     1\n")
        channel.sink("^done")
        val snapshot = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot

        assertEquals(listOf(0, 1), snapshot.frames.map { it.level })
        assertEquals("main", snapshot.frames.first().function)
        assertEquals(0, snapshot.selectedFrame)
        assertEquals(listOf("x", "buf"), snapshot.variables.map { it.name })
        assertTrue(snapshot.variables[0].isArgument)
        assertTrue(snapshot.variables[1].expandable)
        assertEquals(listOf("R0", "R1"), snapshot.registers.map { it.name })
    }

    @Test
    fun `expanding a variable creates a var object and lists its children`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)
        channel.sink("*stopped,reason=\"breakpoint-hit\"")
        repeat(CudaInfoKind.values().size) { channel.sink("^done") }
        channel.sink("^done,stack=[frame={level=\"0\",func=\"main\",line=\"12\"}]")
        channel.sink("^done")
        channel.sink("^done,variables=[{name=\"buf\",type=\"float *\",value=\"0x0\"}]")
        assertTrue(channel.sent.last().contains("info registers"))
        channel.sink("^done")

        session.expandVariable(CudaVariableRef(level = 0, expression = "buf"))
        assertTrue(channel.sent.last().contains("-var-create - @ \"buf\""))

        channel.sink("^done,name=\"var1\",numchild=\"2\",value=\"0x0\",type=\"float *\"")
        assertTrue(channel.sent.last().contains("-var-list-children --all-values \"var1\""))

        channel.sink(
            "^done,numchild=\"2\",children=[child={name=\"var1[0]\",exp=\"[0]\",type=\"float\",value=\"1.0\"}," +
                "child={name=\"var1[1]\",exp=\"[1]\",type=\"float\",value=\"2.0\"}]"
        )
        val variable = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot.variables.single()

        assertEquals("var1", variable.varObj)
        assertEquals(listOf("[0]", "[1]"), variable.children.map { it.name })
        assertEquals("2.0", variable.children[1].value)
    }

    @Test
    fun `a struct expansion flattens the synthetic access specifier`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)
        channel.sink("*stopped,reason=\"breakpoint-hit\"")
        repeat(CudaInfoKind.values().size) { channel.sink("^done") }
        channel.sink("^done,stack=[frame={level=\"0\",func=\"probeKernel\",line=\"19\"}]")
        channel.sink("^done")
        channel.sink("^done,variables=[{name=\"local\",type=\"@local Point\"}]")
        assertTrue(channel.sent.last().contains("info registers"))
        channel.sink("^done")

        session.expandVariable(CudaVariableRef(level = 0, expression = "local"))
        channel.sink("^done,name=\"var1\",numchild=\"1\",value=\"{...}\",type=\"@local Point\"")
        assertTrue(channel.sent.last().contains("-var-list-children --all-values \"var1\""))

        channel.sink(
            "^done,numchild=\"1\",children=[child={name=\"var1.public\",exp=\"public\",numchild=\"3\"," +
                "value=\"\"}],has_more=\"0\""
        )
        assertTrue(channel.sent.last().contains("-var-list-children --all-values \"var1.public\""))

        channel.sink(
            "^done,numchild=\"3\",children=[child={name=\"var1.public.x\",exp=\"x\",numchild=\"0\",value=\"0\"," +
                "type=\"@generic int\"},child={name=\"var1.public.y\",exp=\"y\",numchild=\"0\",value=\"0\"," +
                "type=\"@generic int\"},child={name=\"var1.public.w\",exp=\"w\",numchild=\"0\",value=\"0\"," +
                "type=\"@generic float\"}],has_more=\"0\""
        )
        val variable = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot.variables.single()

        assertEquals("var1", variable.varObj)
        assertEquals(listOf("x", "y", "w"), variable.children.map { it.name })
    }

    @Test
    fun `a plain gdb session degrades to stack only`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)

        channel.sink("^error,msg=\"Undefined info command: \\\"cuda devices\\\".  Try \\\"help info\\\"\"")
        repeat(CudaInfoKind.values().size - 1) { channel.sink("^done") }
        channel.sink("^done,stack=[frame={level=\"0\",func=\"main\",file=\"app.c\",line=\"7\"}]")

        val snapshot = events.filterIsInstance<CudaMiEvent.Snapshot>().last().snapshot

        assertFalse(snapshot.cudaAvailable)
        assertEquals(1, snapshot.warnings.size)
        assertEquals("main", snapshot.frames.single().function)
        assertTrue(snapshot.devices.isEmpty())
        assertFalse(CudaFocusTreeBuilder.build(snapshot).any { it.kind != CudaFocusNodeKind.STACK })
    }

    @Test
    fun `evaluate queues an MI command and delivers the parsed value`() {
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { }
        session.start()
        ready(channel)
        drain(channel)

        var value: String? = null
        var error: String? = null
        session.evaluate("x + 1", { value = it }, { error = it })

        assertEquals(CudaFocusCommands.evaluate("x + 1"), channel.sent.last())

        channel.sink("^done,value=\"0x0000000000000003\"")

        assertEquals("0x0000000000000003", value)
        assertNull(error)
    }

    @Test
    fun `a rejected evaluation reports the MI error to its callback`() {
        val events = mutableListOf<CudaMiEvent>()
        val channel = FakeChannel()
        val session = CudaMiSession(channel) { events += it }
        session.start()
        ready(channel)
        drain(channel)

        var value: String? = null
        var error: String? = null
        session.evaluate("missing", { value = it }, { error = it })

        channel.sink("^error,msg=\"No symbol \\\"missing\\\" in current context\"")

        assertEquals("No symbol \"missing\" in current context", error)
        assertNull(value)
        assertTrue(events.none { it is CudaMiEvent.Message && it.text.contains("No symbol") })
    }
}
