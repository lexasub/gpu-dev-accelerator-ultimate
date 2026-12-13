/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.hostkit.session.SessionOutputSink
import com.gpudev.hostkit.session.SessionStream
import com.intellij.execution.process.ProcessOutputType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerSessionAttachTest {

    /** Captured from `ncu --help`, Nsight Compute 2026.3.1. */
    private val ncuHelp = """
        General Options:
          --mode arg (=launch-and-attach)       Select the mode of interaction with the target application:
                                                  launch-and-attach
                                                  (launch and attach for profiling)
                                                  launch
                                                  (launch and suspend for later attach)
                                                  attach
                                                  (attach to launched application)
        Attach Options:
          --hostname arg                        Set hostname / ip address for connection target.
          --process-id arg                      Attach only to the process with this process ID.
    """.trimIndent()

    /** Captured from `nsys profile --help`, Nsight Systems 2026.3.2. */
    private val nsysHelp = """
        usage: nsys profile [<args>] [application] [<application args>]
        	--python-functions-trace=<json_file>
        	   Enable automatic annotations of PyTorch functions.
        	   If 'functions-trace' is used, nsys will generate an NVTX range for each call and
        	   attach tensor shapes and additional data as binary payloads.
        	--output=
        	   Set the report file name.
    """.trimIndent()

    @Test
    fun `ncu attach is accepted when the help documents mode and process id`() {
        assertTrue(ProfilerSessionAttach.supports(ProfilerSessionTool.NCU, ncuHelp))
    }

    @Test
    fun `ncu help without process id is rejected`() {
        val help = ncuHelp.lines().filterNot { it.contains("--process-id") }.joinToString("\n")

        assertFalse(ProfilerSessionAttach.supports(ProfilerSessionTool.NCU, help))
    }

    @Test
    fun `ncu help without an attach mode is rejected`() {
        val help = "--mode arg\n--process-id arg\nlaunch\n(launch and suspend for later attach)\n"

        assertFalse(ProfilerSessionAttach.supports(ProfilerSessionTool.NCU, help))
    }

    @Test
    fun `nsys 2026 help has no attach switch`() {
        assertFalse(ProfilerSessionAttach.supports(ProfilerSessionTool.NSYS, nsysHelp))
    }

    @Test
    fun `a future nsys attach switch is accepted`() {
        val help = "$nsysHelp\n\t--attach=\n\t   Attach to the process with the given pid.\n"

        assertTrue(ProfilerSessionAttach.supports(ProfilerSessionTool.NSYS, help))
    }

    @Test
    fun `nsys prose mentioning attach is not an attach switch`() {
        assertFalse(
            ProfilerSessionAttach.supports(
                ProfilerSessionTool.NSYS,
                "nsys will attach tensor shapes to the payload\n--attach-something=1"
            )
        )
    }

    @Test
    fun `probe commands ask the tool itself`() {
        assertEquals(
            listOf("/usr/bin/ncu", "--help"),
            ProfilerSessionAttach.helpCommand("/usr/bin/ncu", ProfilerSessionTool.NCU)
        )
        assertEquals(
            listOf("/usr/bin/nsys", "profile", "--help"),
            ProfilerSessionAttach.helpCommand("/usr/bin/nsys", ProfilerSessionTool.NSYS)
        )
    }

    @Test
    fun `unsupported messages name the real limitation`() {
        assertTrue(
            ProfilerSessionAttach.unsupportedMessage(ProfilerSessionTool.NSYS).contains("no attach-to-PID")
        )
        assertTrue(
            ProfilerSessionAttach.unsupportedMessage(ProfilerSessionTool.NCU).contains("--process-id")
        )
    }
}

class ProfilerSessionOutputTest {

    @Test
    fun `stdout and stderr are accumulated separately in arrival order`() {
        val sink = SessionOutputSink()

        sink.append("starting\n", SessionStream.STDOUT)
        sink.append("warning\n", SessionStream.STDERR)
        sink.append("done\n", SessionStream.STDOUT)

        assertEquals("starting\ndone\n", sink.stdoutText())
        assertEquals("warning\n", sink.stderrText())
    }

    @Test
    fun `process output types map to the matching capture stream`() {
        assertEquals(SessionStream.STDOUT, SessionOutputSink.streamOf(ProcessOutputType.STDOUT))
        assertEquals(SessionStream.STDERR, SessionOutputSink.streamOf(ProcessOutputType.STDERR))
        assertEquals(SessionStream.STDOUT, SessionOutputSink.streamOf(null))
    }
}
