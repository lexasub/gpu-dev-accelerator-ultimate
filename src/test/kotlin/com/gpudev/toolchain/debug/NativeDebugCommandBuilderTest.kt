/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.hostkit.debug.NativeDebugCommandBuilder
import com.gpudev.hostkit.debug.NativeDebuggerKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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

    @Test
    fun `empty program argument string adds no trailing tokens`() {
        assertEquals(
            listOf("gdb", "--args", "/tmp/vkapp"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.GDB,
                "gdb",
                "",
                "/tmp/vkapp",
                ""
            )
        )
        assertEquals(
            listOf("lldb", "--", "/tmp/vkapp"),
            NativeDebugCommandBuilder.build(
                NativeDebuggerKind.LLDB,
                "lldb",
                "",
                "/tmp/vkapp",
                "   "
            )
        )
    }

    @Test
    fun `quoted argument with spaces survives next to unquoted ones`() {
        val command = NativeDebugCommandBuilder.build(
            NativeDebuggerKind.LLDB,
            "lldb",
            "",
            "/tmp/vkapp",
            "--scene \"my scene.gltf\" --verbose"
        )

        assertEquals(
            listOf("lldb", "--", "/tmp/vkapp", "--scene", "my scene.gltf", "--verbose"),
            command
        )
        assertEquals(6, command.size)
    }

    @Test
    fun `lldb and gdb shapes differ only in the separator`() {
        val gdb = NativeDebugCommandBuilder.build(
            NativeDebuggerKind.GDB,
            "gdb",
            "-q",
            "/tmp/vkapp",
            "--width 800"
        )
        val lldb = NativeDebugCommandBuilder.build(
            NativeDebuggerKind.LLDB,
            "lldb",
            "-q",
            "/tmp/vkapp",
            "--width 800"
        )

        assertNotEquals(gdb, lldb)
        assertEquals("--args", gdb[2])
        assertEquals("--", lldb[2])
        assertEquals(gdb.drop(3), lldb.drop(3))
    }

    @Test
    fun `working directory is not injected into argv`() {
        val command = NativeDebugCommandBuilder.build(
            NativeDebuggerKind.GDB,
            "/usr/bin/gdb",
            "",
            "/repo/build/vulkan_app",
            "--config /repo/build/config.json"
        )

        assertEquals(
            listOf("/usr/bin/gdb", "--args", "/repo/build/vulkan_app", "--config", "/repo/build/config.json"),
            command
        )
        assertFalse(command.contains("/repo/build"), "working directory must not become an argv token")
        assertFalse(command.contains("cd"), "builder must not wrap the launch in a shell")
    }
}
