/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CudaFocusCommandsTest {

    @Test
    fun `builds the documented cuda-gdb focus switches`() {
        assertEquals("cuda kernel 1", CudaFocusCommands.kernelFocus(1))
        assertEquals("cuda block (8,0,0)", CudaFocusCommands.blockFocus(CudaDim3(8, 0, 0)))
        assertEquals("cuda thread (15,0,0)", CudaFocusCommands.threadFocus(CudaDim3(15, 0, 0)))
        assertEquals("cuda device 0 sm 1 warp 2", CudaFocusCommands.warpFocus(0, 1, 2))
        assertEquals("cuda device 0 sm 1 warp 2 lane 3", CudaFocusCommands.laneFocus(0, 1, 2, 3))
    }

    @Test
    fun `wraps console commands as MI interpreter-exec`() {
        assertEquals(
            "-interpreter-exec console \"info cuda kernels\"",
            CudaFocusCommands.miConsole("info cuda kernels")
        )
        assertEquals(
            "-interpreter-exec console \"cuda thread (15,0,0)\"",
            CudaFocusCommands.miConsole("cuda thread (15,0,0)")
        )
    }

    @Test
    fun `builds stack and var object commands`() {
        assertEquals("-stack-list-frames", CudaFocusCommands.STACK_FRAMES)
        assertEquals("-stack-list-variables --simple-values", CudaFocusCommands.FRAME_VARIABLES)
        assertEquals("-stack-select-frame 3", CudaFocusCommands.selectFrame(3))
        assertEquals("-var-create - @ \"buf\"", CudaFocusCommands.varCreate("buf"))
        assertEquals("-var-create - @ \"*ptr\"", CudaFocusCommands.varCreate("*ptr"))
        assertEquals(
            "-var-list-children --all-values \"var1\"",
            CudaFocusCommands.varListChildren("var1")
        )
    }

    @Test
    fun `builds an MI evaluate-expression command with a quoted expression`() {
        assertEquals("-data-evaluate-expression \"x + 1\"", CudaFocusCommands.evaluate("x + 1"))
        assertEquals(
            "-data-evaluate-expression \"a\\\"b\"",
            CudaFocusCommands.evaluate("a\"b")
        )
    }

    @Test
    fun `prefers the most specific focus path`() {
        assertEquals(
            "cuda device 1 sm 2 warp 3 lane 4",
            CudaFocusCommands.forPath(
                CudaFocusPath(device = 1, sm = 2, warp = 3, lane = 4, thread = CudaDim3(4))
            )
        )
        assertEquals(
            "cuda device 1 sm 2 warp 3",
            CudaFocusCommands.forPath(CudaFocusPath(device = 1, sm = 2, warp = 3))
        )
        assertEquals(
            "cuda thread (7,0,0)",
            CudaFocusCommands.forPath(CudaFocusPath(thread = CudaDim3(7, 0, 0)))
        )
        assertEquals(
            "cuda block (1,2,0)",
            CudaFocusCommands.forPath(CudaFocusPath(block = CudaDim3(1, 2, 0)))
        )
        assertEquals("cuda kernel 5", CudaFocusCommands.forPath(CudaFocusPath(kernel = 5)))
        assertNull(CudaFocusCommands.forPath(CudaFocusPath()))
    }
}
