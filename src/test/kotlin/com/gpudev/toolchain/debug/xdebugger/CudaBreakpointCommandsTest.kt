/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CudaBreakpointCommandsTest {

    @Test
    fun `ide lines become one-based gdb lines`() {
        assertEquals(CudaBreakpointSite("/ws/add.cu", 1), CudaBreakpointCommands.site("/ws/add.cu", 0))
        assertEquals(CudaBreakpointSite("/ws/add.cu", 42), CudaBreakpointCommands.site("/ws/add.cu", 41))
        assertEquals("42", CudaBreakpointCommands.site("/ws/add.cu", 41).line.toString())
    }

    @Test
    fun `an insert is pending so a not-yet-loaded library still gets the breakpoint`() {
        val command = CudaBreakpointCommands.insert(CudaBreakpointSite("/ws/add.cu", 12))

        assertEquals("-break-insert -f \"/ws/add.cu:12\"", command)
    }

    @Test
    fun `quotes and backslashes are escaped rather than breaking the MI string`() {
        val command = CudaBreakpointCommands.insert(CudaBreakpointSite("/ws/it\"s\\add.cu", 3))

        assertEquals("-break-insert -f \"/ws/it\\\"s\\\\add.cu:3\"", command)
    }

    @Test
    fun `a delete targets the number cuda-gdb assigned`() {
        assertEquals("-break-delete 7", CudaBreakpointCommands.delete(7))
    }

    @Test
    fun `the number is read from a breakpoint insertion reply`() {
        val body = "bkpt={number=\"2\",type=\"breakpoint\",disp=\"keep\",enabled=\"y\",addr=\"0x401000\"}"

        assertEquals(2L, CudaBreakpointCommands.breakpointNumber(body))
    }

    @Test
    fun `a reply without a breakpoint body carries no number`() {
        assertNull(CudaBreakpointCommands.breakpointNumber(""))
        assertNull(CudaBreakpointCommands.breakpointNumber("stopped-threads=\"all\""))
        assertNull(CudaBreakpointCommands.breakpointNumber("number=\"4\""))
    }
}
