/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.ssh

import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.gpudev.toolchain.debug.CudaGdbAttachCommand
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper

class CudaGdbRemoteCommandTest {

    private val remote = ToolchainRemoteSettings(host = "gpu.example", user = "alice")

    private fun ready(plan: CudaGdbRemoteCommand.Plan): CudaGdbRemoteCommand.Plan.Ready =
        assertInstanceOf(CudaGdbRemoteCommand.Plan.Ready::class.java, plan)

    private fun failure(plan: CudaGdbRemoteCommand.Plan): CudaGdbRemoteCommand.Plan.Failure =
        assertInstanceOf(CudaGdbRemoteCommand.Plan.Failure::class.java, plan)

    @Suppress("LongParameterList")
    private fun plan(
        remote: ToolchainRemoteSettings = this.remote,
        mapper: PathMapper = IdentityPathMapper(),
        gdb: String = "cuda-gdb",
        extraArguments: String = "",
        executable: String = "/ws/build/app",
        programArguments: String = "",
        workDirectory: String? = "/ws/build",
        presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
    ): CudaGdbRemoteCommand.Plan = CudaGdbRemoteCommand.plan(
        remote = remote,
        mapper = mapper,
        gdb = gdb,
        extraArguments = extraArguments,
        executable = executable,
        programArguments = programArguments,
        workDirectory = workDirectory,
        presets = presets
    )

    @Suppress("LongParameterList")
    private fun attachPlan(
        remote: ToolchainRemoteSettings = this.remote,
        mapper: PathMapper = IdentityPathMapper(),
        gdb: String = "cuda-gdb",
        extraArguments: String = "",
        pid: Long = 4242L,
        quiet: Boolean = false,
        presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
    ): CudaGdbRemoteCommand.Plan = CudaGdbRemoteCommand.planAttach(
        remote = remote,
        mapper = mapper,
        gdb = gdb,
        extraArguments = extraArguments,
        pid = pid,
        quiet = quiet,
        presets = presets
    )

    @Test
    fun `identity mapping keeps local paths and forces an interactive ssh terminal`() {
        val result = ready(
            plan(
                gdb = "/usr/local/cuda/bin/cuda-gdb",
                extraArguments = "-q -nx",
                programArguments = "--image input.ppm 42"
            )
        )

        assertEquals(
            "cd /ws/build && exec /usr/local/cuda/bin/cuda-gdb -q -nx --args /ws/build/app --image input.ppm 42",
            result.remoteCommand
        )
        assertEquals("/ws/build/app", result.remoteExecutable)
        assertEquals("/ws/build", result.remoteDirectory)
        assertEquals(
            listOf(
                "ssh", "-tt",
                "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=10",
                "-p", "22",
                "alice@gpu.example",
                "cd /ws/build && exec /usr/local/cuda/bin/cuda-gdb -q -nx --args /ws/build/app --image input.ppm 42"
            ),
            result.commandLine
        )
    }

    @Test
    fun `prefix mapping translates the executable, the directory and path-like arguments`() {
        val mapper = PrefixPathMapper("/local/ws", "/mnt/ws")
        val result = ready(
            plan(
                mapper = mapper,
                executable = "/local/ws/build/app",
                workDirectory = "/local/ws/build",
                programArguments = "\"/local/ws/data/input one.ppm\" /etc/hosts 42"
            )
        )

        assertEquals("/mnt/ws/build/app", result.remoteExecutable)
        assertEquals("/mnt/ws/build", result.remoteDirectory)
        assertEquals(
            "cd /mnt/ws/build && exec cuda-gdb --args /mnt/ws/build/app " +
                "'/mnt/ws/data/input one.ppm' /etc/hosts 42",
            result.remoteCommand
        )
    }

    @Test
    fun `a windows local root maps to the posix remote root`() {
        val mapper = PrefixPathMapper("C:\\ws", "/mnt/ws", caseSensitive = false)

        val result = ready(
            plan(mapper = mapper, executable = "C:\\ws\\build\\app.exe", workDirectory = "C:\\ws\\build")
        )

        assertEquals("/mnt/ws/build/app.exe", result.remoteExecutable)
        assertEquals("cd /mnt/ws/build && exec cuda-gdb --args /mnt/ws/build/app.exe", result.remoteCommand)
    }

    @Test
    fun `program arguments are quoted for the remote shell`() {
        val result = ready(plan(programArguments = "\"it's a file\""))

        assertEquals("cd /ws/build && exec cuda-gdb --args /ws/build/app 'it'\\''s a file'", result.remoteCommand)
    }

    @Test
    fun `bare gdb names are resolved by the remote shell, not by the mapper`() {
        val result = ready(
            plan(
                mapper = PrefixPathMapper("/local/ws", "/mnt/ws"),
                gdb = "cuda-gdb",
                executable = "/local/ws/build/app",
                workDirectory = "/local/ws/build"
            )
        )

        assertEquals("cd /mnt/ws/build && exec cuda-gdb --args /mnt/ws/build/app", result.remoteCommand)
    }

    @Test
    fun `blank target and directory omit the cd`() {
        val result = ready(plan(remote = ToolchainRemoteSettings(host = "gpu.example"), workDirectory = null))

        assertNull(result.remoteDirectory)
        assertEquals("cuda-gdb --args /ws/build/app", result.remoteCommand)
    }

    @Test
    fun `the profile remote working root applies when no directory is given`() {
        val withTarget = ready(
            plan(
                remote = ToolchainRemoteSettings(host = "gpu.example", target = "/deploy/project"),
                workDirectory = "   "
            )
        )

        assertEquals("/deploy/project", withTarget.remoteDirectory)
        assertEquals("cd /deploy/project && exec cuda-gdb --args /ws/build/app", withTarget.remoteCommand)
    }

    @Test
    fun `an executable outside the mapping fails instead of running a local path remotely`() {
        val result = failure(plan(mapper = PrefixPathMapper("/local/ws", "/mnt/ws"), executable = "/other/app"))

        assertTrue(result.message.contains("/other/app"))
        assertTrue(result.message.contains("gpu.example"))
        assertTrue(result.message.contains("path mapping"))
    }

    @Test
    fun `an unmappable working directory fails with a clear message`() {
        val result = failure(
            plan(
                mapper = PrefixPathMapper("/local/ws", "/mnt/ws"),
                executable = "/local/ws/build/app",
                workDirectory = "/tmp/elsewhere"
            )
        )

        assertTrue(result.message.contains("/tmp/elsewhere"))
    }

    @Test
    fun `ssh options from the profile are concatenated and the destination stays last`() {
        val configured = ToolchainRemoteSettings(
            host = "gpu.example",
            port = 2222,
            user = "alice",
            identityFile = "/home/alice/.ssh/id ed25519",
            extraSshOptions = "-o StrictHostKeyChecking=no -o 'ProxyCommand=ssh jump nc %h %p'",
            connectTimeoutSeconds = 7
        )

        val result = ready(plan(remote = configured))

        assertEquals(
            listOf(
                "ssh",
                "-tt",
                "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=7",
                "-p", "2222",
                "-i", "/home/alice/.ssh/id ed25519",
                "-o", "StrictHostKeyChecking=no",
                "-o", "ProxyCommand=ssh jump nc %h %p",
                "alice@gpu.example",
                "cd /ws/build && exec cuda-gdb --args /ws/build/app"
            ),
            result.commandLine
        )
    }

    @Test
    fun `empty inputs fail instead of building a broken command`() {
        assertTrue(failure(plan(remote = ToolchainRemoteSettings())).message.contains("no host"))
        assertTrue(failure(plan(gdb = "  ")).message.contains("cuda-gdb was not found"))
        assertTrue(failure(plan(executable = "")).message.contains("executable"))
    }

    @Test
    fun `invalid ssh settings become a failure instead of an exception`() {
        assertTrue(
            failure(plan(remote = ToolchainRemoteSettings(host = "gpu.example", port = 0))).message
                .contains("port")
        )
        assertTrue(
            failure(
                plan(remote = ToolchainRemoteSettings(host = "gpu.example", extraSshOptions = "-o 'unterminated"))
            ).message.contains("Unbalanced quote")
        )
    }

    @Test
    fun `attach runs cuda-gdb with -p and no executable or --args`() {
        val result = ready(attachPlan(gdb = "/usr/local/cuda/bin/cuda-gdb"))

        assertNull(result.remoteExecutable)
        assertNull(result.remoteDirectory)
        assertEquals("/usr/local/cuda/bin/cuda-gdb -p 4242", result.remoteCommand)
        assertFalse(result.remoteCommand.contains("--args"))
        assertEquals(
            listOf(
                "ssh", "-tt",
                "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=10",
                "-p", "22",
                "alice@gpu.example",
                "/usr/local/cuda/bin/cuda-gdb -p 4242"
            ),
            result.commandLine
        )
    }

    @Test
    fun `attach uses only the profile working root for cd`() {
        val result = ready(
            attachPlan(remote = ToolchainRemoteSettings(host = "gpu.example", target = "/deploy/project"))
        )

        assertEquals("/deploy/project", result.remoteDirectory)
        assertEquals("cd /deploy/project && exec cuda-gdb -p 4242", result.remoteCommand)
    }

    @Test
    fun `attach keeps quiet first, extra flags in order and the pid last`() {
        val result = ready(attachPlan(extraArguments = "-nx --nh", quiet = true))

        assertEquals("cuda-gdb -q -nx --nh -p 4242", result.remoteCommand)
    }

    @Test
    fun `attach maps an absolute cuda-gdb path but leaves a bare name alone`() {
        val mapped = ready(
            attachPlan(
                mapper = PrefixPathMapper("/local/ws", "/mnt/ws"),
                gdb = "/local/ws/cuda/bin/cuda-gdb"
            )
        )
        val bare = ready(attachPlan(gdb = "cuda-gdb"))

        assertEquals("/mnt/ws/cuda/bin/cuda-gdb -p 4242", mapped.remoteCommand)
        assertEquals("cuda-gdb -p 4242", bare.remoteCommand)
    }

    @Test
    fun `attach fails when cuda-gdb lives outside the shared mapping`() {
        val result = failure(
            attachPlan(mapper = PrefixPathMapper("/local/ws", "/mnt/ws"), gdb = "/opt/other/cuda-gdb")
        )

        assertTrue(result.message.contains("/opt/other/cuda-gdb"))
        assertTrue(result.message.contains("path mapping"))
    }

    @Test
    fun `attach rejects a blank host, a missing cuda-gdb and an invalid pid`() {
        assertTrue(failure(attachPlan(remote = ToolchainRemoteSettings())).message.contains("no host"))
        assertTrue(failure(attachPlan(gdb = "  ")).message.contains("cuda-gdb was not found"))
        assertTrue(failure(attachPlan(pid = 0)).message.contains("PID"))
        assertTrue(failure(attachPlan(pid = -1)).message.contains("PID"))
        assertTrue(
            failure(attachPlan(pid = CudaGdbAttachCommand.MAX_PID + 1)).message.contains("PID")
        )
    }

    @Test
    fun `attach quotes extra arguments for the remote shell`() {
        val result = ready(attachPlan(extraArguments = "--dir \"it's here\""))

        assertEquals("cuda-gdb --dir 'it'\\''s here' -p 4242", result.remoteCommand)
    }

    @Test
    fun `launch presets are quoted -ex pairs before --args`() {
        val result = ready(
            plan(
                extraArguments = "-q",
                presets = CudaGdbStartupPresets(breakOnLaunch = true, runOnStart = true)
            )
        )

        assertEquals(
            "cd /ws/build && exec cuda-gdb -q -ex 'set cuda break_on_launch application' -ex run " +
                "--args /ws/build/app",
            result.remoteCommand
        )
    }

    @Test
    fun `attach presets stay before -p and never add run`() {
        val result = ready(
            attachPlan(
                quiet = true,
                presets = CudaGdbStartupPresets(noPagination = true, breakOnError = true, runOnStart = true)
            )
        )

        assertEquals(
            "cuda-gdb -q -ex 'set pagination off' -ex 'set cuda api_failures stop' -p 4242",
            result.remoteCommand
        )
        assertFalse(result.remoteCommand.contains("-ex run"))
    }

    @Test
    fun `attach turns invalid ssh settings into a failure`() {
        assertTrue(
            failure(attachPlan(remote = ToolchainRemoteSettings(host = "gpu.example", port = 0)))
                .message.contains("port")
        )
    }

    @Test
    fun `an absolute cuda-gdb path outside the mapping fails and names the path and the host`() {
        val result = failure(
            plan(
                mapper = PrefixPathMapper("/local/ws", "/mnt/ws"),
                gdb = "/opt/cuda/bin/cuda-gdb",
                executable = "/local/ws/build/app",
                workDirectory = "/local/ws/build"
            )
        )

        assertTrue(result.message.contains("/opt/cuda/bin/cuda-gdb"))
        assertTrue(result.message.contains("gpu.example"))
        assertTrue(result.message.contains("path mapping"))
    }

    @Test
    fun `an ssh port outside 1 to 65535 becomes a failure for launch and attach`() {
        val tooHigh = failure(plan(remote = ToolchainRemoteSettings(host = "gpu.example", port = 65536)))
        val negative = failure(
            attachPlan(remote = ToolchainRemoteSettings(host = "gpu.example", port = -1))
        )

        assertTrue(tooHigh.message.contains("port"))
        assertTrue(tooHigh.message.contains("65536"))
        assertTrue(negative.message.contains("port"))
        assertTrue(negative.message.contains("-1"))
    }

    @Test
    fun `blank inputs are rejected in host, executable then cuda-gdb order`() {
        val noHost = failure(
            plan(remote = ToolchainRemoteSettings(host = "   "), executable = "  ", gdb = "  ")
        )
        val noExecutable = failure(plan(executable = "  ", gdb = "  "))
        val noGdb = failure(plan(gdb = "  "))

        assertTrue(noHost.message.contains("no host"))
        assertTrue(noExecutable.message.contains("executable"))
        assertTrue(noGdb.message.contains("cuda-gdb was not found"))
    }

    @Test
    fun `attach accepts the maximum pid but rejects anything beyond the range`() {
        val atBoundary = ready(attachPlan(pid = CudaGdbAttachCommand.MAX_PID))
        val beyond = failure(attachPlan(pid = Long.MAX_VALUE))

        assertEquals("cuda-gdb -p 4194304", atBoundary.remoteCommand)
        assertTrue(beyond.message.contains("1..${CudaGdbAttachCommand.MAX_PID}"))
    }
}
