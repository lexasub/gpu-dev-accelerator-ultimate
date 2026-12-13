/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.session

import com.intellij.execution.process.ProcessOutputType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Pins the stdout/stderr split of [SessionOutputSink].
 *
 * The sink is the only copy of the console text that a finished session can classify, so a chunk
 * landing in the wrong builder — or a read consuming the buffer — would silently corrupt the
 * captured output. These tests use plain values; no process handler or console is involved.
 */
class OutputSinkTest {

    @Test
    fun `keeps stdout and stderr in separate buffers`() {
        val sink = SessionOutputSink()

        sink.append("out-1\n", SessionStream.STDOUT)
        sink.append("err-1\n", SessionStream.STDERR)
        sink.append("out-2\n", SessionStream.STDOUT)
        sink.append("err-2\n", SessionStream.STDERR)

        assertEquals("out-1\nout-2\n", sink.stdoutText())
        assertEquals("err-1\nerr-2\n", sink.stderrText())
    }

    @Test
    fun `preserves arrival order inside one stream`() {
        val sink = SessionOutputSink()
        val chunks = listOf("a", "b", "c", "d")

        chunks.forEach { sink.append(it, SessionStream.STDERR) }

        assertEquals("abcd", sink.stderrText())
        assertEquals("", sink.stdoutText())
    }

    @Test
    fun `starts empty on both streams`() {
        val sink = SessionOutputSink()

        assertEquals("", sink.stdoutText())
        assertEquals("", sink.stderrText())
    }

    @Test
    fun `appending empty text leaves the buffers untouched`() {
        val sink = SessionOutputSink()
        sink.append("kept", SessionStream.STDOUT)

        sink.append("", SessionStream.STDOUT)
        sink.append("", SessionStream.STDERR)

        assertEquals("kept", sink.stdoutText())
        assertEquals("", sink.stderrText())
    }

    @Test
    fun `maps process output types onto session streams`() {
        assertEquals(SessionStream.STDOUT, SessionOutputSink.streamOf(ProcessOutputType.STDOUT))
        assertEquals(SessionStream.STDERR, SessionOutputSink.streamOf(ProcessOutputType.STDERR))
    }

    @Test
    fun `treats a missing output type as stdout`() {
        assertEquals(SessionStream.STDOUT, SessionOutputSink.streamOf(null))
    }

    @Test
    fun `text snapshots do not mutate the sink`() {
        val sink = SessionOutputSink()
        sink.append("before", SessionStream.STDOUT)

        val snapshot = sink.stdoutText()
        sink.append("-after", SessionStream.STDOUT)

        assertEquals("before", snapshot)
        assertEquals("before-after", sink.stdoutText())
    }
}
