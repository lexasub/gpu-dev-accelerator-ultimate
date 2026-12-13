/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.intellij.openapi.project.Project
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.CommandShell
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import java.io.File
import java.io.IOException

class ToolExecutionRouterTest {

    @Test
    fun `routes local profiles to the local adapter`() {
        val local = FakeAdapter()
        val remote = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val router = ToolExecutionRouter(local, { remote }, { state(ToolchainProfile(id = "local", kind = ToolchainKind.LOCAL)) })

        assertSame(local, router.adapter(project))
    }

    @Test
    fun `routes CLion profiles through the CLion adapter with a local fallback`() {
        val local = FakeAdapter()
        val remote = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val profile = ToolchainProfile(id = "clion", kind = ToolchainKind.CLION_SSH_DEFAULT)
        val available = ToolExecutionRouter(local, { remote }, { state(profile) })
        val unavailable = ToolExecutionRouter(local, { null }, { state(profile) })

        assertSame(remote, available.adapter(project))
        assertSame(local, unavailable.adapter(project))
    }

    @Test
    fun `routes plugin SSH profiles to the plugin transport`() {
        val project = mockk<Project>(relaxed = true)
        val profile = ToolchainProfile(
            id = "plugin",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
            remote = ToolchainRemoteSettings(host = "gpu.example")
        )
        val router = ToolExecutionRouter(FakeAdapter(), { null }, { state(profile) })

        assertTrue(router.adapter(project) is RemoteToolExecutionAdapter)
    }

    @Test
    fun `falls back to local when a plugin SSH profile has no host`() {
        val local = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val profile = ToolchainProfile(id = "plugin", kind = ToolchainKind.PLUGIN_SSH_SHARED_FS)
        val router = ToolExecutionRouter(local, { null }, { state(profile) })

        assertSame(local, router.adapter(project))
    }

    @Test
    fun `resolved toolchain decides routing instead of the stored selection`() {
        val local = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val localProfile = ToolchainProfile.local()
        val remoteProfile = ToolchainProfile(
            id = "plugin",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
            remote = ToolchainRemoteSettings(host = "gpu.example")
        )
        val storedLocal = ToolExecutionRouter(local, { null }, { state(localProfile) })
        val storedRemote = ToolExecutionRouter(local, { null }, { state(remoteProfile) })

        assertTrue(
            storedLocal.adapter(project, ResolvedToolchain(remoteProfile, IdentityPathMapper()))
                is RemoteToolExecutionAdapter
        )
        assertSame(local, storedRemote.adapter(project, ResolvedToolchain(localProfile, IdentityPathMapper())))
    }

    @Test
    fun `local describe renders argv working directory and environment`() {
        val workDir = File("/work/gpu project")

        val line = LocalToolExecutionAdapter(CommandShell.POSIX).describe(
            listOf("/usr/local/cuda/bin/nvcc", "-arch=sm_90", "kernel.cu", "-o", "kernel.o"),
            workDir,
            listOf("CUDA_VISIBLE_DEVICES=0", "TMPDIR=/work/session tmp")
        )

        assertEquals(
            "cd '/work/gpu project' && CUDA_VISIBLE_DEVICES=0 TMPDIR='/work/session tmp' " +
                "/usr/local/cuda/bin/nvcc -arch=sm_90 kernel.cu -o kernel.o",
            line.text
        )
        assertEquals(CommandOrigin.LOCAL, line.origin)
        assertEquals(workDir.absolutePath, line.workDir)
    }

    @Test
    fun `remote run failure is reported as a failed result instead of thrown`() {
        val transport = object : StubTransport() {
            override fun run(
                command: List<String>,
                workDirectory: String?,
                timeoutMs: Int,
                environment: List<String>
            ): ToolResult = throw IOException("ssh: connect to host gpu.example: Connection refused")
        }

        val result = RemoteToolExecutionAdapter(transport)
            .execute(ToolInvocation(listOf("/usr/local/cuda/bin/nvcc", "--version")), 2_000, transferFiles = false)

        assertFalse(result.success)
        assertEquals(-1, result.exitCode)
        assertEquals("ssh: connect to host gpu.example: Connection refused", result.stderr)
        assertFalse(result.timedOut)
        assertTrue(result.steps.isEmpty())
    }

    @Test
    fun `remote staging failure is a failed result and still cleans staged artifacts`() {
        val temporary = File("/tmp/gpudev-shared-output.ptx")
        val transport = object : StubTransport() {
            override fun toRemotePath(localPath: String): String {
                if (localPath.endsWith("kernel.cu")) throw IOException("no mapping for $localPath")
                return super.toRemotePath(localPath)
            }
        }
        val invocation = ToolInvocation(
            listOf("/usr/local/cuda/bin/nvcc", "-ptx", "/tmp/kernel.cu", "-o", temporary.path),
            artifacts = listOf(
                ToolArtifact(temporary, ToolArtifactKind.TEMPORARY_OUTPUT),
                ToolArtifact(File("/tmp/kernel.cu"), ToolArtifactKind.INPUT)
            )
        )

        val result = RemoteToolExecutionAdapter(transport).execute(invocation, 2_000, transferFiles = true)

        assertFalse(result.success)
        assertEquals(-1, result.exitCode)
        assertEquals("no mapping for /tmp/kernel.cu", result.stderr)
        assertEquals(listOf(transport.remoteTemporaryFile), transport.deleted)
    }

    private fun state(profile: ToolchainProfile): GpuDevSettings.State =
        GpuDevSettings.State(profiles = mutableListOf(profile), selectedProfileId = profile.id)

    private class FakeAdapter : ToolExecutionAdapter {
        override fun resolve(configuredPath: String, vararg names: String): String? = null
        override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult =
            ToolResult(0, "", "", false)
        override fun localPath(toolchainPath: String): String = toolchainPath
    }

    private open class StubTransport : RemoteToolTransport {
        val remoteTemporaryFile = "/remote/tmp/gpudev-test.ptx"
        val deleted = mutableListOf<String>()

        override fun resolve(configuredPath: String, vararg names: String): String? = null

        override fun run(
            command: List<String>,
            workDirectory: String?,
            timeoutMs: Int,
            environment: List<String>
        ): ToolResult = ToolResult(0, "", "", false)

        override fun toRemotePath(localPath: String): String = "/remote$localPath"
        override fun toLocalPath(remotePath: String): String? = remotePath.removePrefix("/remote")
        override fun createTemporaryFile(): String = remoteTemporaryFile
        override fun needsTransfer(localPath: String, remotePath: String): Boolean = true

        /** A stub that ignores the bytes; the test asserts the coordinates, not the payload. */
        override fun upload(localPath: String, remotePath: String) = Unit

        /** Same for the return direction: the recorded call is what the test checks. */
        override fun download(remotePath: String, localPath: String) = Unit
        override fun delete(remotePath: String, timeoutMs: Int) { deleted.add(remotePath) }
    }
}
