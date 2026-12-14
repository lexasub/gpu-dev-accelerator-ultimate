/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Runs [CommandRequest]s via [ProcessBuilder] with a direct argv (no shell).
 *
 * The process is killed when [CommandRequest.timeoutMs] elapses. Normal process failures are
 * reported as a [CommandResult] with a non-zero exit code; unexpected runner failures are caught and
 * returned the same way so callers never have to handle a thrown exception from plugin execution.
 */
class ProcessCommandRunner : CommandRunner {
    override fun run(request: CommandRequest): CommandResult {
        return try {
            runInternal(request)
        } catch (t: Throwable) {
            CommandResult(
                exitCode = 1,
                stdout = "",
                stderr = "Failed to run command ${request.argv.firstOrNull() ?: "<empty>"}: ${t.message ?: t::class.java.name}"
            )
        }
    }

    private fun runInternal(request: CommandRequest): CommandResult {
        val process = ProcessBuilder(request.argv)
            .directory(request.workdir.toFile())
            .start()

        val stdout = StreamCapture(process.inputStream)
        val stderr = StreamCapture(process.errorStream)
        stdout.start()
        stderr.start()

        val timeoutMs = request.timeoutMs.coerceAtLeast(0)
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)

        if (!finished) {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            stdout.join()
            stderr.join()
            val capturedErr = stderr.text()
            val timeoutMessage = "Command timed out after ${request.timeoutMs} ms: ${request.argv.joinToString(" ")}"
            val combinedErr = if (capturedErr.isEmpty()) timeoutMessage else "$capturedErr\n$timeoutMessage"
            return CommandResult(
                exitCode = 124,
                stdout = stdout.text(),
                stderr = combinedErr
            )
        }

        val exitCode = process.waitFor()
        stdout.join()
        stderr.join()
        return CommandResult(
            exitCode = exitCode,
            stdout = stdout.text(),
            stderr = stderr.text()
        )
    }

    /** Reads a process stream on a daemon thread so stdout/stderr cannot deadlock the caller. */
    private class StreamCapture(private val input: InputStream) {
        private val buffer = ByteArrayOutputStream()
        private var truncated = false
        private val thread = Thread({
            try {
                val chunk = ByteArray(8192)
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    val remaining = MAX_CAPTURE_BYTES - buffer.size()
                    if (remaining > 0) {
                        buffer.write(chunk, 0, minOf(read, remaining))
                    }
                    if (read > remaining) truncated = true
                }
            } catch (_: Throwable) {
                // The process may be destroyed on timeout; partial output is still useful.
            } finally {
                try {
                    input.close()
                } catch (_: Throwable) {
                    // Ignore close failures on a process pipe.
                }
            }
        }, "gpudev-command-runner-capture").apply { isDaemon = true }

        fun start() {
            thread.start()
        }

        fun join() {
            thread.join(2_000)
        }

        fun text(): String {
            val text = buffer.toString(StandardCharsets.UTF_8)
            return if (truncated) "$text\n[output truncated]" else text
        }
    }

    private companion object {
        const val MAX_CAPTURE_BYTES: Int = 1024 * 1024
    }
}
