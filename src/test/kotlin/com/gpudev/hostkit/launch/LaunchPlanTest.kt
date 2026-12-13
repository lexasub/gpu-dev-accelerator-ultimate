/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.launch

import com.gpudev.hostkit.debug.NativeDebugSpec
import com.gpudev.hostkit.debug.NativeDebuggerKind
import com.gpudev.hostkit.remote.PrefixPathMapper
import com.gpudev.toolchain.exec.asRemoteTarget
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Pins the shared launch shape.
 *
 * `LaunchPlan` owns the "wrap argv into `ssh -tt`" line for every backend, so these tests assert the
 * produced argv literally: option order, the `-tt` placement before the destination, the single
 * quoted remote command, and the remote `cd`. The domain call sites (cuda-gdb, native debugger) keep
 * their own literal assertions, so a change here surfaces there too.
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
    fun `over ssh requests a tty and applies the directory inside the remote command`() {
        val tokens = listOf("/remote/cuda/bin/cuda-gdb", "-q", "--args", "/remote/build/app")

        val launch = LaunchPlan.overSsh(remote.asRemoteTarget(), tokens, "/remote/build", "/usr/bin/ssh")

        assertEquals(
            listOf(
                "/usr/bin/ssh", "-tt",
                "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=7",
                "-p", "2222",
                "-i", "/home/alice/.ssh/id_ed25519",
                "-o", "StrictHostKeyChecking=no",
                "alice@gpu.example",
                "cd /remote/build && exec /remote/cuda/bin/cuda-gdb -q --args /remote/build/app"
            ),
            launch.command
        )
        assertEquals(
            "cd /remote/build && exec /remote/cuda/bin/cuda-gdb -q --args /remote/build/app",
            launch.display
        )
        // The directory travels inside the ssh command; the local process must not chdir into it.
        assertNull(launch.workDirectory)
    }

    @Test
    fun `over ssh falls back to the profile working root`() {
        val launch = LaunchPlan.overSsh(remote.asRemoteTarget(), listOf("true"), null)

        assertEquals("ssh", launch.command.first())
        assertEquals("cd /deploy && exec true", launch.display)
    }

    @Test
    fun `over ssh quotes the remote command as one argument`() {
        val launch = LaunchPlan.overSsh(remote.asRemoteTarget(), listOf("echo", "it's here"), null)

        assertEquals("cd /deploy && exec echo 'it'\\''s here'", launch.command.last())
        assertEquals(launch.command.last(), launch.display)
    }

    @Test
    fun `plugin ssh native debug produces the shared launch shape`() {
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

    @Test
    fun `local plan quotes arguments for display only`() {
        val plan = LaunchPlan.local(listOf("gdb", "--args", "/ws/my app"), null)

        assertEquals(listOf("gdb", "--args", "/ws/my app"), plan.command)
        assertEquals("gdb --args '/ws/my app'", plan.display)
        assertTrue(plan.workDirectory == null)
    }
}
