/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandHistory
import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.CommandRedaction
import com.gpudev.hostkit.remote.CommandShell
import com.gpudev.hostkit.remote.ExecutedCommand
import com.gpudev.hostkit.remote.ExecutedCommandLine
import com.gpudev.hostkit.remote.ShellCommandLine
import com.intellij.openapi.project.Project
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The service itself is only a project-scoped shell around [CommandHistory]; the project is never
 * dereferenced, so a relaxed mock is enough to play the whole API without an IDE fixture.
 */
class GpuCommandHistoryServiceTest {

    private val project = mockk<Project>(relaxed = true)

    private fun newService() = GpuCommandHistoryService(project)

    @Test
    fun `fresh history has no last command and an empty snapshot`() {
        val service = newService()

        assertNull(service.last())
        assertTrue(service.snapshot().isEmpty())
    }

    @Test
    fun `snapshot stays oldest first while last returns the newest command`() {
        val service = newService()
        listOf("nvcc", "ncu", "nsys").forEachIndexed { index, tool ->
            service.record(command(tool, index.toLong()))
        }

        assertEquals(listOf("nvcc", "ncu", "nsys"), service.snapshot().map(ExecutedCommand::toolName))
        assertEquals("nsys", service.last()?.toolName)
        assertEquals(
            listOf("nsys", "ncu", "nvcc"),
            service.snapshot().asReversed().map(ExecutedCommand::toolName)
        )
    }

    @Test
    fun `the limit boundary keeps a full history and drops only the next entry`() {
        val service = newService()
        repeat(CommandHistory.DEFAULT_LIMIT) { index -> service.record(command("tool$index", index.toLong())) }

        assertEquals(CommandHistory.DEFAULT_LIMIT, service.snapshot().size)
        assertEquals("tool0", service.snapshot().first().toolName)

        service.record(command("overflow", 99L))

        assertEquals(CommandHistory.DEFAULT_LIMIT, service.snapshot().size)
        assertEquals("tool1", service.snapshot().first().toolName)
        assertEquals("overflow", service.last()?.toolName)
    }

    @Test
    fun `capacity trimming keeps the newest entries only`() {
        val service = newService()
        val overflow = 5
        val total = CommandHistory.DEFAULT_LIMIT + overflow
        repeat(total) { index -> service.record(command("tool$index", index.toLong())) }

        val snapshot = service.snapshot()
        assertEquals(CommandHistory.DEFAULT_LIMIT, snapshot.size)
        assertEquals("tool$overflow", snapshot.first().toolName)
        assertEquals("tool${total - 1}", snapshot.last().toolName)
        assertEquals(snapshot.last(), service.last())
    }

    @Test
    fun `repeating the same command keeps every execution in order`() {
        val service = newService()
        val success = command("ncu", 1L, exitCode = 0)
        val failure = command("ncu", 2L, exitCode = 1)

        service.record(success)
        service.record(failure)

        assertEquals(2, service.snapshot().size)
        assertEquals(listOf(0, 1), service.snapshot().map(ExecutedCommand::exitCode))
        assertEquals(listOf(1L, 2L), service.snapshot().map(ExecutedCommand::timestampMs))
        assertEquals(failure, service.last())
    }

    @Test
    fun `recorded commands keep the redacted rendering and never the secret`() {
        val service = newService()
        val argv = CommandRedaction.redactAll(
            listOf("ncu", "--token", "s3cr3t", "PASSWORD=hunter2", "--set", "full", "a.out")
        )
        val text = ShellCommandLine.line(argv, "/ws", CommandShell.POSIX)
        val entry = ExecutedCommand(
            toolName = "ncu",
            commandLine = ExecutedCommandLine(text, CommandOrigin.LOCAL, "/ws"),
            exitCode = 0,
            timestampMs = 7L
        )

        service.record(entry)

        val recorded = requireNotNull(service.last())
        assertEquals(entry, recorded)
        assertEquals(text, recorded.command)
        assertEquals("/ws", recorded.workDir)
        assertEquals(CommandOrigin.LOCAL, recorded.origin)
        assertFalse(recorded.command.contains("s3cr3t"))
        assertFalse(recorded.command.contains("hunter2"))
        assertTrue(recorded.command.contains(CommandRedaction.MASK))
        assertTrue(recorded.command.contains("PASSWORD="))
        assertTrue(recorded.command.contains("--set full"))
        assertEquals(listOf(entry), service.snapshot())
    }

    @Test
    fun `clear empties the history so the next command is the only one`() {
        val service = newService()
        service.record(command("nvcc", 1L))

        service.clear()

        assertNull(service.last())
        assertTrue(service.snapshot().isEmpty())

        service.record(command("ncu", 2L))

        assertEquals(listOf("ncu"), service.snapshot().map(ExecutedCommand::toolName))
        assertEquals("ncu", service.last()?.toolName)
    }

    @Test
    fun `dispose drops every recorded command`() {
        val service = newService()
        service.record(command("nvcc", 1L))

        service.dispose()

        assertNull(service.last())
        assertTrue(service.snapshot().isEmpty())
    }

    @Test
    fun `pooled writers stay bounded by the limit`() {
        val service = newService()
        val workers = (0 until 4).map { worker ->
            Thread {
                repeat(CommandHistory.DEFAULT_LIMIT) { index ->
                    service.record(command("tool-$worker-$index", index.toLong()))
                }
            }
        }

        workers.forEach(Thread::start)
        workers.forEach(Thread::join)

        assertEquals(CommandHistory.DEFAULT_LIMIT, service.snapshot().size)
        assertTrue(service.snapshot().all { it.commandLine.origin == CommandOrigin.LOCAL })
    }

    @Test
    fun `last reflects a single command recorded after a trim`() {
        val service = newService()
        repeat(CommandHistory.DEFAULT_LIMIT + 1) { index -> service.record(command("tool$index", index.toLong())) }

        val newest = requireNotNull(service.last())
        assertEquals("tool${CommandHistory.DEFAULT_LIMIT}", newest.toolName)
        assertEquals(newest, service.snapshot().last())
    }

    private fun command(tool: String, timestampMs: Long, exitCode: Int = 0): ExecutedCommand = ExecutedCommand(
        toolName = tool,
        commandLine = ExecutedCommandLine("cd /ws && $tool a.cu", CommandOrigin.LOCAL, "/ws"),
        exitCode = exitCode,
        timestampMs = timestampMs
    )
}
