/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class CudaGdbRunSpecTest {

    private fun localToolchain(): ResolvedToolchain =
        ResolvedToolchain(ToolchainProfile.local(), IdentityPathMapper())

    private fun pluginSshToolchain(host: String = "gpu.example"): ResolvedToolchain =
        ResolvedToolchain(
            ToolchainProfile(
                id = "ssh",
                name = "SSH GPU",
                kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
                remote = ToolchainRemoteSettings(host = host, user = "alice")
            ),
            IdentityPathMapper()
        )

    private fun ready(resolution: CudaGdbRunSpec.Resolution): CudaGdbRunSpec.Resolution.Ready =
        assertInstanceOf(CudaGdbRunSpec.Resolution.Ready::class.java, resolution)

    private fun failure(resolution: CudaGdbRunSpec.Resolution): CudaGdbRunSpec.Resolution.Failure =
        assertInstanceOf(CudaGdbRunSpec.Resolution.Failure::class.java, resolution)

    @Test
    fun `local launch builds the same command as the terminal action`() {
        val spec = CudaGdbRunSpec(
            mode = CudaGdbRunMode.LAUNCH,
            executable = "/repo/build/app",
            programArguments = "--image input.ppm 42",
            workingDirectory = "/repo/build",
            gdbPath = "/usr/local/cuda/bin/cuda-gdb",
            extraArguments = "-q -nx",
            presets = CudaGdbStartupPresets(noPagination = true, runOnStart = true)
        )

        val result = ready(spec.resolve(localToolchain(), resolvedGdb = null))

        assertEquals(
            listOf(
                "/usr/local/cuda/bin/cuda-gdb", "-q", "-nx",
                "-ex", "set pagination off",
                "-ex", "run",
                "--args", "/repo/build/app", "--image", "input.ppm", "42"
            ),
            result.request.command
        )
        assertEquals(File("/repo/build"), result.request.workDirectory)
        assertEquals("cuda-gdb: app", result.request.title)
        assertNull(result.request.mapper)
    }

    @Test
    fun `local launch falls back to resolved gdb and executable parent directory`() {
        val spec = CudaGdbRunSpec(
            mode = CudaGdbRunMode.LAUNCH,
            executable = "/repo/build/app"
        )

        val result = ready(spec.resolve(localToolchain(), resolvedGdb = "cuda-gdb"))

        assertEquals(listOf("cuda-gdb", "--args", "/repo/build/app"), result.request.command)
        assertEquals(File("/repo/build"), result.request.workDirectory)
    }

    @Test
    fun `local attach builds attach command and refuses invalid pid`() {
        val spec = CudaGdbRunSpec(
            mode = CudaGdbRunMode.ATTACH,
            pid = "4242",
            gdbPath = "cuda-gdb",
            quiet = true,
            presets = CudaGdbStartupPresets(breakOnLaunch = true, runOnStart = true)
        )

        val result = ready(spec.resolve(localToolchain(), resolvedGdb = null))

        assertEquals(
            listOf(
                "cuda-gdb", "-q",
                "-ex", "set cuda break_on_launch application",
                "-p", "4242"
            ),
            result.request.command
        )
        assertEquals("cuda-gdb: attach PID 4242", result.request.title)
        assertTrue(result.request.header!!.contains("PID 4242"))
    }

    @Test
    fun `attach validation rejects bad pid`() {
        val spec = CudaGdbRunSpec(mode = CudaGdbRunMode.ATTACH, pid = "abc", gdbPath = "cuda-gdb")

        val result = failure(spec.resolve(localToolchain(), resolvedGdb = null))

        assertTrue(result.message.contains("digits"))
    }

    @Test
    fun `plugin ssh launch maps paths and uses ssh command`() {
        val toolchain = ResolvedToolchain(
            ToolchainProfile(
                id = "ssh",
                name = "SSH GPU",
                kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
                remote = ToolchainRemoteSettings(host = "gpu.example", user = "alice")
            ),
            PrefixPathMapper("/local/ws", "/mnt/ws")
        )
        val spec = CudaGdbRunSpec(
            mode = CudaGdbRunMode.LAUNCH,
            executable = "/local/ws/build/app",
            programArguments = "/local/ws/data/input.bin",
            workingDirectory = "/local/ws/build",
            gdbPath = "cuda-gdb"
        )

        val result = ready(spec.resolve(toolchain, resolvedGdb = null))

        assertEquals("ssh", result.request.command.first())
        assertTrue(result.request.command.contains("-tt"))
        val remoteCommand = result.request.command.last()
        assertTrue(remoteCommand.contains("cd /mnt/ws/build && exec cuda-gdb --args /mnt/ws/build/app /mnt/ws/data/input.bin"))
        assertEquals("cuda-gdb: app @ gpu.example", result.request.title)
        assertEquals(toolchain.mapper, result.request.mapper)
    }

    @Test
    fun `plugin ssh attach uses remote attach plan`() {
        val spec = CudaGdbRunSpec(
            mode = CudaGdbRunMode.ATTACH,
            pid = "77",
            gdbPath = "cuda-gdb",
            quiet = true
        )

        val result = ready(spec.resolve(pluginSshToolchain(), resolvedGdb = null))

        val remoteCommand = result.request.command.last()
        assertTrue(remoteCommand.contains("cuda-gdb -q -p 77"), remoteCommand)
        assertTrue(remoteCommand.contains("-p 77"), remoteCommand)
        assertEquals("cuda-gdb: attach PID 77 @ gpu.example", result.request.title)
    }

    @Test
    fun `clion ssh is refused with actionable message`() {
        val toolchain = ResolvedToolchain(
            ToolchainProfile(id = "clion", name = "CLion", kind = ToolchainKind.CLION_SSH_DEFAULT),
            IdentityPathMapper()
        )
        val spec = CudaGdbRunSpec(mode = CudaGdbRunMode.LAUNCH, executable = "/x", gdbPath = "cuda-gdb")

        val result = failure(spec.resolve(toolchain, resolvedGdb = null))

        assertTrue(result.message.contains("CLion"))
        assertTrue(result.message.contains("Plugin SSH"))
    }

    @Test
    fun `missing executable or gdb is reported`() {
        val launch = CudaGdbRunSpec(mode = CudaGdbRunMode.LAUNCH, executable = "", gdbPath = "cuda-gdb")
        val noGdb = CudaGdbRunSpec(mode = CudaGdbRunMode.LAUNCH, executable = "/x/app")

        assertTrue(failure(launch.resolve(localToolchain(), null)).message.contains("executable"))
        assertTrue(failure(noGdb.resolve(localToolchain(), null)).message.contains("cuda-gdb"))
    }

    @Test
    fun `clion ssh refusal message is the full actionable text`() {
        val toolchain = ResolvedToolchain(
            ToolchainProfile(id = "clion", name = "CLion", kind = ToolchainKind.CLION_SSH_DEFAULT),
            IdentityPathMapper()
        )
        val spec = CudaGdbRunSpec(mode = CudaGdbRunMode.LAUNCH, executable = "/x", gdbPath = "cuda-gdb")

        val result = failure(spec.resolve(toolchain, resolvedGdb = null))

        assertEquals(CudaGdbRunMessages.CLION_REMOTE_REFUSAL, result.message)
    }

    @Test
    fun `attach without a pid is rejected before any command is built`() {
        val spec = CudaGdbRunSpec(mode = CudaGdbRunMode.ATTACH, gdbPath = "cuda-gdb")

        val localResult = failure(spec.resolve(localToolchain(), resolvedGdb = null))
        val remoteResult = failure(spec.resolve(pluginSshToolchain(), resolvedGdb = null))

        assertEquals("Enter the PID of a running process", localResult.message)
        assertEquals("Enter the PID of a running process", remoteResult.message)
    }

    @Test
    fun `session headers carry backend identity and working directory`() {
        val remoteLaunch = CudaGdbRunSpec(
            mode = CudaGdbRunMode.LAUNCH,
            executable = "/srv/build/app",
            workingDirectory = "/srv/build",
            gdbPath = "cuda-gdb"
        )

        val remote = ready(remoteLaunch.resolve(pluginSshToolchain(), resolvedGdb = null))
        val remoteHeader = remote.request.header!!
        assertTrue(remoteHeader.contains("Plugin SSH backend (SSH GPU)"), remoteHeader)
        assertTrue(remoteHeader.contains("host gpu.example"), remoteHeader)
        assertTrue(remoteHeader.contains("working directory /srv/build"), remoteHeader)
        assertNull(remote.request.workDirectory)

        val localAttach = CudaGdbRunSpec(mode = CudaGdbRunMode.ATTACH, pid = "4242", gdbPath = "cuda-gdb")

        val local = ready(localAttach.resolve(localToolchain(), resolvedGdb = null))

        assertEquals("Attach to PID 4242 (local)", local.request.header)
        assertNull(local.request.workDirectory)
    }

    @Test
    fun `local mode missing gdb reports the toolkit fix without a host`() {
        val spec = CudaGdbRunSpec(mode = CudaGdbRunMode.LAUNCH, executable = "/repo/build/app")

        val result = failure(spec.resolve(localToolchain(), resolvedGdb = null))

        assertEquals(
            "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in the run configuration.",
            result.message
        )
    }
}
