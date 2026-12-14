/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.openapi.diagnostic.Logger
import java.io.File
import java.io.IOException
import kotlin.jvm.Volatile

/** One line-oriented GDB/MI transport. Implementations take care of process I/O only. */
internal interface CudaMiChannel : AutoCloseable {

    fun start(onLine: (String) -> Unit, onExit: () -> Unit)

    fun send(line: String)

    override fun close()
}

/** Starts `cuda-gdb --interpreter=mi2` as a plain pipe process (no PTY: MI is line oriented). */
internal class CudaMiProcessChannel(
    private val argv: List<String>,
    private val workDirectory: File?
) : CudaMiChannel {

    private companion object {
        private val LOG = Logger.getInstance(CudaMiProcessChannel::class.java)
    }

    private val writeLock = Any()
    @Volatile
    private var process: Process? = null

    override fun start(onLine: (String) -> Unit, onExit: () -> Unit) {
        val builder = ProcessBuilder(argv).redirectErrorStream(true)
        workDirectory?.takeIf { it.isDirectory }?.let(builder::directory)
        val started = builder.start()
        process = started
        Thread({
            try {
                started.inputStream.bufferedReader(Charsets.UTF_8).forEachLine(onLine)
            } catch (e: Exception) {
                LOG.debug("cuda-gdb MI reader stopped", e)
            } finally {
                try {
                    onExit()
                } catch (e: Exception) {
                    LOG.warn("cuda-gdb MI exit handler failed", e)
                }
            }
        }, "cuda-gdb-mi-reader").apply {
            isDaemon = true
            start()
        }
    }

    override fun send(line: String) {
        val output = process?.outputStream ?: return
        synchronized(writeLock) {
            try {
                output.write((line + "\n").toByteArray(Charsets.UTF_8))
                output.flush()
            } catch (e: IOException) {
                // The reader thread reports the process exit; a dead session cannot accept input.
                LOG.debug("cuda-gdb MI stdin is closed", e)
                return
            }
        }
    }

    override fun close() {
        process?.destroy()
    }
}
