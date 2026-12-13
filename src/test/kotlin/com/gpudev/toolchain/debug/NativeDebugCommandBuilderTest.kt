/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.hostkit.debug.NativeDebugCommandBuilder
import com.gpudev.hostkit.debug.NativeDebuggerKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativeDebugCommandBuilderTest {

    @Test
    fun `gdb uses --args before executable and program args`() {
        assertEquals(
            listOf("gdb", "--args", "/tmp/vkapp", "--width", "800"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.GDB,
                "gdb",
                "",
                "/tmp/vkapp",
                "--width 800"
            )
        )
    }

    @Test
    fun `lldb uses -- separator before executable and program args`() {
        assertEquals(
            listOf("lldb", "--", "/tmp/vkapp", "--width", "800"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.LLDB,
                "lldb",
                "",
                "/tmp/vkapp",
                "--width 800"
            )
        )
    }

    @Test
    fun `extra debugger args are preserved before separator`() {
        assertEquals(
            listOf("gdb", "-q", "-nx", "--args", "/tmp/vkapp"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.GDB,
                "gdb",
                "-q -nx",
                "/tmp/vkapp",
                ""
            )
        )
    }

    @Test
    fun `quoted program arguments remain single tokens`() {
        assertEquals(
            listOf("lldb", "--", "/tmp/vkapp", "hello world", "two words"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.LLDB,
                "lldb",
                "",
                "/tmp/vkapp",
                "\"hello world\" \"two words\""
            )
        )
    }

    @Test
    fun `tokenized program arguments are passed through`() {
        assertEquals(
            listOf("gdb", "--args", "/tmp/vkapp", "a b", "c"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.GDB,
                "gdb",
                "",
                "/tmp/vkapp",
                listOf("a b", "c")
            )
        )
    }
}
