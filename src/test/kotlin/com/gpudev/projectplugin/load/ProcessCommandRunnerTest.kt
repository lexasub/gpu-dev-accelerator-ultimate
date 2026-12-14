/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.system.measureTimeMillis

class ProcessCommandRunnerTest {
    @TempDir
    lateinit var temp: Path

    private val runner = ProcessCommandRunner()

    @Test
    fun `successful command captures stdout and exit 0`() {
        val result = runner.run(
            CommandRequest(
                argv = listOf("python3", "-c", "print('hello')"),
                workdir = temp,
                timeoutMs = 5_000
            )
        )

        assertEquals(0, result.exitCode)
        assertEquals("hello\n", result.stdout)
        assertEquals("", result.stderr)
    }

    @Test
    fun `non-zero exit is captured with stdout and stderr`() {
        val result = runner.run(
            CommandRequest(
                argv = listOf(
                    "python3",
                    "-c",
                    "import sys; print('out'); print('err', file=sys.stderr); sys.exit(7)"
                ),
                workdir = temp,
                timeoutMs = 5_000
            )
        )

        assertEquals(7, result.exitCode)
        assertEquals("out\n", result.stdout)
        assertEquals("err\n", result.stderr)
    }

    @Test
    fun `stderr is captured`() {
        val result = runner.run(
            CommandRequest(
                argv = listOf("python3", "-c", "import sys; sys.stderr.write('boom\\n')"),
                workdir = temp,
                timeoutMs = 5_000
            )
        )

        assertEquals(0, result.exitCode)
        assertEquals("", result.stdout)
        assertEquals("boom\n", result.stderr)
    }

    @Test
    fun `argv is passed literally with no shell interpolation`() {
        val literal = "$(echo pwned)"
        val result = runner.run(
            CommandRequest(
                argv = listOf("python3", "-c", "import sys; print(sys.argv[1])", literal),
                workdir = temp,
                timeoutMs = 5_000
            )
        )

        assertEquals(0, result.exitCode)
        assertEquals("$literal\n", result.stdout)
        assertTrue("pwned" !in result.stdout.replace("$literal\n", ""))
    }

    @Test
    fun `timeout kills process and returns timeout result`() {
        val elapsedMs = measureTimeMillis {
            val result = runner.run(
                CommandRequest(
                    argv = listOf("python3", "-c", "import time; time.sleep(30)"),
                    workdir = temp,
                    timeoutMs = 200
                )
            )

            assertEquals(124, result.exitCode)
            assertEquals("", result.stdout)
            assertTrue(result.stderr.contains("timed out", ignoreCase = true))
            assertTrue(result.stderr.contains("200 ms"))
        }

        assertTrue(elapsedMs < 10_000, "timeout should kill the process promptly, took ${elapsedMs}ms")
    }

    @Test
    fun `missing executable returns non-zero result instead of throwing`() {
        val result = runner.run(
            CommandRequest(
                argv = listOf("definitely-not-a-real-command-gpudev"),
                workdir = temp,
                timeoutMs = 5_000
            )
        )

        assertTrue(result.exitCode != 0)
        assertTrue(result.stderr.contains("definitely-not-a-real-command-gpudev"))
    }
    @Test
    fun `large stdout is capped and marked truncated`() {
        val total = 1024 * 1024 + 64
        val result = runner.run(
            CommandRequest(
                argv = listOf(
                    "python3", "-c",
                    "import sys; sys.stdout.write('a' * $total); sys.stdout.flush()"
                ),
                workdir = temp,
                timeoutMs = 10_000
            )
        )

        assertEquals(0, result.exitCode)
        assertTrue(result.stdout.endsWith("\n[output truncated]"))
        val payload = result.stdout.removeSuffix("\n[output truncated]")
        assertEquals(1024 * 1024, payload.length)
        assertTrue(payload.all { it == 'a' })
    }

    @Test
    fun `stdin is closed so a child reading it does not block`() {
        val elapsedMs = measureTimeMillis {
            val result = runner.run(
                CommandRequest(
                    argv = listOf(
                        "python3", "-c",
                        "import sys; print('eof' if sys.stdin.read() == '' else 'data')"
                    ),
                    workdir = temp,
                    timeoutMs = 1_000
                )
            )

            assertEquals(0, result.exitCode)
            assertEquals("eof\n", result.stdout)
        }

        assertTrue(elapsedMs < 5_000, "stdin should be closed, took ${elapsedMs}ms")
    }

}
