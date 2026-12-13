/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.hostkit.remote.ToolStepOutput
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolArtifact

class ToolStepCaptureTest {

    @Test
    fun `remote adapter captures every step and keeps the last one as the result`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val cubin = Files.createTempFile("gpudev-cubin-", ".cubin").toFile()
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "ptxas report", "", false))
            commandResults.add(ToolResult(0, "disassembly output", "", false))
        }
        try {
            val invocation = ToolInvocation(
                command = listOf("nvcc", "-cubin", source.path, "-o", cubin.path),
                workDir = source.parentFile,
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(cubin, ToolArtifactKind.INTERMEDIATE_OUTPUT)
                ),
                followUpCommands = listOf(listOf("nvdisasm", "--print-line-info", cubin.path))
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

            assertEquals(2, result.steps.size)
            assertEquals(transport.commands, result.steps.map { it.command })
            assertEquals(listOf(0, 0), result.steps.map { it.exitCode })
            assertEquals("ptxas report", result.steps[0].stdout)
            assertEquals("disassembly output", result.steps[1].stdout)

            // Last-step compatibility: the pre-steps fields still describe the final command.
            assertEquals("disassembly output", result.stdout)
            assertEquals("", result.stderr)
            assertEquals(0, result.exitCode)
            assertTrue(result.success)
        } finally {
            source.delete()
            cubin.delete()
        }
    }

    @Test
    fun `a failed step ends the chain but stays visible in the steps list`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val cubin = Files.createTempFile("gpudev-cubin-", ".cubin").toFile()
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(2, "", "nvcc: invalid device function", false))
            commandResults.add(ToolResult(0, "should not run", "", false))
        }
        try {
            val invocation = ToolInvocation(
                command = listOf("nvcc", "-cubin", source.path, "-o", cubin.path),
                followUpCommands = listOf(listOf("nvdisasm", cubin.path))
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

            assertFalse(result.success)
            assertEquals(1, result.steps.size)
            assertEquals(2, result.exitCode)
            assertEquals("nvcc: invalid device function", result.stderr)
            assertEquals(result.steps.single().stderr, result.stderr)
            assertEquals(1, transport.commands.size)
        } finally {
            source.delete()
            cubin.delete()
        }
    }

    @Test
    fun `hand built results keep working without steps`() {
        val legacy = ToolResult(0, "out", "err", false)

        assertTrue(legacy.steps.isEmpty())
        assertEquals("out\nerr", legacy.combined)
    }

    @Test
    fun `from steps mirrors the last step into the legacy fields`() {
        val result = ToolResult.fromSteps(
            listOf(
                ToolStepOutput(listOf("nvcc", "-cubin"), 0, "compile", "", false),
                ToolStepOutput(listOf("nvdisasm"), 0, "sass", "", false)
            )
        )

        assertEquals(2, result.steps.size)
        assertEquals("sass", result.stdout)
        assertEquals("sass", result.combined)
        assertEquals(0, result.exitCode)
    }

    @Test
    fun `a timed out step stays in the steps list and fails the result despite exit code zero`() {
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "partial ptxas report", "", true))
            commandResults.add(ToolResult(0, "should not run", "", false))
        }

        val result = RemoteToolExecutionAdapter(transport).execute(
            ToolInvocation(
                command = listOf("nvcc", "-cubin", "kernel.cu"),
                followUpCommands = listOf(listOf("nvdisasm", "kernel.cubin"))
            ),
            2_000,
            transferFiles = false
        )

        assertEquals(1, result.steps.size)
        assertTrue(result.steps.single().timedOut)
        assertEquals("partial ptxas report", result.steps.single().stdout)
        assertEquals(0, result.exitCode)
        assertTrue(result.timedOut)
        assertFalse(result.success)
        assertEquals(1, transport.commands.size)
    }

    @Test
    fun `steps preserve command order and each step keeps its own exit code`() {
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "ptx", "", false))
            commandResults.add(ToolResult(0, "cubin", "", false))
            commandResults.add(ToolResult(3, "", "nvdisasm: bad cubin", false))
        }
        val commands = listOf(
            listOf("nvcc", "-ptx"),
            listOf("ptxas", "-arch=sm_86"),
            listOf("nvdisasm", "kernel.cubin")
        )

        val result = RemoteToolExecutionAdapter(transport).execute(
            ToolInvocation(command = commands[0], followUpCommands = commands.drop(1)),
            2_000,
            transferFiles = false
        )

        assertEquals(commands, transport.commands)
        assertEquals(commands, result.steps.map { it.command })
        assertEquals(listOf(0, 0, 3), result.steps.map { it.exitCode })
        assertEquals(listOf(true, true, false), result.steps.map { it.success })
        assertEquals(3, result.exitCode)
    }

    @Test
    fun `stdout and stderr stay apart in every step and only the last step mirrors to the top level`() {
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "ptxas info: used 12 registers", "warning: line 4", false))
            commandResults.add(ToolResult(0, "/* SASS */", "note: debug info", false))
        }
        val result = RemoteToolExecutionAdapter(transport).execute(
            ToolInvocation(
                command = listOf("nvcc", "-cubin", "kernel.cu"),
                followUpCommands = listOf(listOf("nvdisasm", "kernel.cubin"))
            ),
            2_000,
            transferFiles = false
        )

        val first = result.steps[0]
        assertEquals("ptxas info: used 12 registers", first.stdout)
        assertEquals("warning: line 4", first.stderr)
        assertEquals("ptxas info: used 12 registers\nwarning: line 4", first.combined)

        val second = result.steps[1]
        assertEquals("/* SASS */", second.stdout)
        assertEquals("note: debug info", second.stderr)
        assertFalse(second.stdout.contains("registers"))
        assertFalse(second.stderr.contains("warning"))

        assertEquals(second.stdout, result.stdout)
        assertEquals(second.stderr, result.stderr)
    }

    @Test
    fun `a failed step with diagnostics keeps them visible instead of becoming a silent failure`() {
        val result = ToolResult.fromSteps(
            listOf(
                ToolStepOutput(
                    listOf("nvcc", "-cubin", "kernel.cu"),
                    1,
                    "kernel.cu(4): error: identifier \"x\" is undefined",
                    "",
                    false
                )
            )
        )

        assertFalse(result.success)
        assertFalse(result.steps.single().success)
        assertEquals(1, result.exitCode)
        assertEquals("kernel.cu(4): error: identifier \"x\" is undefined", result.stdout)
        assertTrue(result.combined.isNotBlank())
    }

    private class RecordingTransport : RemoteToolTransport {
        val commands = mutableListOf<List<String>>()
        var result = ToolResult(0, "", "", false)
        val commandResults = mutableListOf<ToolResult>()
        val remoteTemporaryFile = "/remote/tmp/gpudev-test.cubin"

        fun remote(path: String): String = "/remote$path"

        override fun resolve(configuredPath: String, vararg names: String): String? = null

        override fun run(
            command: List<String>,
            workDirectory: String?,
            timeoutMs: Int,
            environment: List<String>
        ): ToolResult {
            commands.add(command)
            return commandResults.getOrNull(commands.lastIndex) ?: result
        }

        override fun toRemotePath(localPath: String): String = remote(localPath)
        override fun toLocalPath(remotePath: String): String? = remotePath.removePrefix("/remote")
        override fun createTemporaryFile(): String = remoteTemporaryFile
        override fun needsTransfer(localPath: String, remotePath: String): Boolean = false
        override fun upload(localPath: String, remotePath: String) = Unit
        override fun download(remotePath: String, localPath: String) = Unit
        override fun delete(remotePath: String, timeoutMs: Int) = Unit
    }
}
