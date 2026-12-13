/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CudaGdbDapLaunchConfigTest {

    @Test
    fun `adapter command uses python stdio adapter shape`() {
        val config = CudaGdbDapLaunchConfig(
            adapterScript = "/opt/gpudev/cuda_gdb_dap_adapter.py",
            gdbPath = "/usr/local/cuda/bin/cuda-gdb"
        )

        assertEquals(
            listOf(
                "python3",
                "/opt/gpudev/cuda_gdb_dap_adapter.py",
                "--gdb",
                "/usr/local/cuda/bin/cuda-gdb",
                "--interpreter",
                "mi2"
            ),
            config.adapterCommand()
        )
    }

    @Test
    fun `adapter command honors python and interpreter overrides`() {
        val config = CudaGdbDapLaunchConfig(
            adapterScript = "adapter.py",
            gdbPath = "cuda-gdb",
            pythonCommand = "/usr/bin/python3.11",
            miInterpreter = "mi3"
        )

        assertEquals(
            listOf("/usr/bin/python3.11", "adapter.py", "--gdb", "cuda-gdb", "--interpreter", "mi3"),
            config.adapterCommand()
        )
    }

    @Test
    fun `launch arguments include required program and args`() {
        val config = CudaGdbDapLaunchConfig(adapterScript = "adapter.py")

        val args = config.launchArguments(
            program = "/remote/build/app",
            args = listOf("--image", "input.ppm", "42")
        )

        assertEquals(
            mapOf(
                "program" to "/remote/build/app",
                "args" to listOf("--image", "input.ppm", "42")
            ),
            args
        )
        assertFalse(args.containsKey("cwd"))
        assertFalse(args.containsKey("env"))
        assertFalse(args.containsKey("stopOnEntry"))
    }

    @Test
    fun `launch arguments include cwd env and stopOnEntry when provided`() {
        val config = CudaGdbDapLaunchConfig(adapterScript = "adapter.py")

        val args = config.launchArguments(
            program = "/repo/build/app",
            args = emptyList(),
            cwd = "/repo/build",
            env = mapOf("CUDA_VISIBLE_DEVICES" to "0", "A" to "1"),
            stopOnEntry = true
        )

        assertEquals("/repo/build", args["cwd"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(mapOf("A" to "1", "CUDA_VISIBLE_DEVICES" to "0"), args["env"] as Map<String, String>)
        assertEquals(true, args["stopOnEntry"])
    }

    @Test
    fun `launch arguments omit blank cwd and copy args list`() {
        val config = CudaGdbDapLaunchConfig(adapterScript = "adapter.py")
        val sourceArgs = mutableListOf("a")

        val args = config.launchArguments(program = "/app", args = sourceArgs, cwd = "  ")
        sourceArgs.add("mutated")

        assertEquals(listOf("a"), args["args"])
        assertFalse(args.containsKey("cwd"))
    }

    @Test
    fun `attach arguments contain pid`() {
        val config = CudaGdbDapLaunchConfig(adapterScript = "adapter.py")

        assertEquals(mapOf("pid" to 4242), config.attachArguments(4242))
    }

    @Test
    fun `blank config fields are rejected`() {
        assertThrows<IllegalArgumentException> { CudaGdbDapLaunchConfig(adapterScript = " ") }
        assertThrows<IllegalArgumentException> { CudaGdbDapLaunchConfig(adapterScript = "a", gdbPath = "") }
        assertThrows<IllegalArgumentException> { CudaGdbDapLaunchConfig(adapterScript = "a", pythonCommand = "") }
        assertThrows<IllegalArgumentException> { CudaGdbDapLaunchConfig(adapterScript = "a", miInterpreter = "") }
    }

    @Test
    fun `invalid launch or attach inputs are rejected`() {
        val config = CudaGdbDapLaunchConfig(adapterScript = "adapter.py")

        assertThrows<IllegalArgumentException> { config.launchArguments(program = "") }
        assertThrows<IllegalArgumentException> { config.attachArguments(0) }
        assertThrows<IllegalArgumentException> { config.attachArguments(-1) }
    }
}
