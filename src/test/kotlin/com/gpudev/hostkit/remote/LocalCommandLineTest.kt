/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

class LocalCommandLineTest {

    @Test
    fun `plain argv renders one line with local origin`() {
        val line = LocalCommandLine.describe(
            command = listOf("nvcc", "-O3", "/tmp/a.cu"),
            workDir = null,
            shell = CommandShell.POSIX
        )

        assertEquals("nvcc -O3 /tmp/a.cu", line.text)
        assertEquals(CommandOrigin.LOCAL, line.origin)
        assertNull(line.workDir)
    }

    @Test
    fun `arguments with spaces and quotes are quoted per shell`() {
        val argv = listOf("nvcc", "-o", "/tmp/a b.o", "/tmp/it's.cu", "say \"hi\"")

        assertEquals(
            "nvcc -o '/tmp/a b.o' '/tmp/it'\\''s.cu' 'say \"hi\"'",
            LocalCommandLine.describe(argv, null, shell = CommandShell.POSIX).text
        )
        assertEquals(
            "nvcc -o \"/tmp/a b.o\" \"/tmp/it's.cu\" \"say \"\"hi\"\"\"",
            LocalCommandLine.describe(argv, null, shell = CommandShell.WINDOWS).text
        )
    }

    @Test
    fun `working directory is included only when present`() {
        val withDirectory = LocalCommandLine.describe(
            command = listOf("nvcc", "-O3", "/tmp/a.cu"),
            workDir = File("/tmp/my proj"),
            shell = CommandShell.POSIX
        )

        assertEquals("cd '/tmp/my proj' && nvcc -O3 /tmp/a.cu", withDirectory.text)
        assertEquals("/tmp/my proj", withDirectory.workDir)

        val withoutDirectory = LocalCommandLine.describe(listOf("nvcc", "-O3", "/tmp/a.cu"), null, shell = CommandShell.POSIX)

        assertEquals("nvcc -O3 /tmp/a.cu", withoutDirectory.text)
        assertNull(withoutDirectory.workDir)
    }

    @Test
    fun `environment entries are attached to the executed command`() {
        val environment = listOf("CUDA_VISIBLE_DEVICES=0", "FLAGS=-lineinfo -v")

        assertEquals(
            "CUDA_VISIBLE_DEVICES=0 FLAGS='-lineinfo -v' nvcc -O3 /tmp/a.cu",
            LocalCommandLine.describe(
                command = listOf("nvcc", "-O3", "/tmp/a.cu"),
                workDir = null,
                environment = environment,
                shell = CommandShell.POSIX
            ).text
        )
        assertEquals(
            "cd '/tmp/my proj' && CUDA_VISIBLE_DEVICES=0 FLAGS='-lineinfo -v' nvcc -O3 /tmp/a.cu",
            LocalCommandLine.describe(
                command = listOf("nvcc", "-O3", "/tmp/a.cu"),
                workDir = File("/tmp/my proj"),
                environment = environment,
                shell = CommandShell.POSIX
            ).text
        )
    }

    @Test
    fun `null and blank work directories render without a cd prefix`() {
        val noDirectory = LocalCommandLine.describe(
            command = listOf("nvcc", "a.cu"),
            workDir = null,
            environment = listOf("LANG=C"),
            shell = CommandShell.POSIX
        )

        assertEquals("LANG=C nvcc a.cu", noDirectory.text)
        assertNull(noDirectory.workDir)

        // A File always resolves to a non-blank absolute path, so the blank case is checked on the renderer.
        assertEquals("nvcc a.cu", ShellCommandLine.line(listOf("nvcc", "a.cu"), "   ", CommandShell.POSIX))
        assertEquals("nvcc a.cu", ShellCommandLine.line(listOf("nvcc", "a.cu"), "   ", CommandShell.WINDOWS))
    }
}
