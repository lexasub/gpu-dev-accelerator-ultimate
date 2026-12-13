/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.TempArtifactPolicy

class RemoteToolExecutionAdapterTest {

    @Test
    fun `maps paths transfers artifacts and removes temporary remote output`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val output = Files.createTempFile("gpudev-output-", ".ptx").toFile()
        val transport = RecordingTransport()
        try {
            val command = listOf("nvcc", "-ptx", source.path, "-o", output.path)
            val invocation = ToolInvocation(
                command,
                source.parentFile,
                listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(output, ToolArtifactKind.TEMPORARY_OUTPUT)
                )
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

            assertTrue(result.success)
            assertEquals(
                listOf("nvcc", "-ptx", transport.remote(source), "-o", transport.remoteTemporaryFile),
                transport.command
            )
            assertEquals(transport.remote(source.parentFile), transport.workDirectory)
            assertEquals(listOf(transport.remote(source)), transport.uploaded)
            assertEquals(listOf(transport.remoteTemporaryFile), transport.downloaded)
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
            assertEquals("downloaded artifact", output.readText())
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test
    fun `temporary output is isolated from a shared project filesystem`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val output = Files.createTempFile("gpudev-output-", ".ptx").toFile()
        val transport = RecordingTransport().apply { transferNeeded = false }
        try {
            val invocation = ToolInvocation(
                listOf("nvcc", "-ptx", source.path, "-o", output.path),
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(output, ToolArtifactKind.TEMPORARY_OUTPUT)
                )
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

            assertTrue(result.success)
            assertTrue(transport.uploaded.isEmpty())
            assertEquals(listOf(transport.remoteTemporaryFile), transport.downloaded)
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test
    fun `does not transfer project artifacts unless explicitly enabled`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val output = File("${source.path}.o")
        val transport = RecordingTransport()
        try {
            val invocation = ToolInvocation(
                listOf("nvcc", "-c", source.path, "-o", output.path),
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(output, ToolArtifactKind.OUTPUT)
                )
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

            assertTrue(result.success)
            assertTrue(transport.uploaded.isEmpty())
            assertTrue(transport.downloaded.isEmpty())
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test
    fun `cleans remote temporary output when command fails`() {
        val output = Files.createTempFile("gpudev-output-", ".ptx").toFile()
        val transport = RecordingTransport().apply { result = ToolResult(1, "", "nvcc failed", false) }
        try {
            val invocation = ToolInvocation(
                listOf("nvcc", "-o", output.path),
                artifacts = listOf(ToolArtifact(output, ToolArtifactKind.TEMPORARY_OUTPUT))
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

            assertFalse(result.success)
            assertTrue(transport.downloaded.isEmpty())
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
        } finally {
            output.delete()
        }
    }

    @Test
    fun `does not upload or download mapped paths when CLion says storage is shared`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val output = File("${source.path}.o")
        val transport = RecordingTransport().apply { transferNeeded = false }
        try {
            val invocation = ToolInvocation(
                listOf("nvcc", "-c", source.path, "-I", source.parent, "-o", output.path),
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(output, ToolArtifactKind.OUTPUT),
                    ToolArtifact(source.parentFile, ToolArtifactKind.PATH_REFERENCE)
                )
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

            assertTrue(result.success)
            assertTrue(transport.uploaded.isEmpty())
            assertTrue(transport.downloaded.isEmpty())
            assertEquals(
                listOf(
                    "nvcc",
                    "-c",
                    transport.remote(source),
                    "-I",
                    transport.remote(source.parentFile),
                    "-o",
                    transport.remote(output)
                ),
                transport.command
            )
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test
    fun `runs SASS pipeline in place and cleans without downloading intermediate cubin`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val cubin = Files.createTempFile("gpudev-cubin-", ".cubin").toFile()
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "cubin created", "", false))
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

            assertTrue(result.success)
            assertEquals("disassembly output", result.stdout)
            assertEquals(
                listOf(
                    listOf("nvcc", "-cubin", transport.remote(source), "-o", transport.remoteTemporaryFile),
                    listOf("nvdisasm", "--print-line-info", transport.remoteTemporaryFile)
                ),
                transport.commands
            )
            assertTrue(transport.downloaded.isEmpty())
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
        } finally {
            source.delete()
            cubin.delete()
        }
    }

    @Test
    fun `stops SASS pipeline after compile failure and cleans intermediate cubin`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val cubin = Files.createTempFile("gpudev-cubin-", ".cubin").toFile()
        val transport = RecordingTransport().apply {
            result = ToolResult(1, "", "nvcc failed", false)
        }
        try {
            val invocation = ToolInvocation(
                command = listOf("nvcc", "-cubin", source.path, "-o", cubin.path),
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(cubin, ToolArtifactKind.INTERMEDIATE_OUTPUT)
                ),
                followUpCommands = listOf(listOf("nvdisasm", "--print-line-info", cubin.path))
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

            assertFalse(result.success)
            assertEquals(1, transport.commands.size)
            assertTrue(transport.downloaded.isEmpty())
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
        } finally {
            source.delete()
            cubin.delete()
        }
    }

    @Test
    fun `shared temp output is mapped in place and never downloaded`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val output = Files.createTempFile("gpudev-output-", ".ptx").toFile()
        val transport = RecordingTransport().apply {
            tempArtifactPolicy = TempArtifactPolicy.SHARED
            transferNeeded = false
        }
        try {
            val invocation = ToolInvocation(
                listOf("nvcc", "-ptx", source.path, "-o", output.path),
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(output, ToolArtifactKind.TEMPORARY_OUTPUT)
                )
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

            assertTrue(result.success)
            assertEquals(
                listOf("nvcc", "-ptx", transport.remote(source), "-o", transport.remote(output)),
                transport.command
            )
            assertTrue(transport.uploaded.isEmpty())
            assertTrue(transport.downloaded.isEmpty())
            // The producer reads its temporary artifact after execute() and removes it itself.
            assertTrue(transport.deleted.isEmpty())
        } finally {
            source.delete()
            output.delete()
        }
    }

    @Test
    fun `shared intermediate cubin is mapped in place and cleaned remotely`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val cubin = Files.createTempFile("gpudev-cubin-", ".cubin").toFile()
        val transport = RecordingTransport().apply {
            tempArtifactPolicy = TempArtifactPolicy.SHARED
            transferNeeded = false
            commandResults.add(ToolResult(0, "cubin created", "", false))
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

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

            assertTrue(result.success)
            assertEquals(
                listOf(
                    listOf("nvcc", "-cubin", transport.remote(source), "-o", transport.remote(cubin)),
                    listOf("nvdisasm", "--print-line-info", transport.remote(cubin))
                ),
                transport.commands
            )
            assertTrue(transport.downloaded.isEmpty())
            assertTrue(transport.uploaded.isEmpty())
            assertEquals(listOf(transport.remote(cubin)), transport.deleted)
        } finally {
            source.delete()
            cubin.delete()
        }
    }

    @Test
    fun `keeps earlier step output when a later step fails and skips the rest of the chain`() {
        val source = Files.createTempFile("gpudev-source-", ".cu").toFile()
        val cubin = Files.createTempFile("gpudev-cubin-", ".cubin").toFile()
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "cubin created", "", false))
            commandResults.add(ToolResult(2, "partial disassembly", "nvdisasm failed", false))
            commandResults.add(ToolResult(0, "must not run", "", false))
        }
        try {
            val invocation = ToolInvocation(
                command = listOf("nvcc", "-cubin", source.path, "-o", cubin.path),
                artifacts = listOf(
                    ToolArtifact(source, ToolArtifactKind.INPUT),
                    ToolArtifact(cubin, ToolArtifactKind.INTERMEDIATE_OUTPUT)
                ),
                followUpCommands = listOf(
                    listOf("nvdisasm", "--print-line-info", cubin.path),
                    listOf("nvdisasm", "--print-code", cubin.path)
                )
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

            assertFalse(result.success)
            assertEquals(2, transport.commands.size)
            assertEquals(2, result.steps.size)
            // The successful step is not lost behind the failing one.
            assertEquals("cubin created", result.steps[0].stdout)
            assertEquals("partial disassembly", result.steps[1].stdout)
            assertEquals("nvdisasm failed", result.steps[1].stderr)
            assertEquals(2, result.exitCode)
            assertTrue(transport.downloaded.isEmpty())
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
        } finally {
            source.delete()
            cubin.delete()
        }
    }

    @Test
    fun `temporary output is retrieved and cleaned even when project transfers are off`() {
        val output = Files.createTempFile("gpudev-output-", ".ptx").toFile()
        val transport = RecordingTransport()
        try {
            val invocation = ToolInvocation(
                listOf("nvcc", "-o", output.path),
                artifacts = listOf(ToolArtifact(output, ToolArtifactKind.TEMPORARY_OUTPUT))
            )

            val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

            assertTrue(result.success)
            assertEquals(listOf(transport.remoteTemporaryFile), transport.downloaded)
            assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
            assertEquals("downloaded artifact", output.readText())
        } finally {
            output.delete()
        }
    }

    @Test
    fun `passes the invocation environment to every remote command`() {
        val environment = listOf("CUDA_VISIBLE_DEVICES=0", "HF_TOKEN=hf_123")
        val transport = RecordingTransport().apply {
            commandResults.add(ToolResult(0, "first step", "", false))
            commandResults.add(ToolResult(0, "second step", "", false))
        }
        val invocation = ToolInvocation(
            listOf("nvcc", "--version"),
            followUpCommands = listOf(listOf("nvidia-smi", "-L")),
            environment = environment
        )

        val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

        assertTrue(result.success)
        assertEquals(listOf(environment, environment), transport.environments)
    }

    @Test
    fun `reports no executed command line when the transport cannot describe it`() {
        val transport = RecordingTransport()
        val command = listOf("nvcc", "--version")
        val invocation = ToolInvocation(command)

        val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = false)

        // Precondition: this transport keeps the null default instead of rendering a line.
        assertNull(transport.describe(command, null))
        assertTrue(result.success)
        assertNull(result.executedCommand)
        assertNull(result.steps.single().executedCommand)
    }

    private class RecordingTransport : RemoteToolTransport {
        override var tempArtifactPolicy: TempArtifactPolicy = TempArtifactPolicy.TRANSFER
        var command: List<String> = emptyList()
        val commands = mutableListOf<List<String>>()
        var workDirectory: String? = null
        var result = ToolResult(0, "", "", false)
        val commandResults = mutableListOf<ToolResult>()
        val environments = mutableListOf<List<String>>()
        var transferNeeded = true
        val remoteTemporaryFile = "/remote/tmp/gpudev-test.ptx"
        val uploaded = mutableListOf<String>()
        val downloaded = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        fun remote(file: File): String = remote(file.absolutePath)
        fun remote(path: String): String = "/remote$path"

        override fun resolve(configuredPath: String, vararg names: String): String? = null

        override fun run(
            command: List<String>,
            workDirectory: String?,
            timeoutMs: Int,
            environment: List<String>
        ): ToolResult {
            this.command = command
            commands.add(command)
            this.workDirectory = workDirectory
            environments.add(environment)
            return commandResults.getOrNull(commands.lastIndex) ?: result
        }

        override fun toRemotePath(localPath: String): String = remote(localPath)
        override fun toLocalPath(remotePath: String): String? = remotePath.removePrefix("/remote")
        override fun createTemporaryFile(): String = remoteTemporaryFile
        override fun needsTransfer(localPath: String, remotePath: String): Boolean = transferNeeded
        override fun upload(localPath: String, remotePath: String) { uploaded.add(remotePath) }
        override fun download(remotePath: String, localPath: String) {
            downloaded.add(remotePath)
            File(localPath).writeText("downloaded artifact")
        }
        override fun delete(remotePath: String, timeoutMs: Int) { deleted.add(remotePath) }
    }
}
