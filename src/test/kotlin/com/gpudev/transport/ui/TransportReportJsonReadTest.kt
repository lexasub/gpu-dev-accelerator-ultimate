/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TransportReportJsonReadTest {

    @Test
    fun `reads a regular report file`(@TempDir dir: Path) {
        val report = Files.writeString(dir.resolve("report.json"), "{\"schema\":1}")

        val result = readReportJson(report)

        val ok = assertInstanceOf(JsonRead.Ok::class.java, result)
        assertEquals("{\"schema\":1}", ok.text)
    }

    @Test
    fun `reports a missing file`(@TempDir dir: Path) {
        val missing = dir.resolve("missing.json")

        val result = readReportJson(missing)

        val failure = assertInstanceOf(JsonRead.Failed::class.java, result)
        assertEquals("Cannot read missing.json: file is missing or not a regular file", failure.message)
    }

    @Test
    fun `reports an oversized file`(@TempDir dir: Path) {
        val large = dir.resolve("large.json")
        Files.write(large, ByteArray((4L * 1024L * 1024L + 1L).toInt()))

        val result = readReportJson(large)

        val failure = assertInstanceOf(JsonRead.Failed::class.java, result)
        assertEquals("Cannot read large.json: file is too large", failure.message)
    }
}
