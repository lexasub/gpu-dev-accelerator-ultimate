/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.launch

import com.gpudev.hostkit.debug.NativeDebugSpec
import com.gpudev.hostkit.debug.NativeDebuggerKind
import com.gpudev.hostkit.remote.PrefixPathMapper
import com.gpudev.toolchain.debug.CudaGdbCommandBuilder
import com.gpudev.toolchain.exec.asRemoteTarget
import com.gpudev.toolchain.ssh.CudaGdbRemoteCommand
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Proves that the shared launch shape matches the argv the two existing interactive backends already
 * produce. `LaunchPlan` is the component that replaces the duplicated "wrap into `ssh -tt`" code;
 * until the call sites are rewired, these tests pin both builders to the same output.
 */
class LaunchPlanTest {

    private val remote = ToolchainRemoteSettings(
        host = "gpu.example",
        port = 2222,
        user = "alice",
        target = "/deploy",
        identityFile = "/home/alice/.ssh/id_ed25519",
        extraSshOptions = "-o StrictHostKeyChecking=no",
        connectTimeoutSeconds = 7
    )

    private val mapper = PrefixPathMapper("/local", "/remote")

    @Test
    fun `over ssh reproduces the interactive cuda-gdb argv`() {
        val plan = CudaGdbRemoteCommand.plan(
            remote = remote,
            mapper = mapper,
            gdb = "/local/cuda/bin/cuda-gdb",
            extraArguments = "-q",
            executable = "/local/build/app",
            programArguments = "--scene /local/assets/scene.gltf",
            workDirectory = "/local/build",
            sshExecutable = "/usr/bin/ssh"
        ) as CudaGdbRemoteCommand.Plan.Ready

        val tokens = CudaGdbCommandBuilder.build(
            gdb = "/remote/cuda/bin/cuda-gdb",
            extraArguments = "-q",
            executable = "/remote/build/app",
            programArguments = listOf("--scene", "/remote/assets/scene.gltf")
        )
        val launch = LaunchPlan.overSsh(remote.asRemoteTarget(), tokens, "/remote/build", "/usr/bin/ssh")

        assertEquals(plan.commandLine, launch.command)
        assertEquals(plan.remoteCommand, launch.display)
        assertNull(launch.workDirectory)
        assertEquals("-tt", launch.command[1])
    }

    @Test
    fun `over ssh reproduces the plugin ssh native debug argv`() {
        val spec = NativeDebugSpec(
            kind = NativeDebuggerKind.GDB,
            debuggerPath = "/local/bin/gdb",
            executable = "/local/build/app",
            programArguments = listOf("--frames", "10"),
            workingDirectory = "/local/build"
        )
        val target = LaunchTarget.SharedFilesystem(remote.asRemoteTarget(), mapper, "Local alias")
        val ready = spec.resolve(target) as NativeDebugSpec.Resolution.Ready

        val expected = LaunchPlan.overSsh(
            target.remote,
            listOf("/remote/bin/gdb", "--args", "/remote/build/app", "--frames", "10"),
            "/remote/build"
        )

        assertEquals(expected.command, ready.request.command)
        assertEquals(expected.display, ready.commandDisplay)
        assertNull(ready.request.workDirectory)
        assertEquals(mapper, ready.request.mapper)
    }

    @Test
    fun `local plan keeps the argv and the working directory`() {
        val plan = LaunchPlan.local(listOf("gdb", "--args", "/ws/app"), File("/ws"))

        assertEquals(listOf("gdb", "--args", "/ws/app"), plan.command)
        assertEquals(File("/ws"), plan.workDirectory)
        assertEquals("gdb --args /ws/app", plan.display)
    }
}
