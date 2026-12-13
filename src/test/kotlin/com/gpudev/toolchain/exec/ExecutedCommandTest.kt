/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandHistory
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.CommandRedaction
import com.gpudev.hostkit.remote.CommandShell
import com.gpudev.hostkit.remote.ExecutedCommand
import com.gpudev.hostkit.remote.ExecutedCommandLine
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.ShellCommandLine
import com.gpudev.hostkit.remote.PluginSshSharedFsTransport
import com.gpudev.hostkit.remote.SshCommandLine
import com.gpudev.toolchain.exec.asRemoteTarget

class ExecutedCommandTest {

    @Test
    fun `posix quoting leaves safe arguments alone and quotes the rest`() {
        assertEquals("nvcc", ShellCommandLine.quote("nvcc", CommandShell.POSIX))
        assertEquals("-O3", ShellCommandLine.quote("-O3", CommandShell.POSIX))
        assertEquals("/tmp/a.cu", ShellCommandLine.quote("/tmp/a.cu", CommandShell.POSIX))
        assertEquals("'/tmp/a b.cu'", ShellCommandLine.quote("/tmp/a b.cu", CommandShell.POSIX))
        assertEquals("'it'\\''s.cu'", ShellCommandLine.quote("it's.cu", CommandShell.POSIX))
        assertEquals("'\$HOME/k.cu'", ShellCommandLine.quote("\$HOME/k.cu", CommandShell.POSIX))
        assertEquals("'a\nb'", ShellCommandLine.quote("a\nb", CommandShell.POSIX))
        assertEquals("''", ShellCommandLine.quote("", CommandShell.POSIX))
    }

    @Test
    fun `posix line carries the working directory`() {
        assertEquals(
            "nvcc -O3 /tmp/a.cu",
            ShellCommandLine.line(listOf("nvcc", "-O3", "/tmp/a.cu"), null, CommandShell.POSIX)
        )
        assertEquals(
            "cd '/tmp/my proj' && nvcc -O3 /tmp/a.cu",
            ShellCommandLine.line(listOf("nvcc", "-O3", "/tmp/a.cu"), "/tmp/my proj", CommandShell.POSIX)
        )
    }

    @Test
    fun `windows quoting only quotes arguments that need it`() {
        assertEquals("C:\\ws\\a.cu", ShellCommandLine.quote("C:\\ws\\a.cu", CommandShell.WINDOWS))
        assertEquals("\"C:\\My Project\\a b.cu\"", ShellCommandLine.quote("C:\\My Project\\a b.cu", CommandShell.WINDOWS))
        assertEquals(
            "cd /d \"C:\\My Project\" && nvcc -o \"C:\\My Project\\a b.obj\" \"C:\\My Project\\a.cu\"",
            ShellCommandLine.line(
                listOf("nvcc", "-o", "C:\\My Project\\a b.obj", "C:\\My Project\\a.cu"),
                "C:\\My Project",
                CommandShell.WINDOWS
            )
        )
    }

    @Test
    fun `empty argv is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ShellCommandLine.join(emptyList(), CommandShell.POSIX)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShellCommandLine.line(emptyList(), "/tmp", CommandShell.WINDOWS)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutedCommandLine("   ", CommandOrigin.LOCAL)
        }
        assertThrows(IllegalArgumentException::class.java) { CommandHistory(0) }
    }

    @Test
    fun `local adapter renders the exact platform specific command`() {
        val posix = LocalToolExecutionAdapter(CommandShell.POSIX)
            .describe(listOf("nvcc", "-o", "/tmp/a b.o", "/tmp/a.cu"), File("/tmp/my proj"))

        assertEquals("cd '/tmp/my proj' && nvcc -o '/tmp/a b.o' /tmp/a.cu", posix.text)
        assertEquals(CommandOrigin.LOCAL, posix.origin)
        assertEquals("/tmp/my proj", posix.workDir)

        val windows = LocalToolExecutionAdapter(CommandShell.WINDOWS)
            .describe(listOf("nvcc", "-O3", "C:\\My Project\\a b.cu"), null)

        assertEquals("nvcc -O3 \"C:\\My Project\\a b.cu\"", windows.text)
        assertNull(windows.workDir)
    }

    @Test
    fun `local adapter redacts credentials before quoting`() {
        val line = LocalToolExecutionAdapter(CommandShell.POSIX)
            .describe(listOf("tool", "PASSWORD=hunter2", "TOKENIZER=bert", "/tmp/a.cu"), null)

        assertFalse(line.text.contains("hunter2"))
        assertTrue(line.text.contains("PASSWORD=***"))
        assertTrue(line.text.contains("TOKENIZER=bert"))
    }

    @Test
    fun `redaction masks secret assignments flags and their values`() {
        assertEquals(
            listOf("nvcc", "--token=***", "PASSWORD=***", "--api-key", "***", "-O3", "TOKENIZER=bert"),
            CommandRedaction.redactAll(
                listOf("nvcc", "--token=abc", "PASSWORD=hunter2", "--api-key", "s3cr3t", "-O3", "TOKENIZER=bert")
            )
        )
        assertEquals("--private-key=***", CommandRedaction.redactArgument("--private-key=abc"))
        assertTrue(CommandRedaction.isSecretName("HF_TOKEN"))
        assertTrue(CommandRedaction.isSecretName("MY_API_KEY"))
        assertFalse(CommandRedaction.isSecretName("TOKENIZER"))
        assertFalse(CommandRedaction.isSecretName("--output-dir"))
    }

    @Test
    fun `plugin ssh transport renders the exact ssh invocation`() {
        val transport = PluginSshSharedFsTransport(
            ToolchainRemoteSettings(host = "gpu.example").asRemoteTarget(),
            IdentityPathMapper(),
            sshExecutable = "/usr/bin/ssh"
        )

        val line = transport.describe(listOf("nvcc", "-o", "/ws/my app.bin", "/ws/a b.cu"), "/ws")

        val expected = "/usr/bin/ssh -o BatchMode=yes -o ConnectTimeout=10 -p 22 gpu.example " +
            "'cd /ws && exec nvcc -o '\\''/ws/my app.bin'\\'' '\\''/ws/a b.cu'\\'''"
        assertEquals(expected, line!!.text)
        assertEquals(CommandOrigin.PLUGIN_SSH, line.origin)
        assertEquals("/ws", line.workDir)
        assertEquals(
            "cd /ws && exec nvcc -o '/ws/my app.bin' '/ws/a b.cu'",
            SshCommandLine.remoteCommand(listOf("nvcc", "-o", "/ws/my app.bin", "/ws/a b.cu"), "/ws")
        )
    }

    @Test
    fun `plugin ssh transport falls back to the profile working root and redacts`() {
        val transport = PluginSshSharedFsTransport(
            ToolchainRemoteSettings(host = "gpu.example", target = "/deploy/project").asRemoteTarget(),
            IdentityPathMapper(),
            sshExecutable = "ssh"
        )

        val line = transport.describe(listOf("nvidia-smi", "--token", "s3cr3t"), null)!!

        assertTrue(line.text.startsWith("ssh -o BatchMode=yes "))
        assertTrue(line.text.contains("cd /deploy/project && exec nvidia-smi --token"))
        assertFalse(line.text.contains("s3cr3t"))
        assertTrue(line.text.contains("***"))
        assertEquals("/deploy/project", line.workDir)
    }

    @Test
    fun `clipboard and console forms pass the recorded line through unchanged`() {
        val text = "ssh gpu 'cd /ws && exec nvcc -O3 a.cu'"
        val command = ExecutedCommand(
            toolName = "profile-executable",
            commandLine = ExecutedCommandLine(text, CommandOrigin.PLUGIN_SSH, "/ws"),
            exitCode = 1,
            timestampMs = 42L
        )

        assertEquals(text + "\n", command.clipboardText())
        assertEquals(text, command.command)
        assertEquals("/ws", command.workDir)
        assertEquals("Command (plugin SSH remote): ", command.consoleLabel())
        assertEquals(
            "Command: ",
            command.copy(commandLine = ExecutedCommandLine("nvcc a.cu", CommandOrigin.LOCAL)).consoleLabel()
        )
    }

    @Test
    fun `history keeps only the newest entries`() {
        val history = CommandHistory(3)
        repeat(5) { index -> history.record(command("tool$index", index.toLong())) }

        assertEquals(3, history.size())
        assertEquals(listOf("tool2", "tool3", "tool4"), history.snapshot().map(ExecutedCommand::toolName))
        assertEquals("tool4", history.last()?.toolName)

        history.clear()
        assertNull(history.last())
        assertTrue(history.snapshot().isEmpty())
    }

    @Test
    fun `empty argv is rejected everywhere while a single empty argument is quoted empty`() {
        assertThrows(IllegalArgumentException::class.java) {
            ShellCommandLine.join(emptyList(), CommandShell.WINDOWS)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShellCommandLine.line(emptyList(), null, CommandShell.POSIX)
        }
        assertEquals("''", ShellCommandLine.join(listOf(""), CommandShell.POSIX))
        assertEquals("\"\"", ShellCommandLine.join(listOf(""), CommandShell.WINDOWS))
        assertEquals(
            "cd '/tmp/my proj' && ''",
            ShellCommandLine.line(listOf(""), "/tmp/my proj", CommandShell.POSIX)
        )
    }

    @Test
    fun `single quote and newline in one argument are quoted together`() {
        val tricky = "it's\nhere"
        assertEquals("'it'\\''s\nhere'", ShellCommandLine.quote(tricky, CommandShell.POSIX))
        assertEquals(
            "cd /tmp && nvcc 'it'\\''s\nhere'",
            ShellCommandLine.line(listOf("nvcc", tricky), "/tmp", CommandShell.POSIX)
        )
        assertEquals("\"say \"\"hi\"\"\"", ShellCommandLine.quote("say \"hi\"", CommandShell.WINDOWS))
        assertEquals("\"a\nb\"", ShellCommandLine.quote("a\nb", CommandShell.WINDOWS))
    }

    @Test
    fun `a secret flag in the middle of an option list masks only the value after it`() {
        assertEquals(
            listOf("ncu", "--set", "full", "--auth-token", "***", "--target-processes", "all", "a.out"),
            CommandRedaction.redactAll(
                listOf("ncu", "--set", "full", "--auth-token", "abc123", "--target-processes", "all", "a.out")
            )
        )
        assertEquals(listOf("ncu", "--password"), CommandRedaction.redactAll(listOf("ncu", "--password")))
        assertEquals("--token=***", CommandRedaction.redactArgument("--token="))
        assertEquals("=hunter2", CommandRedaction.redactArgument("=hunter2"))
        assertEquals("PASSWORD", CommandRedaction.redactArgument("PASSWORD"))
    }

    @Test
    fun `origin decides the console label and stays with the recorded line`() {
        assertEquals("local", CommandOrigin.LOCAL.label)
        assertEquals("CLion SSH remote", CommandOrigin.CLION_SSH.label)
        assertEquals("plugin SSH remote", CommandOrigin.PLUGIN_SSH.label)

        val remote = ExecutedCommand(
            toolName = "profile-executable",
            commandLine = ExecutedCommandLine("cd /ws && exec nvcc a.cu", CommandOrigin.CLION_SSH, "/ws"),
            exitCode = 0,
            timestampMs = 7L
        )

        assertEquals(CommandOrigin.CLION_SSH, remote.origin)
        assertEquals("Command (CLion SSH remote): ", remote.consoleLabel())
        assertEquals(
            "Command: ",
            remote.copy(commandLine = remote.commandLine.copy(origin = CommandOrigin.LOCAL)).consoleLabel()
        )
        assertNull(ExecutedCommandLine("nvcc a.cu", CommandOrigin.LOCAL).workDir)
    }

    private fun command(name: String, timestamp: Long): ExecutedCommand = ExecutedCommand(
        toolName = name,
        commandLine = ExecutedCommandLine("nvcc $name", CommandOrigin.LOCAL),
        exitCode = 0,
        timestampMs = timestamp
    )
}
