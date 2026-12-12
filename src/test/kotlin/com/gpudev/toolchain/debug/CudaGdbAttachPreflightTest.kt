/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class CudaGdbAttachPreflightTest {

    @Test
    fun `the check is one cheap ps call without a header`() {
        assertEquals(
            listOf("ps", "-p", "4242", "-o", "comm="),
            CudaGdbAttachPreflight.command(4242)
        )
    }

    @Test
    fun `a command name on a successful ps means the process exists`() {
        assertSame(
            CudaGdbAttachPreflight.Status.Exists,
            CudaGdbAttachPreflight.parse(exitCode = 0, stdout = "python3\n")
        )
    }

    @Test
    fun `an empty result with ps exit code one means the process is missing`() {
        assertSame(
            CudaGdbAttachPreflight.Status.Missing,
            CudaGdbAttachPreflight.parse(exitCode = 1, stdout = "")
        )
        assertSame(
            CudaGdbAttachPreflight.Status.Missing,
            CudaGdbAttachPreflight.parse(exitCode = 1, stdout = "  \n")
        )
    }

    @Test
    fun `ps complaining with exit code one is unknown rather than a false negative`() {
        assertInstanceOf(
            CudaGdbAttachPreflight.Status.Unknown::class.java,
            CudaGdbAttachPreflight.parse(
                exitCode = 1,
                stdout = "",
                stderr = "Error: /proc must be mounted"
            )
        )
    }

    @Test
    fun `anything the check cannot prove is unknown and must not block`() {
        assertInstanceOf(
            CudaGdbAttachPreflight.Status.Unknown::class.java,
            CudaGdbAttachPreflight.parse(exitCode = -1, stdout = "", stderr = "ssh: connect to host failed")
        )
        assertInstanceOf(
            CudaGdbAttachPreflight.Status.Unknown::class.java,
            CudaGdbAttachPreflight.parse(exitCode = 0, stdout = "x", timedOut = true)
        )
        assertInstanceOf(
            CudaGdbAttachPreflight.Status.Unknown::class.java,
            CudaGdbAttachPreflight.parse(exitCode = 0, stdout = "   ")
        )
        val unsupported = CudaGdbAttachPreflight.parse(exitCode = 2, stdout = "", stderr = "ps: illegal option")
        val detail = assertInstanceOf(
            CudaGdbAttachPreflight.Status.Unknown::class.java,
            unsupported
        ).detail
        assertEquals("ps: illegal option", detail)
    }
}
