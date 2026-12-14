/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaMiTextTest {

    @Test
    fun `parses console records with C string escapes`() {
        val record = CudaMiRecords.parse("~\"line one\\nline two\\n\"")

        assertEquals(CudaMiRecord.Console("line one\nline two\n"), record)
    }

    @Test
    fun `decodes octal, hex and quoted escapes`() {
        assertEquals("AB", CudaMiText.decode("\\101\\102"))
        assertEquals("A", CudaMiText.decode("\\x41"))
        assertEquals("say \"hi\"", CudaMiText.decode("say \\\"hi\\\""))
        assertEquals("back\\slash", CudaMiText.decode("back\\\\slash"))
        assertEquals("a\nb\tc", CudaMiText.decode("a\\nb\\tc"))
    }

    @Test
    fun `escapes a console command for the MI interpreter`() {
        assertEquals("info cuda kernels", CudaMiText.escape("info cuda kernels"))
        assertEquals("say \\\"hi\\\"", CudaMiText.escape("say \"hi\""))
    }

    @Test
    fun `parses result and async records`() {
        val done = CudaMiRecords.parse("^done")
        assertEquals(CudaMiRecord.Result("done", isError = false, message = null), done)

        val error = CudaMiRecords.parse("^error,msg=\"No CUDA devices\"")
        assertEquals("error", (error as CudaMiRecord.Result).name)
        assertTrue(error.isError)
        assertEquals("No CUDA devices", error.message)

        val stopped = CudaMiRecords.parse("*stopped,reason=\"breakpoint-hit\"")
        assertEquals(
            CudaMiRecord.Async('*', "stopped", "breakpoint-hit", "reason=\"breakpoint-hit\""),
            stopped
        )

        val threadCreated = CudaMiRecords.parse("=thread-created,id=\"1\"")
        assertEquals('=', (threadCreated as CudaMiRecord.Async).token)
    }

    @Test
    fun `collector joins console chunks until a result arrives`() {
        val collector = CudaMiResponseCollector()

        collector.accept(CudaMiRecord.Console("  Kernel Parent Dev\n"))
        collector.accept(CudaMiRecord.Console("* 0 - 0\n"))
        assertFalse(collector.isComplete())
        collector.accept(CudaMiRecord.Result("done", isError = false, message = null))

        assertTrue(collector.isComplete())
        assertTrue(collector.succeeded())
        assertNull(collector.error())
        assertEquals("  Kernel Parent Dev\n* 0 - 0\n", collector.text())
    }

    @Test
    fun `collector reports the MI error message`() {
        val collector = CudaMiResponseCollector()
        collector.accept(CudaMiRecord.Result("error", isError = true, message = "No CUDA devices"))

        assertTrue(collector.isComplete())
        assertFalse(collector.succeeded())
        assertEquals("No CUDA devices", collector.error())
    }

    @Test
    fun `unrecognised lines stay other records`() {
        assertEquals(CudaMiRecord.Other("(cuda-gdb)"), CudaMiRecords.parse("(cuda-gdb)"))
        assertEquals(CudaMiRecord.Other(""), CudaMiRecords.parse(""))
    }

    @Test
    fun `field parsing keeps quoted commas inside a value`() {
        val record = CudaMiRecords.parse("^error,msg=\"a,b,c\",code=\"2\"") as CudaMiRecord.Result

        assertEquals("a,b,c", record.message)
        assertEquals("2", CudaMiRecords.field("msg=\"a,b,c\",code=\"2\"", "code"))
    }

    @Test
    fun `field parsing ignores key-like text inside quoted values`() {
        val body = "msg=\"reason=not-this\",reason=\"real\""

        assertEquals("real", CudaMiRecords.field(body, "reason"))
        assertEquals("reason=not-this", CudaMiRecords.field(body, "msg"))
    }
}
