/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CudaGdbCommandBuilderTest {

    @Test
    fun `builds a minimal session without debugger or program arguments`() {
        assertEquals(
            listOf("/usr/local/cuda/bin/cuda-gdb", "--args", "/repo/build/app"),
            CudaGdbCommandBuilder.build(
                "/usr/local/cuda/bin/cuda-gdb",
                "",
                "/repo/build/app",
                ""
            )
        )
    }

    @Test
    fun `debugger flags stay before --args and program arguments after the executable`() {
        assertEquals(
            listOf(
                "cuda-gdb", "-q", "-nx", "--args", "/repo/build/app", "--image", "input.ppm", "42"
            ),
            CudaGdbCommandBuilder.build(
                "cuda-gdb",
                "-q -nx",
                "/repo/build/app",
                "--image input.ppm 42"
            )
        )
    }

    @Test
    fun `quoted program arguments are preserved as single tokens`() {
        assertEquals(
            listOf("cuda-gdb", "--args", "/repo/app", "hello world", "two words"),
            CudaGdbCommandBuilder.build("cuda-gdb", "", "/repo/app", "\"hello world\" \"two words\"")
        )
    }

    @Test
    fun `presets are byte-identical to no presets when none is selected`() {
        val plain = CudaGdbCommandBuilder.build("/opt/cuda/bin/cuda-gdb", "-q -nx", "/repo/app", "42")
        assertEquals(
            plain,
            CudaGdbCommandBuilder.build(
                "/opt/cuda/bin/cuda-gdb",
                "-q -nx",
                "/repo/app",
                "42",
                CudaGdbStartupPresets.NONE
            )
        )
    }

    @Test
    fun `presets expand to -ex pairs after extra arguments and before --args`() {
        val presets = CudaGdbStartupPresets(
            breakOnLaunch = true,
            breakOnError = true,
            noPagination = true,
            runOnStart = true
        )
        assertEquals(
            listOf(
                "cuda-gdb", "-q", "-nx",
                "-ex", "set pagination off",
                "-ex", "set cuda break_on_launch application",
                "-ex", "set cuda api_failures stop",
                "-ex", "run",
                "--args", "/repo/build/app", "--image", "input.ppm", "42"
            ),
            CudaGdbCommandBuilder.build("cuda-gdb", "-q -nx", "/repo/build/app", "--image input.ppm 42", presets)
        )
    }

    @Test
    fun `presets stay before --args with tokenized program arguments`() {
        assertEquals(
            listOf(
                "cuda-gdb",
                "-ex", "set pagination off",
                "--args", "/repo/app", "data/input.bin"
            ),
            CudaGdbCommandBuilder.build(
                "cuda-gdb",
                "",
                "/repo/app",
                listOf("data/input.bin"),
                CudaGdbStartupPresets(noPagination = true)
            )
        )
    }
}
