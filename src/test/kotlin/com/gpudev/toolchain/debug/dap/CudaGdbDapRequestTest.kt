/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

class CudaGdbDapRequestTest {

    @Test
    fun `launch arguments use explicit file and cwd when options empty`() {
        val args = CudaGdbDapRequest.launchArguments(
            program = "/local/app",
            cwd = "/local/work",
            optionArgs = emptyMap()
        )

        assertEquals("/local/app", args["program"])
        assertEquals("/local/work", args["cwd"])
    }

    @Test
    fun `launch arguments merge json options and map paths`() {
        val options = CudaGdbDapRequest.parseJsonObject(
            """
            {
              "args": ["--flag", "v"],
              "env": {"B": "2", "A": "1"},
              "stopOnEntry": true,
              "cudaGdbPath": "/remote/bin/cuda-gdb"
            }
            """.trimIndent()
        )

        val args = CudaGdbDapRequest.launchArguments(
            program = "/local/app",
            cwd = "/local/work",
            optionArgs = options,
            programMapper = { "/remote/app" },
            cwdMapper = { "/remote/work" }
        )

        assertEquals("/remote/app", args["program"])
        assertEquals(listOf("--flag", "v"), args["args"])
        assertEquals("/remote/work", args["cwd"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(mapOf("A" to "1", "B" to "2"), args["env"] as Map<String, String>)
        assertEquals(true, args["stopOnEntry"])
        assertEquals("/remote/bin/cuda-gdb", args["cudaGdbPath"])
    }

    @Test
    fun `launch arguments prefer explicit program and cwd from options`() {
        val args = CudaGdbDapRequest.launchArguments(
            program = "/local/default",
            cwd = "/local/default-cwd",
            optionArgs = mapOf("program" to "/opt/app", "cwd" to "/opt")
        )

        assertEquals("/opt/app", args["program"])
        assertEquals("/opt", args["cwd"])
    }

    @Test
    fun `attach pid reads processId or pid`() {
        assertEquals(42, CudaGdbDapRequest.attachPid(mapOf("processId" to 42)))
        assertEquals(43, CudaGdbDapRequest.attachPid(mapOf("pid" to "43")))
        assertNull(CudaGdbDapRequest.attachPid(mapOf("attachPort" to "44")))
        assertNull(CudaGdbDapRequest.attachPid(mapOf("processId" to 0)))
        assertNull(CudaGdbDapRequest.attachPid(mapOf("pid" to "nope")))
        assertNull(CudaGdbDapRequest.attachPid(emptyMap()))
    }

    @Test
    fun `attach arguments keep placeholder when pid missing`() {
        assertEquals(mapOf("pid" to 0, "processId" to 0), CudaGdbDapRequest.attachArguments(emptyMap()))
        assertEquals(mapOf("pid" to 7, "processId" to 7), CudaGdbDapRequest.attachArguments(mapOf("pid" to 7)))
    }

    @Test
    fun `stable adapter script path uses fixed name`() {
        val path = CudaGdbDapRequest.stableAdapterScriptPath(Path.of("/tmp/gpudev"))
        assertEquals(Path.of("/tmp/gpudev/cuda_gdb_dap_adapter.py"), path)
    }

    @Test
    fun `parseJsonObject returns empty map for invalid input`() {
        assertEquals(emptyMap<String, Any?>(), CudaGdbDapRequest.parseJsonObject(""))
        assertEquals(emptyMap<String, Any?>(), CudaGdbDapRequest.parseJsonObject("{"))
        assertEquals(emptyMap<String, Any?>(), CudaGdbDapRequest.parseJsonObject("[1]"))
    }
}
