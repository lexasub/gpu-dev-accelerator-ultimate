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
        // A child that reads stdin must see end-of-input instead of blocking until the timeout.
        runCatching { process.outputStream.close() }

        val timeoutMs = request.timeoutMs.coerceAtLeast(0)
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)

        if (!finished) {
            killTree(process)
            stdout.cancel()
            stderr.cancel()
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
        stdout.cancel()
        stderr.cancel()
        stdout.join()
        stderr.join()
        return CommandResult(
            exitCode = exitCode,
            stdout = stdout.text(),
            stderr = stderr.text()
        )
    }

    /** Kills the process and every descendant it spawned, so pipes cannot stay open. */
    private fun killTree(process: Process) {
        val descendants = runCatching { process.toHandle().descendants().toList() }.getOrDefault(emptyList())
        process.destroy()
        descendants.forEach { handle -> runCatching { handle.destroy() } }
        if (!process.waitFor(2, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            descendants.forEach { handle -> runCatching { handle.destroyForcibly() } }
            process.waitFor(2, TimeUnit.SECONDS)
        }
    }

    /** Reads a process stream on a daemon thread so stdout/stderr cannot deadlock the caller. */
    private class StreamCapture(private val input: InputStream) {
        private val lock = Any()
        private var captured = ""
        private var capturedTruncated = false
        private val thread = Thread({
            val buffer = ByteArrayOutputStream()
            var truncated = false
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
                runCatching { input.close() }
                synchronized(lock) {
                    captured = buffer.toString(StandardCharsets.UTF_8)
                    capturedTruncated = truncated
                }
            }
        }, "gpudev-command-runner-capture").apply { isDaemon = true }

        fun start() {
            thread.start()
        }

        /** Closes the pipe so a blocked reader returns even when a descendant still holds it. */
        fun cancel() {
            runCatching { input.close() }
        }

        fun join() {
            thread.join(2_000)
        }

        fun text(): String = synchronized(lock) {
            if (capturedTruncated) "$captured\n[output truncated]" else captured
        }
    }

    private companion object {
        const val MAX_CAPTURE_BYTES: Int = 1024 * 1024
    }
}
