/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.hostkit.debug.SshStdioChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshStdioChannelTest {

    private val connection = listOf(
        "ssh", "-o", "BatchMode=yes", "-p", "22", "user@gpu.example"
    )

    @Test
    fun `dap stdio connection disables the remote pty`() {
        val command = SshStdioChannel.stdioConnection(connection, "cd /mnt/ws && exec python3 adapter.py")

        assertEquals("ssh", command.first())
        assertEquals("-T", command[1])
        assertFalse(command.contains("-tt"), "a pty would echo the client's DAP JSON back")
        assertEquals(connection.drop(1), command.subList(2, command.size - 1))
        assertEquals("cd /mnt/ws && exec python3 adapter.py", command.last())
    }

    @Test
    fun `dap stdio connection keeps the destination before the remote command`() {
        val command = SshStdioChannel.stdioConnection(connection, "python3 adapter.py")

        assertTrue(command.indexOf("user@gpu.example") < command.lastIndex)
        assertEquals("python3 adapter.py", command.last())
    }
}
