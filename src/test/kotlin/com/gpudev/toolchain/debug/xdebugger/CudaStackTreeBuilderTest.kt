/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaStackTreeBuilderTest {

    private fun frame(level: Int, function: String, file: String = "", line: Int? = null, address: String = "") =
        CudaStackFrame(level = level, function = function, file = file, line = line, address = address)

    private fun build(snapshot: CudaFocusSnapshot): CudaFocusNode =
        requireNotNull(CudaStackTreeBuilder.build(snapshot)) { "expected a stack node" }

    @Test
    fun `empty snapshot produces no stack node`() {
        assertNull(CudaStackTreeBuilder.build(CudaFocusSnapshot()))
    }

    @Test
    fun `sibling frames are flat children of one stack node in snapshot order`() {
        val snapshot = CudaFocusSnapshot(
            frames = listOf(
                frame(0, "vectorAdd"),
                frame(1, "launchKernel"),
                frame(2, "main")
            )
        )

        val stack = build(snapshot)

        assertEquals(CudaFocusNodeKind.STACK, stack.kind)
        assertEquals(listOf("#0 vectorAdd", "#1 launchKernel", "#2 main"), stack.children.map { it.label })
        assertEquals(listOf(0, 1, 2), stack.children.map { it.frameLevel })
        assertTrue(stack.children.all { it.children.isEmpty() })
        assertTrue(stack.children.none { it.expanded })
    }

    @Test
    fun `only the selected frame carries the variables of the snapshot`() {
        val variables = listOf(CudaVariable(name = "sum", value = "1.5", type = "float"))
        val snapshot = CudaFocusSnapshot(
            frames = listOf(frame(0, "vectorAdd"), frame(1, "main")),
            selectedFrame = 1,
            variables = variables
        )

        val frames = build(snapshot).children

        assertFalse(frames[0].expanded)
        assertTrue(frames[0].children.isEmpty())
        assertTrue(frames[1].expanded)
        assertEquals(listOf(1), frames[1].children.map { it.frameLevel })
        assertEquals(listOf("sum = 1.5"), frames[1].children.map { it.label })
    }

    @Test
    fun `nested variable children stay nested and keep the frame level`() {
        val variables = listOf(
            CudaVariable(
                name = "buf",
                type = "float *",
                varObj = "var1",
                expandable = true,
                children = listOf(
                    CudaVariable(
                        name = "[0]",
                        type = "struct cell",
                        varObj = "var1[0]",
                        expandable = true,
                        children = listOf(
                            CudaVariable(name = "value", value = "2.0", type = "float", varObj = "var1[0].value")
                        )
                    )
                )
            )
        )
        val snapshot = CudaFocusSnapshot(
            frames = listOf(frame(3, "kernel")),
            selectedFrame = 3,
            variables = variables
        )

        val buf = build(snapshot).children.single().children.single()
        val cell = buf.children.single()
        val value = cell.children.single()

        assertEquals("buf = float *", buf.label)
        assertEquals("[0] = struct cell", cell.label)
        assertEquals("value = 2.0", value.label)
        assertEquals(listOf(3, 3, 3), listOf(buf.frameLevel, cell.frameLevel, value.frameLevel))
        assertEquals(CudaVariableRef(3, "value", "var1[0].value"), value.variable)
        assertTrue(buf.expanded && cell.expanded)
        assertFalse(value.expanded)
    }

    @Test
    fun `stack and frame labels report the frame count and source location`() {
        val snapshot = CudaFocusSnapshot(
            frames = listOf(
                frame(0, "vectorAdd", file = "vectorAdd.cu", line = 42, address = "0x4011"),
                frame(1, "main")
            )
        )

        val stack = build(snapshot)
        val (first, second) = stack.children

        assertEquals("Stack", stack.label)
        assertEquals("2 frame(s)", stack.detail)
        assertTrue(stack.expanded)
        assertEquals("#0 vectorAdd", first.label)
        assertEquals("vectorAdd.cu:42 · 0x4011", first.detail)
        assertEquals("#1 main", second.label)
        assertEquals("", second.detail)
    }

    @Test
    fun `variable labels fall back to type then placeholders and expose the MI handle`() {
        val variables = listOf(
            CudaVariable(name = "sum", value = "1.5", type = "float"),
            CudaVariable(name = "empty", value = "", type = "int"),
            CudaVariable(name = "ptr", value = "", type = "", varObj = "var2", expandable = true),
            CudaVariable(name = "missing", value = "", type = "")
        )
        val snapshot = CudaFocusSnapshot(
            frames = listOf(frame(0, "vectorAdd")),
            selectedFrame = 0,
            variables = variables
        )

        val nodes = build(snapshot).children.single().children

        assertEquals(
            listOf("sum = 1.5", "empty = int", "ptr = {...}", "missing = <unavailable>"),
            nodes.map { it.label }
        )
        assertEquals(listOf("float", "int", "", ""), nodes.map { it.detail })
        assertEquals(CudaFocusNodeKind.VARIABLE, nodes[0].kind)
        assertEquals(CudaVariableRef(0, "ptr", "var2"), nodes[2].variable)
        assertTrue(nodes[2].expandable)
        assertFalse(nodes[2].expanded)
        assertFalse(nodes[3].expandable)
    }

    @Test
    fun `registers are shown as a top stack node with register rows`() {
        val snapshot = CudaFocusSnapshot(
            frames = listOf(frame(0, "kernel")),
            selectedFrame = 0,
            registers = listOf(CudaRegister("R0", "0x0", "0"), CudaRegister("pc", "0x10", "<f>"))
        )

        val stack = build(snapshot)
        val registers = stack.children.first()
        val frame = stack.children.last()

        assertEquals(CudaFocusNodeKind.REGISTER, registers.kind)
        assertEquals("Registers", registers.label)
        assertEquals("2", registers.detail)
        assertEquals(listOf("R0 = 0x0 0", "pc = 0x10 <f>"), registers.children.map { it.label })
        assertEquals("#0 kernel", frame.label)
    }
}
