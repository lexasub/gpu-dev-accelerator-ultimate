/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.session

import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.util.Key

/** The two streams a session keeps separately, mirroring [com.gpudev.hostkit.remote.ToolResult]. */
internal enum class SessionStream { STDOUT, STDERR }

/**
 * Thread-safe accumulator for the live console stream.
 *
 * The console view itself renders the text; this copy exists only so the finished run can be
 * classified and printed with the same stdout/stderr split a captured run would have. Text
 * arrives on the process output-reader thread and is read on the background task thread, so every
 * access is synchronized.
 */
internal class SessionOutputSink {

    private val stdout = StringBuilder()
    private val stderr = StringBuilder()

    @Synchronized
    fun append(text: String, stream: SessionStream) {
        when (stream) {
            SessionStream.STDOUT -> stdout.append(text)
            SessionStream.STDERR -> stderr.append(text)
        }
    }

    @Synchronized
    fun stdoutText(): String = stdout.toString()

    @Synchronized
    fun stderrText(): String = stderr.toString()

    companion object {
        /** ProcessHandler tags ANSI-decorated text with a [ProcessOutputType] key. */
        fun streamOf(outputType: Key<*>?): SessionStream =
            if (outputType != null && ProcessOutputType.isStderr(outputType)) SessionStream.STDERR
            else SessionStream.STDOUT
    }
}
