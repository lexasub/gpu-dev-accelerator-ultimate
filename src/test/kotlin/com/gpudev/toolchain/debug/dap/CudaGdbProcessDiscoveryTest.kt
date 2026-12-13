/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaGdbProcessDiscoveryTest {

    private val psOutput = """
        PID COMMAND         COMMAND
       4242 python3         python3 train.py
          1 systemd         /sbin/init
    """.trimIndent()

    private val nvidiaSmiOutput = "4242, /usr/local/bin/python3, 512 MiB"

    private fun ready(result: CudaGdbProcessDiscovery.Result): CudaGdbProcessDiscovery.Snapshot =
        assertInstanceOf(CudaGdbProcessDiscovery.Result.Ready::class.java, result).snapshot

    private fun failure(result: CudaGdbProcessDiscovery.Result): String =
        assertInstanceOf(CudaGdbProcessDiscovery.Result.Failure::class.java, result).message

    private fun result(exitCode: Int, stdout: String = "", stderr: String = "", timedOut: Boolean = false) =
        ToolResult(exitCode, stdout, stderr, timedOut)

    @Test
    fun `parse combines GPU rows first with the full process list`() {
        val snapshot = ready(
            CudaGdbProcessDiscovery.parse(result(0, psOutput), result(0, nvidiaSmiOutput), host = "gpu.example")
        )

        assertEquals(listOf(4242, 1), snapshot.processes.map { it.pid })
        assertEquals(1, snapshot.gpuProcesses.size)
        assertEquals("512 MiB", snapshot.processes[0].usedMemory)
        assertEquals("python3 train.py", snapshot.processes[0].commandLine)
        assertEquals("host gpu.example", snapshot.targetLabel)
        assertTrue(snapshot.warnings.isEmpty())
    }

    @Test
    fun `missing nvidia-smi degrades to all processes plus a warning`() {
        val snapshot = ready(CudaGdbProcessDiscovery.parse(result(0, psOutput), result(127, stderr = "not found")))

        // Without GPU rows the merge sorts by PID; the GPU-first order only applies when a
        // process is actually known to own the GPU.
        assertEquals(listOf(1, 4242), snapshot.processes.map { it.pid })
        assertTrue(snapshot.processes.none { it.gpu })
        assertEquals(1, snapshot.warnings.size)
        assertTrue(snapshot.warnings.single().contains("not found"))
        assertTrue(snapshot.warnings.single().contains("this machine"))
    }

    @Test
    fun `timed out nvidia-smi is reported as a warning`() {
        val snapshot = ready(CudaGdbProcessDiscovery.parse(result(0, psOutput), result(-1, timedOut = true)))

        assertTrue(snapshot.warnings.single().contains("timed out"))
    }

    @Test
    fun `failed ps is a hard failure with the remote label`() {
        val message = failure(
            CudaGdbProcessDiscovery.parse(result(1, stderr = "ps: illegal option"), result(0), host = "gpu.example")
        )

        assertTrue(message.contains("host gpu.example"))
        assertTrue(message.contains("ps: illegal option"))
    }

    @Test
    fun `timed out ps suggests the timeout setting`() {
        val message = failure(CudaGdbProcessDiscovery.parse(result(-1, timedOut = true), result(0)))

        assertTrue(message.contains("timed out"))
        assertTrue(message.contains("this machine"))
    }

    @Test
    fun `CLion remote toolchain is refused without running a command`() {
        val toolchain = ResolvedToolchain(
            ToolchainProfile(id = "clion", name = "CLion remote", kind = ToolchainKind.CLION_SSH_DEFAULT),
            IdentityPathMapper()
        )

        val message = failure(CudaGdbProcessDiscovery.discover(toolchain))

        assertTrue(message.contains("CLion"))
        assertTrue(message.contains("Plugin SSH"))
        assertEquals(CudaGdbDapRemoteSupport.CLION_REFUSAL, message)
    }

    @Test
    fun `plugin SSH without a host fails before contacting anything`() {
        val toolchain = ResolvedToolchain(
            ToolchainProfile(
                id = "ssh",
                name = "SSH GPU",
                kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
                remote = ToolchainRemoteSettings(host = " ")
            ),
            IdentityPathMapper()
        )

        val message = failure(CudaGdbProcessDiscovery.discover(toolchain))

        assertTrue(message.contains("SSH GPU"))
        assertTrue(message.contains("Settings | Tools | GPU Dev Accelerator"))
    }
}
