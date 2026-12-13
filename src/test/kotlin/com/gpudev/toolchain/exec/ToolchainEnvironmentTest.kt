/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.CommandShell
import com.gpudev.hostkit.remote.EnvironmentVariables
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.ShellCommandLine
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import com.gpudev.toolchain.diag.ToolchainDiagnostics
import com.gpudev.hostkit.remote.PluginSshSharedFsTransport
import com.gpudev.hostkit.remote.SshCommandLine
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.toolchain.exec.asRemoteTarget

class ToolchainEnvironmentTest {

    @Test
    fun `parses ordered entries and keeps equals inside values`() {
        val parsed = EnvironmentVariables.parse(
            listOf("CUDA_VISIBLE_DEVICES=0", "CONFIG=a=b", "EMPTY=", "  ", "A=1")
        )

        assertEquals(listOf("CUDA_VISIBLE_DEVICES", "CONFIG", "EMPTY", "A"), parsed.map { it.name })
        assertEquals(listOf("0", "a=b", "", "1"), parsed.map { it.value })
    }

    @Test
    fun `reports missing equals blank invalid and duplicate entries`() {
        val problems = EnvironmentVariables.problems(
            listOf("A=1", "B", "=blank", "9X=nope", "A=2", "GOOD=value")
        )

        assertTrue(problems.any { it.contains("line 2") && it.contains("KEY=value") })
        assertTrue(problems.any { it.contains("line 3") && it.contains("empty") })
        assertTrue(problems.any { it.contains("line 4") && it.contains("invalid name") })
        assertTrue(problems.any { it.contains("line 5") && it.contains("duplicate A") })
        assertTrue(problems.none { it.contains("line 6") })
    }

    @Test
    fun `normalizes to valid unique entries with the first duplicate winning`() {
        assertEquals(
            listOf("A=1", "B=two=three"),
            EnvironmentVariables.normalize(listOf(" A=1 ", "", "B=two=three", "A=2", "=bad", "9X=no", "C"))
        )
    }

    @Test
    fun `parse drops entries without an equals sign and blank lines`() {
        val parsed = EnvironmentVariables.parse(listOf("NO_EQUALS", "A=1", "   ", "B"))

        assertEquals(listOf("A"), parsed.map { it.name })
        assertEquals(listOf("1"), parsed.map { it.value })
    }

    @Test
    fun `duplicate keys keep the first value even when the name is padded`() {
        val parsed = EnvironmentVariables.parse(listOf("A=first", "A=second", " B =1", "B=2"))

        assertEquals(listOf("A", "B"), parsed.map { it.name })
        assertEquals(listOf("first", "1"), parsed.map { it.value })
    }

    @Test
    fun `whitespace around the name is trimmed while the value stays verbatim`() {
        val parsed = EnvironmentVariables.parse(listOf("  PATH = /usr/bin: /opt  ", "CFG= x = y "))

        assertEquals(listOf("PATH", "CFG"), parsed.map { it.name })
        assertEquals(listOf(" /usr/bin: /opt", " x = y"), parsed.map { it.value })
    }

    @Test
    fun `renders posix assignments with quoting for spaces and quotes`() {
        val line = SshCommandLine.remoteCommand(
            listOf("nvcc", "a.cu"),
            "/ws",
            listOf("CUDA_VISIBLE_DEVICES=0", "GREETING=hello world", "QUOTED=it's")
        )

        assertEquals(
            "cd /ws && CUDA_VISIBLE_DEVICES=0 GREETING='hello world' QUOTED='it'\\''s' exec nvcc a.cu",
            line
        )
    }

    @Test
    fun `empty environment leaves both renderers unchanged`() {
        assertEquals(
            "cd /ws && exec nvcc a.cu",
            SshCommandLine.remoteCommand(listOf("nvcc", "a.cu"), "/ws", emptyList())
        )
        assertEquals(
            "cd /ws && nvcc a.cu",
            ShellCommandLine.line(listOf("nvcc", "a.cu"), "/ws", CommandShell.POSIX)
        )
    }

    @Test
    fun `local adapter attaches the environment to the program after cd`() {
        val line = LocalToolExecutionAdapter(CommandShell.POSIX).describe(
            listOf("nvcc", "a.cu"),
            File("/ws"),
            listOf("CUDA_VISIBLE_DEVICES=0")
        )

        assertEquals("cd /ws && CUDA_VISIBLE_DEVICES=0 nvcc a.cu", line.text)
        assertEquals(CommandOrigin.LOCAL, line.origin)
    }

    @Test
    fun `windows local line uses set prefixes before cd`() {
        val line = ShellCommandLine.line(
            listOf("nvcc", "a.cu"),
            "C:\\ws",
            CommandShell.WINDOWS,
            listOf("A=hello world", "B=2")
        )

        assertEquals("set \"A=hello world\" && set \"B=2\" && cd /d C:\\ws && nvcc a.cu", line)
    }

    @Test
    fun `secret looking values are redacted in local and remote echoes`() {
        val local = LocalToolExecutionAdapter(CommandShell.POSIX).describe(
            listOf("nvcc", "a.cu"),
            File("/ws"),
            listOf("HF_TOKEN=hf_123", "CUDA_VISIBLE_DEVICES=0")
        )
        assertEquals("cd /ws && HF_TOKEN='***' CUDA_VISIBLE_DEVICES=0 nvcc a.cu", local.text)
        assertFalse(local.text.contains("hf_123"))

        val transport = PluginSshSharedFsTransport(
            ToolchainRemoteSettings(host = "gpu.example").asRemoteTarget(),
            IdentityPathMapper(),
            sshExecutable = "ssh"
        )
        val remote = transport.describe(
            listOf("nvcc", "a.cu"),
            "/ws",
            listOf("HF_TOKEN=hf_123", "CUDA_VISIBLE_DEVICES=0")
        )!!
        assertFalse(remote.text.contains("hf_123"))
        assertTrue(remote.text.contains("'cd /ws && HF_TOKEN='\\''***'\\'' CUDA_VISIBLE_DEVICES=0 exec nvcc a.cu'"))
    }

    @Test
    fun `local execution receives the environment`() {
        assumeTrue(File("/bin/sh").canExecute())

        val result = LocalToolExecutionAdapter(CommandShell.POSIX).execute(
            ToolInvocation(
                listOf("/bin/sh", "-c", "printf %s \"\$GPU_DEV_TEST_ENV\""),
                environment = listOf("GPU_DEV_TEST_ENV=hello world")
            ),
            5_000,
            transferFiles = false
        )

        assertTrue(result.success)
        assertEquals("hello world", result.stdout)
        assertTrue(result.executedCommand!!.text.contains("GPU_DEV_TEST_ENV='hello world'"))
    }

    @Test
    fun `diagnostics header lists redacted environment values`() {
        val profile = com.gpudev.toolchain.settings.ToolchainProfile(
            name = "GPU",
            environment = mutableListOf("CUDA_VISIBLE_DEVICES=0", "HF_TOKEN=hf_123")
        )

        val header = ToolchainDiagnostics.formatHeader(profile, transferRequired = false)

        assertTrue(header.contains("Env       : CUDA_VISIBLE_DEVICES=0, HF_TOKEN=***"))
        assertFalse(header.contains("hf_123"))
    }

    @Test
    fun `compact display redacts secret names and omits invalid entries`() {
        val display = EnvironmentVariables.display(
            listOf(
                "CUDA_VISIBLE_DEVICES=0",
                "HF_TOKEN=hf_123",
                "AWS_SECRET_ACCESS_KEY=abc123",
                "=bad",
                "encoded=QWxhZGRpbjpvcGVuIHNlc2FtZQ=="
            )
        )

        assertEquals(
            "CUDA_VISIBLE_DEVICES=0, HF_TOKEN=***, AWS_SECRET_ACCESS_KEY=***, " +
                "encoded=QWxhZGRpbjpvcGVuIHNlc2FtZQ==",
            display
        )
        assertFalse(display.contains("hf_123"))
        assertFalse(display.contains("abc123"))
    }
}
