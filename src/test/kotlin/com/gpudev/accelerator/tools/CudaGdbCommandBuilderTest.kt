/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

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
}
