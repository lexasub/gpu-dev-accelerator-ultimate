/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaGdbProcessTableModelTest {

    private val processes = listOf(
        CudaGdbProcess(42, "python3", "512 MiB", "python3 train.py", gpu = true),
        CudaGdbProcess(7, "systemd", null, "/sbin/init")
    )

    @Test
    fun `defaults to GPU processes when a GPU process exists`() {
        val model = CudaGdbProcessTableModel(processes)

        assertTrue(model.isGpuOnly)
        assertTrue(model.hasGpuProcesses)
        assertEquals(1, model.rowCount)
        assertEquals(42, model.itemAt(0)?.pid)
        assertEquals(42, model.getValueAt(0, 0))
        assertEquals("python3", model.getValueAt(0, 1))
        assertEquals("512 MiB", model.getValueAt(0, 2))
        assertEquals("python3 train.py", model.getValueAt(0, 3))
    }

    @Test
    fun `clearing GPU-only shows every process`() {
        val model = CudaGdbProcessTableModel(processes)

        model.setGpuOnly(false)

        assertEquals(2, model.rowCount)
        assertEquals(listOf(42, 7), (0 until model.rowCount).map { model.itemAt(it)?.pid })
        assertNull(model.getValueAt(1, 2))
    }

    @Test
    fun `query filters by command line and pid`() {
        val model = CudaGdbProcessTableModel(processes)
        model.setGpuOnly(false)

        model.setQuery("init")

        assertEquals(1, model.rowCount)
        assertEquals(7, model.itemAt(0)?.pid)

        model.setQuery("42")

        assertEquals(1, model.rowCount)
        assertEquals(42, model.itemAt(0)?.pid)
    }

    @Test
    fun `no GPU process means the toggle starts disabled and unchecked`() {
        val model = CudaGdbProcessTableModel(listOf(processes[1]))

        assertFalse(model.isGpuOnly)
        assertFalse(model.hasGpuProcesses)
        assertEquals(1, model.rowCount)
    }

    @Test
    fun `matches agrees with filter for the same query and GPU-only flag`() {
        val queries = listOf("", "python", "PYTHON", "  init ", "42", "999", "train.py")
        for (gpuOnly in listOf(false, true)) {
            for (query in queries) {
                val expected = CudaGdbProcessList.filter(processes, query, gpuOnly)
                val perRow = processes.filter { CudaGdbProcessList.matches(it, query, gpuOnly) }
                assertEquals(expected, perRow, "query='$query' gpuOnly=$gpuOnly")
            }
        }
    }

    @Test
    fun `query is trimmed and case-insensitive`() {
        val model = CudaGdbProcessTableModel(processes)
        model.setGpuOnly(false)

        model.setQuery("  PYTHON3  ")

        assertEquals(1, model.rowCount)
        assertEquals(42, model.itemAt(0)?.pid)
    }

    @Test
    fun `empty snapshot has no rows but keeps its columns`() {
        val model = CudaGdbProcessTableModel(emptyList())

        assertFalse(model.isGpuOnly)
        assertFalse(model.hasGpuProcesses)
        assertEquals(0, model.rowCount)
        assertEquals(4, model.columnCount)
        assertEquals(
            listOf("PID", "Process", "GPU memory", "Command line"),
            (0 until model.columnCount).map { model.getColumnName(it) }
        )
    }

    @Test
    fun `query matching CPU-memory text does not match a process`() {
        val process = CudaGdbProcess(100, "worker", "512 MiB", "./worker --iters 10")

        assertFalse(CudaGdbProcessList.matches(process, "512"))
        assertFalse(CudaGdbProcessList.matches(process, "512 MiB"))
        assertFalse(CudaGdbProcessList.matches(process, "  mib  "))
        assertTrue(CudaGdbProcessList.matches(process, "WORKER"))
    }
}
