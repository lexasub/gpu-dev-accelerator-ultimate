/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CudaGdbDapAdapterTest {

    @Test
    fun `resource path is stable`() {
        assertEquals("/dap/cuda_gdb_dap_adapter.py", CudaGdbDapAdapter.RESOURCE_PATH)
        assertEquals("cuda_gdb_dap_adapter.py", CudaGdbDapAdapter.SCRIPT_NAME)
    }

    @Test
    fun `buildCommand uses defaults`() {
        val cmd = CudaGdbDapAdapter.buildCommand(scriptPath = "/tmp/cuda_gdb_dap_adapter.py")
        assertEquals(
            listOf("python3", "/tmp/cuda_gdb_dap_adapter.py", "--cuda-gdb", "cuda-gdb"),
            cmd
        )
    }

    @Test
    fun `buildCommand respects custom python cuda-gdb and extra args`() {
        val cmd = CudaGdbDapAdapter.buildCommand(
            scriptPath = "/opt/adapter.py",
            python = "/usr/bin/python3.11",
            cudaGdb = "/usr/local/cuda/bin/cuda-gdb",
            extraGdbArgs = listOf("-q", "-nx")
        )
        assertEquals(
            listOf(
                "/usr/bin/python3.11",
                "/opt/adapter.py",
                "--cuda-gdb", "/usr/local/cuda/bin/cuda-gdb",
                "--gdb-arg", "-q",
                "--gdb-arg", "-nx"
            ),
            cmd
        )
    }

    @Test
    fun `buildCommand ignores blank extra args and blank overrides fall back to defaults`() {
        val cmd = CudaGdbDapAdapter.buildCommand(
            scriptPath = "/tmp/adapter.py",
            python = "  ",
            cudaGdb = "",
            extraGdbArgs = listOf("", "  ", "-q")
        )
        assertEquals(
            listOf("python3", "/tmp/adapter.py", "--cuda-gdb", "cuda-gdb", "--gdb-arg", "-q"),
            cmd
        )
    }

    @Test
    fun `buildCommand rejects blank script path`() {
        assertThrows<IllegalArgumentException> {
            CudaGdbDapAdapter.buildCommand(scriptPath = " ")
        }
    }

    @Test
    fun `launchArgsTemplate contains required keys and omits defaults`() {
        val args = CudaGdbDapAdapter.launchArgsTemplate(
            program = "/repo/build/app",
            args = listOf("--flag", "v"),
            cwd = "/repo",
            stopOnEntry = true,
            cudaGdbPath = "/usr/local/cuda/bin/cuda-gdb"
        )
        assertEquals("/repo/build/app", args[CudaGdbDapAdapter.LaunchArgs.PROGRAM])
        assertEquals(listOf("--flag", "v"), args[CudaGdbDapAdapter.LaunchArgs.ARGS])
        assertEquals("/repo", args[CudaGdbDapAdapter.LaunchArgs.CWD])
        assertEquals(true, args[CudaGdbDapAdapter.LaunchArgs.STOP_ON_ENTRY])
        assertEquals("/usr/local/cuda/bin/cuda-gdb", args[CudaGdbDapAdapter.LaunchArgs.CUDA_GDB_PATH])
    }

    @Test
    fun `launchArgsTemplate omits empty optional fields`() {
        val args = CudaGdbDapAdapter.launchArgsTemplate(program = "/repo/app")
        assertEquals(setOf("program", "cudaGdbPath"), args.keys)
        assertFalse(args.containsKey("args"))
        assertFalse(args.containsKey("cwd"))
        assertFalse(args.containsKey("stopOnEntry"))
    }

    @Test
    fun `launch arg key for exception filters is stable`() {
        assertEquals("exceptionFilters", CudaGdbDapAdapter.LaunchArgs.EXCEPTION_FILTERS)
        assertFalse(CudaGdbDapAdapter.launchArgsTemplate(program = "/repo/app").containsKey("exceptionFilters"))
    }

    @Test
    fun `attachArgsTemplate contains process id and cuda-gdb path`() {
        val args = CudaGdbDapAdapter.attachArgsTemplate(processId = 4242, cudaGdbPath = "cuda-gdb")
        assertEquals(4242, args[CudaGdbDapAdapter.AttachArgs.PROCESS_ID])
        assertEquals("cuda-gdb", args[CudaGdbDapAdapter.AttachArgs.CUDA_GDB_PATH])
        assertTrue(args.containsKey("processId"))
    }
}
