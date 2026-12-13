/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime

class RunOutputLayoutTest {

    private val root = File("/tmp/hostkit-runs")

    @Test
    fun `timestamp uses second resolution yyyyMMdd-HHmmss`() {
        val now = LocalDateTime.of(2026, 3, 7, 9, 5, 4)

        assertEquals("20260307-090504", RunOutputLayout.timestamp(now))
    }

    @Test
    fun `uniqueDirectory returns the base when it is free`() {
        val base = File(root, "20260307-090504-ncu")
        val consulted = mutableListOf<File>()

        val result = RunOutputLayout.uniqueDirectory(base) { candidate ->
            consulted += candidate
            false
        }

        assertEquals(base, result)
        assertEquals(listOf(base), consulted)
    }

    @Test
    fun `uniqueDirectory appends -2 when the base exists`() {
        val base = File(root, "20260307-090504-ncu")

        val result = RunOutputLayout.uniqueDirectory(base) { it == base }

        assertEquals(File(root, "20260307-090504-ncu-2"), result)
    }

    @Test
    fun `uniqueDirectory appends -3 when base and -2 exist`() {
        val base = File(root, "20260307-090504-ncu")
        val taken = setOf(base, File(root, "20260307-090504-ncu-2"))

        val result = RunOutputLayout.uniqueDirectory(base) { it in taken }

        assertEquals(File(root, "20260307-090504-ncu-3"), result)
    }

    @Test
    fun `uniqueDirectory consults the injected predicate for every candidate`() {
        val base = File(root, "20260307-090504-ncu")
        val consulted = mutableListOf<File>()

        RunOutputLayout.uniqueDirectory(base) { candidate ->
            consulted += candidate
            candidate == base || candidate == File(root, "20260307-090504-ncu-2")
        }

        assertEquals(
            listOf(base, File(root, "20260307-090504-ncu-2"), File(root, "20260307-090504-ncu-3")),
            consulted,
        )
    }

    @Test
    fun `default predicate reflects the real filesystem`(@TempDir tempDir: File) {
        val base = File(tempDir, "run")
        assertEquals(base, RunOutputLayout.uniqueDirectory(base))

        assertTrue(base.mkdirs())
        assertEquals(File(tempDir, "run-2"), RunOutputLayout.uniqueDirectory(base))

        assertTrue(File(tempDir, "run-2").mkdirs())
        assertEquals(File(tempDir, "run-3"), RunOutputLayout.uniqueDirectory(base))
    }
}
