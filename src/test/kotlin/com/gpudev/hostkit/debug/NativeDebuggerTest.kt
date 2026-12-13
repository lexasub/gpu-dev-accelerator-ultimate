/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.debug

import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Pins the resolution order of [NativeDebuggerResolver]: an explicit configured path wins, then the
 * debugger found on PATH, then the bare executable name.
 *
 * The PATH probe is the only platform dependency, so it is stubbed here: the assertions never read
 * the host's PATH nor require a real debugger installation.
 */
class NativeDebuggerTest {

    private val gdbOnPath = File("/opt/toolchain/bin/gdb")

    @BeforeEach
    fun stubMissingPathLookup() {
        mockkStatic(PathEnvironmentVariableUtil::class)
        every { PathEnvironmentVariableUtil.findInPath(any()) } returns null
    }

    @AfterEach
    fun clearPathLookup() {
        unmockkStatic(PathEnvironmentVariableUtil::class)
    }

    @Test
    fun `kinds expose gdb and lldb display and executable names`() {
        assertEquals("gdb", NativeDebuggerKind.GDB.displayName)
        assertEquals("gdb", NativeDebuggerKind.GDB.executableName)
        assertEquals("lldb", NativeDebuggerKind.LLDB.displayName)
        assertEquals("lldb", NativeDebuggerKind.LLDB.executableName)
    }

    @Test
    fun `kind names resolve case insensitively and ignore surrounding whitespace`() {
        assertEquals(NativeDebuggerKind.GDB, NativeDebuggerKind.fromName("  GdB "))
        assertEquals(NativeDebuggerKind.LLDB, NativeDebuggerKind.fromName("lldb"))
        assertNull(NativeDebuggerKind.fromName("cuda-gdb"))
        assertNull(NativeDebuggerKind.fromName(null))
    }

    @Test
    fun `an explicit configured path is trimmed and wins over the path lookup`() {
        val resolved = NativeDebuggerResolver.resolve("  /opt/custom/bin/gdb  ", NativeDebuggerKind.GDB)

        assertEquals("/opt/custom/bin/gdb", resolved)
        verify(exactly = 0) { PathEnvironmentVariableUtil.findInPath(any()) }
    }

    @Test
    fun `a blank configured path is treated as unset and probes the path`() {
        every { PathEnvironmentVariableUtil.findInPath("gdb") } returns gdbOnPath

        val resolved = NativeDebuggerResolver.resolve("   ", NativeDebuggerKind.GDB)

        assertEquals(gdbOnPath.absolutePath, resolved)
        verify(exactly = 1) { PathEnvironmentVariableUtil.findInPath("gdb") }
    }

    @Test
    fun `a debugger found on the path is preferred over the bare executable name`() {
        every { PathEnvironmentVariableUtil.findInPath("gdb") } returns gdbOnPath

        val resolved = NativeDebuggerResolver.resolve(null, NativeDebuggerKind.GDB)

        assertEquals(gdbOnPath.absolutePath, resolved)
        verify(exactly = 1) { PathEnvironmentVariableUtil.findInPath("gdb") }
    }

    @Test
    fun `the bare executable name is the fallback when the path lookup misses`() {
        assertEquals("gdb", NativeDebuggerResolver.resolve(null, NativeDebuggerKind.GDB))
        assertEquals("lldb", NativeDebuggerResolver.resolve("", NativeDebuggerKind.LLDB))
    }
}
