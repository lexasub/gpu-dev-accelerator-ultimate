/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.hostkit.remote.PrefixPathMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
            pathMapping = DapPathMapping(
                program = { "/remote/app" },
                cwd = { "/remote/work" }
            )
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
    fun `launch arguments map only absolute path arguments`() {
        val options = CudaGdbDapRequest.parseJsonObject(
            """
            {
              "args": ["--flag", "-O2", "rel/input.dat", "/local/ws/in.dat", "/opt/outside.dat"]
            }
            """.trimIndent()
        )

        val args = CudaGdbDapRequest.launchArguments(
            program = "/local/ws/app",
            cwd = "/local/ws",
            optionArgs = options,
            pathMapping = DapPathMapping(
                argument = CudaGdbDapPaths.argumentMapper(PrefixPathMapper("/local/ws", "/mnt/ws"))
            )
        )

        assertEquals(
            listOf("--flag", "-O2", "rel/input.dat", "/mnt/ws/in.dat", "/opt/outside.dat"),
            args["args"]
        )
    }

    @Test
    fun `launch arguments leave args untouched without a remote mapper`() {
        val args = CudaGdbDapRequest.launchArguments(
            program = "/local/app",
            cwd = null,
            optionArgs = mapOf("args" to listOf("--flag", "/local/data"))
        )

        assertEquals(listOf("--flag", "/local/data"), args["args"])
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

    @Test
    fun `launch arguments pass exception filters from json options`() {
        val options = CudaGdbDapRequest.parseJsonObject(
            """{"exceptionFilters": ["cuda", " host-signals ", "cuda", ""]}"""
        )

        val args = CudaGdbDapRequest.launchArguments(program = "/app", cwd = null, optionArgs = options)

        assertEquals(listOf("cuda", "host-signals"), args["exceptionFilters"])
    }

    @Test
    fun `exception filters accept comma separated string and dedupe`() {
        assertEquals(
            listOf("cuda", "cuda-api", "cpp-throw"),
            CudaGdbDapRequest.exceptionFilters(mapOf("exceptionFilters" to "cuda, cuda-api cpp-throw,cuda"))
        )
        assertEquals(
            listOf("cuda-memory"),
            CudaGdbDapRequest.exceptionFilters(mapOf("exceptionFilters" to listOf(" cuda-memory ", " ")))
        )
    }

    @Test
    fun `exception filters are absent when not configured`() {
        assertEquals(emptyList<String>(), CudaGdbDapRequest.exceptionFilters(emptyMap()))
        assertEquals(emptyList<String>(), CudaGdbDapRequest.exceptionFilters(mapOf("exceptionFilters" to 42)))
        val args = CudaGdbDapRequest.launchArguments(program = "/app", cwd = null)
        assertNull(args["exceptionFilters"])
    }

    @Test
    fun `json pid only attach renders only pid and processId`() {
        val options = CudaGdbDapRequest.parseJsonObject(CudaGdbProcessList.attachJson(4242))

        val args = CudaGdbDapRequest.attachArguments(options)

        assertEquals(mapOf("pid" to 4242, "processId" to 4242), args)
    }

    @Test
    fun `launch request carries the executable and its arguments`() {
        val options = CudaGdbDapRequest.parseJsonObject(
            """{"program": "/opt/app", "args": ["--iterations", "8"], "cwd": "/opt/work"}"""
        )

        val args = CudaGdbDapRequest.launchArguments(
            program = "/default/app",
            cwd = "/default/work",
            optionArgs = options
        )

        assertEquals(
            mapOf(
                "program" to "/opt/app",
                "args" to listOf("--iterations", "8"),
                "cwd" to "/opt/work"
            ),
            args
        )
    }

    @Test
    fun `json argument escaping preserves quotes and backslashes`() {
        val options = CudaGdbDapRequest.parseJsonObject(
            """{"args": ["--label=\"hello world\"", "C:\\models\\a.bin", "/tmp/back\\slash"]}"""
        )

        val args = CudaGdbDapRequest.launchArguments(program = "/app", cwd = null, optionArgs = options)

        assertEquals(
            listOf("--label=\"hello world\"", "C:\\models\\a.bin", "/tmp/back\\slash"),
            args["args"]
        )
    }

    @Test
    fun `invalid json pid is rejected with the picker hint`() {
        val zero = CudaGdbDapRequest.parseJsonObject("""{"pid": 0}""")
        val negative = CudaGdbDapRequest.parseJsonObject("""{"processId": -7}""")
        val nonNumeric = CudaGdbDapRequest.parseJsonObject("""{"pid": "12abc"}""")

        val error = assertThrows<IllegalStateException> { CudaGdbDapAttach.requirePid(zero) }

        val message = error.message.orEmpty()
        assertTrue(message.contains("\"pid\""))
        assertTrue(message.contains("""{"pid":4242}"""))
        assertThrows<IllegalStateException> { CudaGdbDapAttach.requirePid(negative) }
        assertThrows<IllegalStateException> { CudaGdbDapAttach.requirePid(nonNumeric) }
        assertEquals(31, CudaGdbDapAttach.requirePid(CudaGdbDapRequest.parseJsonObject("""{"pid": 31}""")))
    }
}
