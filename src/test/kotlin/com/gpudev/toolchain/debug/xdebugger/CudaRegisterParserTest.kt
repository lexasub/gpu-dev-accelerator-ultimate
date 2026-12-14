/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CudaRegisterParserTest {

    @Test
    fun `parses common gdb and cuda-gdb register rows`() {
        val text = """
            R0             0x0     0
            R1             0x1     1
            pc             0x00007fffd527d290  0x7fffd527d290 <probeKernel+0>
            ${'$'}rflags        0x246    [ PF ZF IF ]
        """.trimIndent()

        val registers = CudaRegisterParser.parse(text)

        assertEquals(
            listOf(
                CudaRegister("R0", "0x0", "0"),
                CudaRegister("R1", "0x1", "1"),
                CudaRegister("pc", "0x00007fffd527d290", "0x7fffd527d290 <probeKernel+0>"),
                CudaRegister("rflags", "0x246", "[ PF ZF IF ]")
            ),
            registers
        )
    }

    @Test
    fun `skips headers junk and malformed lines`() {
        val text = """
            Register dump:
            ===
            
            not a register
            R2 0x2 2
            bad line with spaces only name
            CC 0x1
        """.trimIndent()

        val registers = CudaRegisterParser.parse(text)

        assertEquals(
            listOf(
                CudaRegister("R2", "0x2", "2"),
                CudaRegister("CC", "0x1", "")
            ),
            registers
        )
    }
}
