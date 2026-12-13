/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.CommandRedaction
import com.gpudev.hostkit.remote.CommandShell
import com.gpudev.hostkit.remote.ExecutedCommand
import com.gpudev.hostkit.remote.ExecutedCommandLine
import com.gpudev.hostkit.remote.ShellCommandLine
import com.gpudev.hostkit.remote.ToolResult
import com.intellij.openapi.project.Project
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Covers the pure contract of [ExecutedCommandReporter]: which results reach the history, which
 * fields the recorded [ExecutedCommand] carries, and that the stored line is exactly the line the
 * adapter already redacted. The EDT console echo needs a real tool window and is not under test.
 */
class ExecutedCommandReporterTest {

    @Test
    fun `a result without an executed command is not recorded`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(
            recorder.project,
            "nvcc",
            listOf("nvcc", "-o", "a.out", "a.cu"),
            ToolResult(exitCode = -1, stdout = "", stderr = "ssh: connect refused", timedOut = false)
        )

        assertTrue(recorder.history.snapshot().isEmpty())
    }

    @Test
    fun `a successful command is recorded with the line the adapter ran`() {
        val recorder = RecordingProject()
        val line = ExecutedCommandLine("cd /ws && nvcc -O3 a.cu", CommandOrigin.LOCAL, "/ws")
        val before = System.currentTimeMillis()

        ExecutedCommandReporter.record(recorder.project, "nvcc", listOf("nvcc", "-O3", "a.cu"), result(line = line))

        val entry = recorder.history.last()!!
        assertEquals("nvcc", entry.toolName)
        assertEquals("cd /ws && nvcc -O3 a.cu", entry.command)
        assertEquals(CommandOrigin.LOCAL, entry.origin)
        assertEquals("/ws", entry.workDir)
        assertEquals(0, entry.exitCode)
        assertTrue(entry.timestampMs in before..System.currentTimeMillis())
    }

    @Test
    fun `a failed command keeps its non zero exit code`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(
            recorder.project,
            "nvcc",
            listOf("nvcc", "broken.cu"),
            ToolResult(
                exitCode = 2,
                stdout = "",
                stderr = "error: unknown option",
                timedOut = false,
                executedCommand = ExecutedCommandLine("nvcc broken.cu", CommandOrigin.LOCAL)
            )
        )

        val entry = recorder.history.last()!!
        assertEquals(1, recorder.history.snapshot().size)
        assertEquals(2, entry.exitCode)
    }

    @Test
    fun `a timed out command is recorded instead of dropped`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(
            recorder.project,
            "ncu",
            listOf("ncu", "--set", "full", "a.out"),
            result(exitCode = 137, timedOut = true, line = ExecutedCommandLine("ncu --set full a.out", CommandOrigin.LOCAL))
        )

        val entry = recorder.history.last()!!
        assertEquals("ncu --set full a.out", entry.command)
        assertEquals(137, entry.exitCode)
    }

    @Test
    fun `a cancelled command is recorded with the exit code it reported`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(
            recorder.project,
            "ncu",
            listOf("ncu", "a.out"),
            result(exitCode = 130, line = ExecutedCommandLine("ncu a.out", CommandOrigin.LOCAL))
        )

        assertEquals(130, recorder.history.last()!!.exitCode)
    }

    @Test
    fun `the stored line is the redacted line and the secret never reaches the history`() {
        val recorder = RecordingProject()
        val argv = listOf("ncu", "--token", "s3cr3t", "--set", "full", "a.out")
        val line = ExecutedCommandLine(
            ShellCommandLine.line(CommandRedaction.redactAll(argv), null, CommandShell.POSIX),
            CommandOrigin.LOCAL
        )

        ExecutedCommandReporter.record(recorder.project, "ncu", argv, result(line = line))

        val stored = recorder.history.last()!!.command
        assertEquals(line.text, stored)
        assertFalse(stored.contains("s3cr3t"))
        assertTrue(stored.contains("***"))
    }

    @Test
    fun `a blank tool name falls back to the program file name`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(recorder.project, null, listOf("/opt/cuda/bin/nvcc", "a.cu"), result())
        ExecutedCommandReporter.record(recorder.project, "   ", listOf("C:\\CUDA\\bin\\nvcc.exe", "a.cu"), result())
        ExecutedCommandReporter.record(recorder.project, "ncu", listOf("/opt/ncu/bin/ncu", "a.out"), result())

        assertEquals(
            listOf("nvcc", "nvcc.exe", "ncu"),
            recorder.history.snapshot().map(ExecutedCommand::toolName)
        )
    }

    @Test
    fun `an empty command list with no tool name records the generic name`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(recorder.project, null, emptyList(), result())

        assertEquals("tool", recorder.history.last()!!.toolName)
    }

    @Test
    fun `every executed result is kept oldest first`() {
        val recorder = RecordingProject()

        ExecutedCommandReporter.record(
            recorder.project,
            "nvcc",
            listOf("nvcc", "a.cu"),
            result(line = ExecutedCommandLine("nvcc a.cu", CommandOrigin.LOCAL))
        )
        ExecutedCommandReporter.record(
            recorder.project,
            "ncu",
            listOf("ncu", "a.out"),
            result(exitCode = 1, line = ExecutedCommandLine("ssh gpu 'ncu a.out'", CommandOrigin.PLUGIN_SSH, "/ws"))
        )

        assertEquals(listOf("nvcc", "ncu"), recorder.history.snapshot().map(ExecutedCommand::toolName))
        assertEquals(CommandOrigin.PLUGIN_SSH, recorder.history.last()!!.origin)
    }

    private fun result(
        exitCode: Int = 0,
        timedOut: Boolean = false,
        line: ExecutedCommandLine = ExecutedCommandLine("nvcc a.cu", CommandOrigin.LOCAL)
    ): ToolResult = ToolResult(
        exitCode = exitCode,
        stdout = "",
        stderr = "",
        timedOut = timedOut,
        executedCommand = line
    )

    /**
     * A [Project] stand-in: the reporter only asks it for its [GpuCommandHistoryService], so a
     * relaxed mock plus a plain service instance is enough to observe recording without an IDE
     * fixture. `isDisposed` is true so the EDT console echo is skipped rather than half-entered.
     */
    private class RecordingProject {
        val project: Project = mockk(relaxed = true)
        val history = GpuCommandHistoryService(project)

        init {
            every { project.getService(GpuCommandHistoryService::class.java) } returns history
            every { project.isDisposed } returns true
        }
    }
}
