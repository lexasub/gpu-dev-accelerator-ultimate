/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CudaGdbAttachCommandTest {

    @Test
    fun `attach names the PID with -p and never passes an executable or --args`() {
        val command = CudaGdbAttachCommand.build("cuda-gdb", "", 4321)

        assertEquals(listOf("cuda-gdb", "-p", "4321"), command)
        assertFalse(command.contains("--args"))
    }

    @Test
    fun `quiet startup comes first and extra flags keep their order before the pid`() {
        assertEquals(
            listOf("cuda-gdb", "-q", "-nx", "--nh", "-p", "4321"),
            CudaGdbAttachCommand.build("cuda-gdb", "-nx --nh", 4321, quiet = true)
        )
        assertEquals(
            listOf("/opt/cuda/bin/cuda-gdb", "-nx", "-p", "4321"),
            CudaGdbAttachCommand.build("/opt/cuda/bin/cuda-gdb", "-nx", 4321)
        )
    }

    @Test
    fun `quoted extra arguments stay single tokens`() {
        assertEquals(
            listOf("cuda-gdb", "--dir", "a b", "-p", "7"),
            CudaGdbAttachCommand.build("cuda-gdb", "--dir \"a b\"", 7)
        )
    }

    @Test
    fun `startup presets come after quiet and extra flags but before -p`() {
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
                "-p", "4321"
            ),
            CudaGdbAttachCommand.build("cuda-gdb", "-nx", 4321, quiet = true, presets = presets)
        )
    }

    @Test
    fun `an empty preset set is byte-identical to the previous attach command`() {
        assertEquals(
            listOf("cuda-gdb", "-q", "-p", "7"),
            CudaGdbAttachCommand.build("cuda-gdb", "", 7, quiet = true, presets = CudaGdbStartupPresets.NONE)
        )
    }

    @Test
    fun `a blank gdb path or an impossible pid is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            CudaGdbAttachCommand.build("  ", "", 7)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CudaGdbAttachCommand.build("cuda-gdb", "", 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CudaGdbAttachCommand.build("cuda-gdb", "", -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CudaGdbAttachCommand.build("cuda-gdb", "", CudaGdbAttachCommand.MAX_PID + 1)
        }
    }

    @Test
    fun `pid parsing trims outer whitespace and rejects anything but positive digits`() {
        assertEquals(4321L, CudaGdbAttachCommand.parsePid(" 4321 "))
        assertEquals(4321L, CudaGdbAttachCommand.parsePid("04321"))
        assertEquals(CudaGdbAttachCommand.MAX_PID, CudaGdbAttachCommand.parsePid("${CudaGdbAttachCommand.MAX_PID}"))

        assertNull(CudaGdbAttachCommand.parsePid(""))
        assertNull(CudaGdbAttachCommand.parsePid("   "))
        assertNull(CudaGdbAttachCommand.parsePid("12a"))
        assertNull(CudaGdbAttachCommand.parsePid("1 2"))
        assertNull(CudaGdbAttachCommand.parsePid("+42"))
        assertNull(CudaGdbAttachCommand.parsePid("-42"))
        assertNull(CudaGdbAttachCommand.parsePid("0"))
        assertNull(CudaGdbAttachCommand.parsePid("${CudaGdbAttachCommand.MAX_PID + 1}"))
    }

    @Test
    fun `dialog validation explains each rejected shape and accepts a valid pid`() {
        assertEquals("Enter the PID of a running process", CudaGdbAttachCommand.validationError(""))
        assertEquals("PID must contain digits only", CudaGdbAttachCommand.validationError("12a"))
        assertEquals("PID must contain digits only", CudaGdbAttachCommand.validationError("-5"))
        assertEquals("PID must be greater than 0", CudaGdbAttachCommand.validationError("0"))
        assertEquals(
            "PID is out of range (maximum ${CudaGdbAttachCommand.MAX_PID})",
            CudaGdbAttachCommand.validationError("999999999999999999999999")
        )
        assertNull(CudaGdbAttachCommand.validationError(" 4242 "))
    }
}
