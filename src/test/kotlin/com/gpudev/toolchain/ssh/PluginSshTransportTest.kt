/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.ssh

import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PluginSshSharedFsTransport
import com.gpudev.hostkit.remote.PrefixPathMapper
import com.gpudev.hostkit.remote.SshCommandLine
import com.gpudev.toolchain.exec.asRemoteTarget

class PluginSshTransportTest {

    @Test
    fun `quotes arguments for a posix shell`() {
        assertEquals("nvcc", SshCommandLine.quote("nvcc"))
        assertEquals("-O3", SshCommandLine.quote("-O3"))
        assertEquals("'\$HOME/k.cu'", SshCommandLine.quote("\$HOME/k.cu"))
        assertEquals("'/opt/my tools/nvcc'", SshCommandLine.quote("/opt/my tools/nvcc"))
        assertEquals("''", SshCommandLine.quote(""))
        assertEquals("'it'\\''s'", SshCommandLine.quote("it's"))
    }

    @Test
    fun `joins argv and changes directory safely`() {
        assertEquals(
            "nvcc -O3 '/tmp/a b.cu'",
            SshCommandLine.remoteCommand(listOf("nvcc", "-O3", "/tmp/a b.cu"), null)
        )
        assertEquals(
            "cd '/tmp/a b' && exec nvcc x",
            SshCommandLine.remoteCommand(listOf("nvcc", "x"), "/tmp/a b")
        )
    }

    @Test
    fun `remote working root applies only when a command has no working directory`() {
        assertEquals("/deploy/project", SshCommandLine.workDirectory(null, "/deploy/project"))
        assertEquals("/deploy/project", SshCommandLine.workDirectory("   ", " /deploy/project "))
        assertEquals("/scoped", SshCommandLine.workDirectory("/scoped", "/deploy/project"))
        assertNull(SshCommandLine.workDirectory(null, " "))
        assertNull(SshCommandLine.workDirectory(null, ""))
        assertEquals(
            "cd /deploy/project && exec nvidia-smi",
            SshCommandLine.remoteCommand(
                listOf("nvidia-smi"),
                SshCommandLine.workDirectory(null, "/deploy/project")
            )
        )
        assertEquals(
            "true",
            SshCommandLine.remoteCommand(listOf("true"), SshCommandLine.workDirectory(null, ""))
        )
    }

    @Test
    fun `builds non-interactive ssh options and destination`() {
        val remote = ToolchainRemoteSettings(
            host = "gpu.example",
            port = 2222,
            user = "alice",
            identityFile = "/home/alice/.ssh/id ed25519",
            extraSshOptions = "-o StrictHostKeyChecking=no -o 'ProxyCommand=ssh jump nc %h %p'",
            connectTimeoutSeconds = 7
        )

        assertEquals(
            listOf(
                "/usr/bin/ssh",
                "-o", "BatchMode=yes",
                "-o", "ConnectTimeout=7",
                "-p", "2222",
                "-i", "/home/alice/.ssh/id ed25519",
                "-o", "StrictHostKeyChecking=no",
                "-o", "ProxyCommand=ssh jump nc %h %p",
                "alice@gpu.example"
            ),
            SshCommandLine.connectionArgs(remote.asRemoteTarget(), "/usr/bin/ssh")
        )
    }

    @Test
    fun `omits the user prefix when no user is configured`() {
        val args = SshCommandLine.connectionArgs(ToolchainRemoteSettings(host = "gpu.example").asRemoteTarget(), "ssh")

        assertEquals(listOf("ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10", "-p", "22", "gpu.example"), args)
    }

    @Test
    fun `rejects an invalid port and unbalanced quoting`() {
        assertThrows(IllegalArgumentException::class.java) {
            SshCommandLine.connectionArgs(ToolchainRemoteSettings(host = "h", port = 0).asRemoteTarget(), "ssh")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SshCommandLine.splitOptions("-o 'unterminated")
        }
    }

    @Test
    fun `transport maps both directions through the shared-filesystem mapper`() {
        val transport = PluginSshSharedFsTransport(
            ToolchainRemoteSettings(host = "gpu.example").asRemoteTarget(),
            PrefixPathMapper("/local/workspace", "/remote/workspace")
        )

        assertEquals("/remote/workspace/src/k.cu", transport.toRemotePath("/local/workspace/src/k.cu"))
        assertEquals("/local/workspace/src/k.cu", transport.toLocalPath("/remote/workspace/src/k.cu"))
        assertNull(transport.toLocalPath("/other/k.cu"))
        assertFalse(transport.needsTransfer("/local/workspace/src/k.cu", "/remote/workspace/src/k.cu"))
        assertThrows(IllegalStateException::class.java) { transport.toRemotePath("/other/k.cu") }
        assertThrows(IllegalStateException::class.java) { transport.upload("/local/a", "/remote/a") }
        assertThrows(IllegalStateException::class.java) { transport.download("/remote/a", "/local/a") }
    }

    @Test
    fun `transport reports a missing host instead of spawning ssh`() {
        val transport = PluginSshSharedFsTransport(ToolchainRemoteSettings().asRemoteTarget(), IdentityPathMapper())

        val result = transport.run(listOf("true"), null, 1_000)

        assertFalse(result.success)
        assertTrue(result.stderr.contains("no host configured"))
    }

    @Test
    fun `quotes arguments with embedded single quotes and newlines`() {
        assertEquals("'line1\nline2'", SshCommandLine.quote("line1\nline2"))
        assertEquals("'trailing\n'", SshCommandLine.quote("trailing\n"))
        assertEquals("'it'\\''s\nok'", SshCommandLine.quote("it's\nok"))
        assertEquals(
            "printf 'first\nsecond' 'it'\\''s'",
            SshCommandLine.remoteCommand(listOf("printf", "first\nsecond", "it's"), null)
        )
    }

    @Test
    fun `splits extra ssh options with mixed quotes and quoted whitespace`() {
        assertEquals(
            listOf(
                "-o", "ProxyCommand=ssh jump nc %h %p",
                "-o", "StrictHostKeyChecking=yes",
                "-J", "jump host",
                "-v"
            ),
            SshCommandLine.splitOptions(
                "-o 'ProxyCommand=ssh jump nc %h %p'   -o \"StrictHostKeyChecking=yes\" -J 'jump host'\t-v"
            )
        )
        assertEquals(listOf("-oKey=a b", "plain"), SshCommandLine.splitOptions("-oKey=\"a b\" plain"))
        assertEquals(listOf(""), SshCommandLine.splitOptions("''"))
        assertEquals(emptyList<String>(), SshCommandLine.splitOptions("  \t\n "))
    }

    @Test
    fun `keeps the environment prefix attached to the executed command after cd`() {
        assertEquals(
            "cd '/opt/build dir' && CUDA_VISIBLE_DEVICES=0,1 MODEL_DIR='/opt/my models' exec nvcc '/tmp/a b.cu'",
            SshCommandLine.remoteCommand(
                listOf("nvcc", "/tmp/a b.cu"),
                "/opt/build dir",
                listOf("CUDA_VISIBLE_DEVICES=0,1", "MODEL_DIR=/opt/my models")
            )
        )
        assertEquals(
            "GREETING='hello world' nvcc",
            SshCommandLine.remoteCommand(listOf("nvcc"), null, listOf("GREETING=hello world"))
        )
    }

    @Test
    fun `rejects every port outside the valid range`() {
        for (port in listOf(-22, 65536, Int.MAX_VALUE)) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                SshCommandLine.connectionArgs(
                    ToolchainRemoteSettings(host = "h", port = port).asRemoteTarget(),
                    "ssh"
                )
            }
            assertTrue(error.message.orEmpty().contains("Invalid SSH port: $port"))
        }

        val edge = SshCommandLine.connectionArgs(
            ToolchainRemoteSettings(host = "h", port = 65535).asRemoteTarget(),
            "ssh"
        )
        assertEquals("65535", edge[edge.indexOf("-p") + 1])
    }
}
