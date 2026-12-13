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
        assertEquals(42, model.processAt(0)?.pid)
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
        assertEquals(listOf(42, 7), (0 until model.rowCount).map { model.processAt(it)?.pid })
        assertNull(model.getValueAt(1, 2))
    }

    @Test
    fun `query filters by command line and pid`() {
        val model = CudaGdbProcessTableModel(processes)
        model.setGpuOnly(false)

        model.setQuery("init")

        assertEquals(1, model.rowCount)
        assertEquals(7, model.processAt(0)?.pid)

        model.setQuery("42")

        assertEquals(1, model.rowCount)
        assertEquals(42, model.processAt(0)?.pid)
    }

    @Test
    fun `no GPU process means the toggle starts disabled and unchecked`() {
        val model = CudaGdbProcessTableModel(listOf(processes[1]))

        assertFalse(model.isGpuOnly)
        assertFalse(model.hasGpuProcesses)
        assertEquals(1, model.rowCount)
    }
}
