/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.hostkit.debug.SshStdioChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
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

    @Test
    fun `dap stdio connection rejects an empty connection list`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            SshStdioChannel.stdioConnection(emptyList(), "python3 adapter.py")
        }

        assertTrue(
            error.message!!.contains("must not be empty"),
            "the failure should say the connection arguments are empty, was: ${error.message}"
        )
    }

    @Test
    fun `dap stdio connection puts the no pty flag after the executable and before its options`() {
        val command = SshStdioChannel.stdioConnection(connection, "python3 adapter.py")

        val flagIndex = command.indexOf(SshStdioChannel.NO_TTY)
        assertEquals(1, flagIndex, "-T belongs right after the executable, not at the end")
        assertEquals(connection.drop(1), command.subList(flagIndex + 1, command.lastIndex))
    }

    @Test
    fun `dap stdio connection keeps a spaced remote command as exactly one last argument`() {
        val remote = "cd '/mnt/my ws' && exec python3 'adapter script.py'"

        val command = SshStdioChannel.stdioConnection(connection, remote)

        assertEquals(connection.size + 2, command.size, "only the executable, -T and the remote command are added")
        assertEquals(remote, command.last())
        assertEquals(1, command.count { it == remote }, "the remote command must not be split on spaces")
    }

    @Test
    fun `dap stdio connection supports a custom ssh executable path`() {
        val custom = listOf("/opt/ssh/bin/ssh", "-o", "BatchMode=yes", "user@gpu.example")

        val command = SshStdioChannel.stdioConnection(custom, "python3 adapter.py")

        assertEquals("/opt/ssh/bin/ssh", command.first())
        assertEquals(listOf("/opt/ssh/bin/ssh", "-T") + custom.drop(1) + "python3 adapter.py", command)
    }
}
