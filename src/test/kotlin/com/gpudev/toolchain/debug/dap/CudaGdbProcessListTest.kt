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

class CudaGdbProcessListTest {

    @Test
    fun `ps parser skips the header and keeps the full command line`() {
        val stdout = """
            PID COMMAND         COMMAND
              1 systemd         /sbin/init splash
           4242 python3         python3 train.py --epochs 10
        """.trimIndent()

        val processes = CudaGdbProcessList.parsePs(stdout)

        assertEquals(listOf(1, 4242), processes.map { it.pid })
        assertEquals("systemd", processes[0].name)
        assertEquals("/sbin/init splash", processes[0].commandLine)
        assertEquals("python3 train.py --epochs 10", processes[1].commandLine)
        assertFalse(processes[1].gpu)
    }

    @Test
    fun `ps parser ignores non-numeric rows`() {
        val stdout = """
            PID COMMAND COMMAND
            nocontent
                ABC broken
              9 bash -bash
        """.trimIndent()

        assertEquals(listOf(9), CudaGdbProcessList.parsePs(stdout).map { it.pid })
    }

    @Test
    fun `nvidia-smi parser reads pid name and memory without a header`() {
        val stdout = """
            4242, /usr/local/bin/python3, 1536 MiB
            17, [Not Supported], [N/A]
            4242, /usr/local/bin/python3, 1024 MiB
        """.trimIndent()

        val gpuProcesses = CudaGdbProcessList.parseNvidiaSmi(stdout)

        assertEquals(2, gpuProcesses.size)
        assertEquals(4242, gpuProcesses[0].pid)
        assertEquals("python3", gpuProcesses[0].name)
        assertEquals("1536 MiB", gpuProcesses[0].usedMemory)
        assertTrue(gpuProcesses[0].gpu)
        assertEquals("pid 17", gpuProcesses[1].name)
        assertNull(gpuProcesses[1].usedMemory)
    }

    @Test
    fun `nvidia-smi parser handles quoted names and the empty answer`() {
        assertEquals(emptyList<CudaGdbProcess>(), CudaGdbProcessList.parseNvidiaSmi("No running processes found"))

        val gpuProcesses = CudaGdbProcessList.parseNvidiaSmi("""7, "/opt/my app/train", 10 MiB""")

        assertEquals(1, gpuProcesses.size)
        assertEquals("train", gpuProcesses.single().name)
        assertEquals("10 MiB", gpuProcesses.single().usedMemory)
    }

    @Test
    fun `merge puts GPU processes first and enriches them with the ps command line`() {
        val gpuProcesses = listOf(CudaGdbProcess(42, "python3", "512 MiB", null, gpu = true))
        val allProcesses = listOf(
            CudaGdbProcess(1, "systemd", commandLine = "/sbin/init"),
            CudaGdbProcess(42, "python", commandLine = "python3 train.py")
        )

        val merged = CudaGdbProcessList.merge(gpuProcesses, allProcesses)

        assertEquals(listOf(42, 1), merged.map { it.pid })
        assertEquals("python3 train.py", merged[0].commandLine)
        assertEquals("512 MiB", merged[0].usedMemory)
        assertTrue(merged[0].gpu)
        assertFalse(merged[1].gpu)
    }

    @Test
    fun `filter matches pid name and command line and can stay GPU only`() {
        val processes = listOf(
            CudaGdbProcess(42, "python3", "512 MiB", "python3 train.py", gpu = true),
            CudaGdbProcess(7, "systemd", null, "/sbin/init")
        )

        assertEquals(listOf(42), CudaGdbProcessList.filter(processes, "train").map { it.pid })
        assertEquals(listOf(42), CudaGdbProcessList.filter(processes, "42").map { it.pid })
        assertEquals(listOf(7), CudaGdbProcessList.filter(processes, "SYSTEM").map { it.pid })
        assertEquals(listOf(42), CudaGdbProcessList.filter(processes, "", gpuOnly = true).map { it.pid })
        assertEquals(listOf(42, 7), CudaGdbProcessList.filter(processes, "", gpuOnly = false).map { it.pid })
    }

    @Test
    fun `selection error reuses the terminal pid rules and reports a stale pid`() {
        val available = listOf(CudaGdbProcess(42, "python3"))

        assertTrue(CudaGdbProcessList.selectionError("", available)!!.contains("Enter the PID"))
        assertTrue(CudaGdbProcessList.selectionError("abc", available)!!.contains("digits"))
        assertTrue(CudaGdbProcessList.selectionError("0", available)!!.contains("greater than 0"))
        assertTrue(CudaGdbProcessList.selectionError("9999", available)!!.contains("not in the listed"))
        assertNull(CudaGdbProcessList.selectionError("42", available))
        assertNull(CudaGdbProcessList.selectionError("9999", emptyList()))
    }

    @Test
    fun `attach json is the minimal DAP attach object`() {
        assertEquals("""{"pid":4242}""", CudaGdbProcessList.attachJson(4242))
    }

    @Test
    fun `nvidia-smi command uses the configured executable or PATH`() {
        assertEquals(
            listOf("nvidia-smi") + CudaGdbProcessList.NVIDIA_SMI_ARGS,
            CudaGdbProcessList.nvidiaSmiCommand("  ")
        )
        assertEquals(
            listOf("/opt/cuda/bin/nvidia-smi") + CudaGdbProcessList.NVIDIA_SMI_ARGS,
            CudaGdbProcessList.nvidiaSmiCommand("/opt/cuda/bin/nvidia-smi")
        )
    }
}
