/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.diagnostic.Logger
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * The cuda-gdb process as the platform sees it: one [ProcessHandler] that is also the MI channel.
 *
 * XDebugger needs a process handler to own the tab, its Stop button and its lifetime; the MI
 * session needs a line stream. Keeping both in one object means there is exactly one process, one
 * stop path and one termination notification — a second wrapper would have to fake one of them.
 *
 * Lines that arrive before [start] installs the session sink are buffered: `startNotify()` spawns
 * the process immediately, while the MI session wires its parser a moment later, and the gdb banner
 * must not be lost.
 */
internal class CudaMiProcessHandler(
    private val argv: List<String>,
    private val workDirectory: File?
) : ProcessHandler(), CudaMiChannel {

    private val lock = Any()
    private val buffered = mutableListOf<String>()
    private var lineSink: ((String) -> Unit)? = null
    private var exitSink: (() -> Unit)? = null
    private var terminated = false
    @Volatile private var process: Process? = null

    override fun start(onLine: (String) -> Unit, onExit: () -> Unit) {
        val alreadyTerminated = synchronized(lock) {
            exitSink = onExit
            terminated
        }
        if (alreadyTerminated) {
            onExit()
            return
        }
        while (true) {
            val replay = synchronized(lock) {
                if (buffered.isEmpty()) {
                    lineSink = onLine
                    return
                }
                buffered.toList().also { buffered.clear() }
            }
            replay.forEach(onLine)
        }
    }

    override fun startNotify() {
        val started = try {
            ProcessBuilder(argv).redirectErrorStream(true).apply {
                workDirectory?.takeIf { it.isDirectory }?.let(::directory)
            }.start()
        } catch (e: IOException) {
            LOG.warn("Could not start cuda-gdb in MI mode", e)
            notifyTextAvailable(
                "Could not start ${argv.firstOrNull().orEmpty()}: ${e.localizedMessage}\n",
                ProcessOutputTypes.STDERR
            )
            val exit = synchronized(lock) {
                terminated = true
                exitSink
            }
            exit?.invoke()
            notifyProcessTerminated(-1)
            return
        }
        process = started
        super.startNotify()
        Thread({ pump(started) }, "cuda-gdb-mi-reader").apply { isDaemon = true }.start()
    }

    private fun pump(started: Process) {
        try {
            started.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                notifyTextAvailable("$line\n", ProcessOutputTypes.STDOUT)
                val sink = synchronized(lock) {
                    val current = lineSink
                    if (current == null) {
                        buffered += line
                        null
                    } else {
                        current
                    }
                }
                sink?.invoke(line)
            }
        } catch (e: IOException) {
            LOG.debug("cuda-gdb MI stream closed", e)
        } finally {
            val exitCode = runCatching { started.waitFor() }.getOrDefault(-1)
            val exit = synchronized(lock) {
                terminated = true
                exitSink
            }
            exit?.invoke()
            notifyProcessTerminated(exitCode)
        }
    }

    override fun send(line: String) {
        val output = process?.outputStream ?: return
        synchronized(lock) {
            try {
                output.write("$line\n".toByteArray(Charsets.UTF_8))
                output.flush()
            } catch (e: IOException) {
                LOG.debug("cuda-gdb MI stdin is closed", e)
            }
        }
    }

    override fun close() {
        destroyProcess()
    }

    override fun destroyProcessImpl() {
        process?.destroy()
    }

    override fun detachProcessImpl() {
        destroyProcessImpl()
    }

    override fun detachIsDefault(): Boolean = false

    override fun getProcessInput(): OutputStream? = process?.outputStream

    private companion object {
        private val LOG = Logger.getInstance(CudaMiProcessHandler::class.java)
    }
}
