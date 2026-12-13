/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.ExecutedCommand
import com.gpudev.hostkit.remote.ExecutedCommandLine
import com.gpudev.toolchain.settings.ToolchainKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReproducibleScriptTest {

    @Test
    fun `local history renders a runnable script in recorded order`() {
        val script = ReproducibleScript.render(
            profile = localProfile(),
            commands = listOf(
                command("nvcc", "cd '/tmp/my proj' && nvcc -O3 -arch=sm_86 a.cu", CommandOrigin.LOCAL, 0, 1_000L),
                command("compute-sanitizer", "compute-sanitizer --tool memcheck ./a.out", CommandOrigin.LOCAL, 0, 2_000L)
            ),
            generatedAtMs = 0L
        )

        assertTrue(script.startsWith("#!/usr/bin/env bash\n"), script)
        assertTrue(script.contains("# Profile:  Local (Local machine)"))
        assertTrue(script.contains("# Arch:     sm_86"))
        assertTrue(script.contains("# Preset:   Release (-O3)"))
        assertTrue(script.contains("# Generated: 1970-01-01T00:00:00Z"))
        assertTrue(script.contains("# Commands: 2 recorded (2 succeeded, 0 failed)"))
        assertTrue(script.contains("\nset -euo pipefail\n"))

        val commands = commandLines(script)
        assertEquals(
            listOf(
                "cd '/tmp/my proj' && nvcc -O3 -arch=sm_86 a.cu",
                "compute-sanitizer --tool memcheck ./a.out"
            ),
            commands
        )
        assertTrue(script.indexOf("nvcc -O3") < script.indexOf("compute-sanitizer"))
        assertTrue(script.contains("# [nvcc] 1970-01-01T00:00:01Z (exit 0)"))
        assertTrue(script.contains("# ---- local commands ----"))
    }

    @Test
    fun `plugin ssh lines are emitted verbatim next to local ones`() {
        val pluginSsh = "ssh -o BatchMode=yes -p 2222 gpu.example 'cd /ws && exec nvcc -o '\\''a b.o'\\'' a.cu'"
        val script = ReproducibleScript.render(
            profile = remoteProfile(kind = ToolchainKind.PLUGIN_SSH_SHARED_FS, host = "gpu.example", port = 2222),
            commands = listOf(
                command("nvcc", "nvcc -O3 a.cu", CommandOrigin.LOCAL, 0, 1_000L),
                command("nvcc", pluginSsh, CommandOrigin.PLUGIN_SSH, 0, 2_000L)
            ),
            generatedAtMs = 0L
        )

        assertEquals(listOf("nvcc -O3 a.cu", pluginSsh), commandLines(script))
        assertTrue(script.contains("# ---- local commands ----"))
        assertTrue(script.contains("# ---- plugin SSH remote commands ----"))
        // Sections appear in history order instead of regrouping commands by origin.
        assertTrue(script.indexOf("nvcc -O3 a.cu") < script.indexOf(pluginSsh))
        assertTrue(script.contains("# Commands: 2 recorded (2 succeeded, 0 failed)"))
    }

    @Test
    fun `clion ssh commands are wrapped in an ssh line built from the profile`() {
        val script = ReproducibleScript.render(
            profile = remoteProfile(kind = ToolchainKind.CLION_SSH_DEFAULT, host = "gpu.example", user = "alice"),
            commands = listOf(
                command(
                    "nvcc",
                    "cd '/ws/my proj' && exec nvcc -o '/ws/my proj/a b.o' a.cu",
                    CommandOrigin.CLION_SSH,
                    0,
                    5_000L
                )
            ),
            generatedAtMs = 0L
        )

        assertEquals(
            listOf("ssh alice@gpu.example 'cd '\\''/ws/my proj'\\'' && exec nvcc -o " +
                "'\\''/ws/my proj/a b.o'\\'' a.cu'"),
            commandLines(script)
        )
        assertTrue(script.contains("# NOTE: these commands ran through CLion's remote toolchain"))
        assertFalse(script.contains("WARNING: some commands ran through CLion"))
    }

    @Test
    fun `clion ssh without a profile host renders a commented placeholder and a header warning`() {
        val script = ReproducibleScript.render(
            profile = remoteProfile(kind = ToolchainKind.CLION_SSH_DEFAULT, host = ""),
            commands = listOf(
                command("nvcc", "cd /ws && exec nvcc -O3 a.cu", CommandOrigin.CLION_SSH, 0, 5_000L)
            ),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("# WARNING: some commands ran through CLion's SSH toolchain"))
        assertTrue(script.contains("#   No host is configured for this profile, so they are placeholders."))
        assertTrue(commandLines(script).isEmpty(), "No command may be executable without a host: $script")
        assertTrue(script.contains("# skipped: the profile has no host, so this command cannot be replayed."))
        assertTrue(script.contains("# [nvcc] 1970-01-01T00:00:05Z (exit 0)"))
    }

    @Test
    fun `commands with spaces quotes and dollars survive verbatim`() {
        val tricky = "cd '/tmp/a b' && nvcc -o '/tmp/it'\\''s.o' \"-DNAME=\$USER\" -I'/opt/a b' a.cu"
        val script = ReproducibleScript.render(
            profile = localProfile(),
            commands = listOf(command("nvcc", tricky, CommandOrigin.LOCAL, 0, 1_000L)),
            generatedAtMs = 0L
        )

        assertEquals(listOf(tricky), commandLines(script))
        assertTrue(script.lines().none { it.contains('\t') })
        assertTrue(script.lines().all { isBalanced(it) }, script)
    }

    @Test
    fun `profile environment is exported once and secrets never reach the script`() {
        val script = ReproducibleScript.render(
            profile = localProfile(
                environment = listOf("CUDA_VISIBLE_DEVICES=0", "HF_TOKEN=hunter2", "bad line without equals")
            ),
            commands = listOf(
                command("nvcc", "CUDA_VISIBLE_DEVICES=0 nvcc -O3 a.cu", CommandOrigin.LOCAL, 0, 1_000L)
            ),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("export CUDA_VISIBLE_DEVICES=0"))
        assertEquals(1, script.lines().count { it.startsWith("export CUDA_VISIBLE_DEVICES=") })
        // The recorded line already carries its own assignment; no second prefix is invented.
        assertTrue(script.contains("\nCUDA_VISIBLE_DEVICES=0 nvcc -O3 a.cu\n"))
        assertFalse(script.contains("hunter2"))
        assertTrue(script.contains("# HF_TOKEN is a credential; not exported. Set it in your environment."))
        assertFalse(script.contains("bad line without equals"))
    }

    @Test
    fun `values redacted inside recorded commands are named in the header`() {
        val script = ReproducibleScript.render(
            profile = localProfile(),
            commands = listOf(
                command("nvidia-smi", "HF_TOKEN=*** nvidia-smi --token ***", CommandOrigin.LOCAL, 0, 1_000L)
            ),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("# Redacted in recorded commands: HF_TOKEN, --token"))
        assertTrue(script.contains("# Redaction:   values recorded as *** are credentials"))
    }

    @Test
    fun `failed commands are replayed under set +e and marked FAILED`() {
        val script = ReproducibleScript.render(
            profile = localProfile(),
            commands = listOf(
                command("ncu", "cd /tmp && ncu --target-processes all ./a.out", CommandOrigin.LOCAL, 1, 1_000L),
                command("nvcc", "nvcc -O3 a.cu", CommandOrigin.LOCAL, 0, 2_000L)
            ),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("# [ncu] 1970-01-01T00:00:01Z (exit 1) FAILED"))
        assertTrue(script.contains("\nset +e\ncd /tmp && ncu --target-processes all ./a.out\nstatus=\$?\nset -e\n"))
        assertTrue(
            script.contains(
                "[ \"\$status\" -eq 0 ] || echo \"replay: command exited \$status; " +
                    "the original run failed with exit 1\" >&2"
            )
        )
        // The failing run does not stop the replay: the later compile still runs after it.
        assertTrue(script.indexOf("set +e") < script.indexOf("nvcc -O3 a.cu"))
        assertTrue(script.contains("# Failures:    commands recorded with a non-zero exit are re-run"))
    }

    @Test
    fun `empty history renders a valid header only script`() {
        val script = ReproducibleScript.render(localProfile(), emptyList(), 0L)

        assertTrue(script.startsWith("#!/usr/bin/env bash\n"))
        assertTrue(script.contains("# Commands: 0 recorded (0 succeeded, 0 failed)"))
        assertTrue(script.contains("set -euo pipefail"))
        assertTrue(commandLines(script).isEmpty())
        assertTrue(script.lines().all { isBalanced(it) }, script)
    }

    @Test
    fun `control characters inside a command are flattened to a single line`() {
        val script = ReproducibleScript.render(
            profile = localProfile(),
            commands = listOf(command("nvcc", "nvcc a\tb\nc.cu", CommandOrigin.LOCAL, 0, 1_000L)),
            generatedAtMs = 0L
        )

        assertEquals(listOf("nvcc a b c.cu"), commandLines(script))
        assertFalse(script.contains('\t'))
    }

    @Test
    fun `remote host is shown with a non standard port in the header`() {
        val script = ReproducibleScript.render(
            profile = remoteProfile(kind = ToolchainKind.PLUGIN_SSH_SHARED_FS, host = "gpu.example", port = 2222),
            commands = listOf(command("nvcc", "ssh gpu nvcc", CommandOrigin.PLUGIN_SSH, 0, 1_000L)),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("# Host:     gpu.example:2222"))
        assertTrue(script.contains("# Backend:  Plugin SSH (shared filesystem)"))
    }

    @Test
    fun `clion ssh reconstruction passes a non standard port to ssh`() {
        val script = ReproducibleScript.render(
            profile = remoteProfile(
                kind = ToolchainKind.CLION_SSH_DEFAULT,
                host = "gpu.example",
                user = "alice",
                port = 2222
            ),
            commands = listOf(
                command("nvcc", "cd /ws && exec nvcc -O3 a.cu", CommandOrigin.CLION_SSH, 0, 1_000L)
            ),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("\nssh -p 2222 alice@gpu.example 'cd /ws && exec nvcc -O3 a.cu'\n"))
    }

    @Test
    fun `environment values are single quoted so spaces quotes and dollars stay literal`() {
        val script = ReproducibleScript.render(
            profile = localProfile(
                environment = listOf(
                    "PROJECT_DIR=/tmp/it's here",
                    "NVCC_FLAGS=-O3 -lineinfo",
                    "LITERAL=\$HOME"
                )
            ),
            commands = emptyList(),
            generatedAtMs = 0L
        )

        assertTrue(script.contains("export PROJECT_DIR='/tmp/it'\\''s here'"), script)
        assertTrue(script.contains("export NVCC_FLAGS='-O3 -lineinfo'"), script)
        // Quoted, so the replay does not expand the recorded value through the caller's shell.
        assertTrue(script.contains("export LITERAL='\$HOME'"), script)
        assertTrue(script.lines().all { isBalanced(it) }, script)
    }

    @Test
    fun `empty environment renders no export block while innocent names still export`() {
        val withoutEnvironment = ReproducibleScript.render(
            profile = localProfile(environment = emptyList()),
            commands = listOf(command("nvcc", "nvcc -O3 a.cu", CommandOrigin.LOCAL, 0, 1_000L)),
            generatedAtMs = 0L
        )
        assertFalse(withoutEnvironment.contains("# Profile environment"), withoutEnvironment)
        assertFalse(withoutEnvironment.lines().any { it.startsWith("export ") }, withoutEnvironment)

        val onlyInvalid = ReproducibleScript.render(
            profile = localProfile(environment = listOf("", "not an assignment")),
            commands = emptyList(),
            generatedAtMs = 0L
        )
        assertFalse(onlyInvalid.contains("# Profile environment"), onlyInvalid)
        assertFalse(onlyInvalid.lines().any { it.startsWith("export ") }, onlyInvalid)

        val mixed = ReproducibleScript.render(
            profile = localProfile(environment = listOf("TOKENIZER=bert", "GITHUB_TOKEN=s3cr3t")),
            commands = emptyList(),
            generatedAtMs = 0L
        )
        assertTrue(mixed.contains("export TOKENIZER=bert"), mixed)
        assertFalse(mixed.contains("s3cr3t"), mixed)
        assertTrue(mixed.contains("# GITHUB_TOKEN is a credential; not exported."), mixed)
    }

    @Test
    fun `clion command with quotes spaces and a newline is folded then quoted`() {
        val script = ReproducibleScript.render(
            profile = remoteProfile(kind = ToolchainKind.CLION_SSH_DEFAULT, host = "gpu.example", user = "alice"),
            commands = listOf(
                command("nvcc", "nvcc -o 'a b.o'\nnvcc -o it's.cu", CommandOrigin.CLION_SSH, 0, 1_000L)
            ),
            generatedAtMs = 0L
        )

        assertEquals(
            listOf("ssh alice@gpu.example 'nvcc -o '\\''a b.o'\\'' nvcc -o it'\\''s.cu'"),
            commandLines(script)
        )
    }

    @Test
    fun `header is deterministic for the same profile and history`() {
        val profile = localProfile(environment = listOf("CUDA_VISIBLE_DEVICES=0"))
        val commands = listOf(
            command("nvcc", "nvcc -O3 a.cu", CommandOrigin.LOCAL, 0, 1_000L),
            command("ncu", "ncu ./a.out", CommandOrigin.LOCAL, 3, 2_000L)
        )

        val first = ReproducibleScript.render(profile, commands, 0L)
        val second = ReproducibleScript.render(profile, commands, 0L)

        assertEquals(first, second)
        // Only the recorded generation time may change when the clock differs.
        val later = ReproducibleScript.render(profile, commands, 5_000L)
        assertEquals(
            listOf("# Generated: 1970-01-01T00:00:05Z"),
            first.lines().zip(later.lines()).filter { it.first != it.second }.map { it.second }
        )
    }

    private fun localProfile(environment: List<String> = emptyList()) = ReproducibleScriptProfile(
        name = "Local",
        kind = ToolchainKind.LOCAL,
        environment = environment,
        arch = "sm_86",
        preset = "Release (-O3)",
        pluginVersion = "9.9.9"
    )

    private fun remoteProfile(
        kind: ToolchainKind,
        host: String,
        user: String = "",
        port: Int = 22
    ) = ReproducibleScriptProfile(
        name = "gpu-box",
        kind = kind,
        host = host,
        user = user,
        port = port,
        arch = "sm_90",
        preset = "Profile (-O3 -lineinfo)",
        pluginVersion = "9.9.9"
    )

    private fun command(
        tool: String,
        text: String,
        origin: CommandOrigin,
        exitCode: Int,
        timestampMs: Long
    ) = ExecutedCommand(
        toolName = tool,
        commandLine = ExecutedCommandLine(text, origin),
        exitCode = exitCode,
        timestampMs = timestampMs
    )

    /** Every non-comment, non-blank line, excluding the fixed replay scaffolding. */
    private fun commandLines(script: String): List<String> = script.lines().filter { line ->
        val trimmed = line.trim()
        trimmed.isNotEmpty() &&
            !trimmed.startsWith("#") &&
            trimmed != "set -euo pipefail" &&
            trimmed != "set +e" &&
            trimmed != "set -e" &&
            trimmed != "status=\$?" &&
            !trimmed.startsWith("[ \"\$status\" -eq 0 ]")
    }

    /** POSIX quote balance per line, ignoring backslash escapes outside quotes. */
    private fun isBalanced(line: String): Boolean {
        var single = false
        var double = false
        var index = 0
        while (index < line.length) {
            when (line[index]) {
                '\\' -> index++
                '\'' -> if (!double) single = !single
                '"' -> if (!single) double = !double
            }
            index++
        }
        return !single && !double
    }
}
