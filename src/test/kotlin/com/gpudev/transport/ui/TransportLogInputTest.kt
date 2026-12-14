/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TransportLogInputTest {

    @Test
    fun `accepts an existing regular file`(@TempDir dir: Path) {
        val log = Files.writeString(dir.resolve("decode.log"), "line\n")

        val result = TransportLogInput.check(log)

        val ok = assertInstanceOf(TransportLogInput.Result.Ok::class.java, result)
        assertEquals(log.toRealPath(), ok.path)
    }

    @Test
    fun `rejects a directory even when it exists`(@TempDir dir: Path) {
        val result = TransportLogInput.check(dir)

        val failure = assertInstanceOf(TransportLogInput.Result.Failed::class.java, result)
        assertTrue(failure.message.contains("regular file"), failure.message)
    }

    @Test
    fun `rejects a missing file`(@TempDir dir: Path) {
        val result = TransportLogInput.check(dir.resolve("missing.log"))

        val failure = assertInstanceOf(TransportLogInput.Result.Failed::class.java, result)
        assertTrue(failure.message.contains("does not exist"), failure.message)
    }

    @Test
    fun `rejects blank and null input`() {
        assertInstanceOf(TransportLogInput.Result.Failed::class.java, TransportLogInput.check(null as Path?))
        assertInstanceOf(TransportLogInput.Result.Failed::class.java, TransportLogInput.check("   "))
        assertInstanceOf(TransportLogInput.Result.Failed::class.java, TransportLogInput.check(""))
    }

    @Test
    fun `accepts a path string to an existing file`(@TempDir dir: Path) {
        val log = Files.writeString(dir.resolve("decode.log"), "line\n")

        val result = TransportLogInput.check(log.toString())

        assertInstanceOf(TransportLogInput.Result.Ok::class.java, result)
    }
}
