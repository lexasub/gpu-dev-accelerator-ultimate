/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaStackTreeTest {

    private val frames = listOf(
        CudaStackFrame(level = 0, function = "vectorAdd", file = "vectorAdd.cu", line = 42, address = "0x4011"),
        CudaStackFrame(level = 1, function = "main", file = "main.cu", line = 7, address = "0x4010")
    )

    private val variables = listOf(
        CudaVariable(name = "sum", value = "1.5", type = "float"),
        CudaVariable(
            name = "buf",
            type = "float *",
            varObj = "var1",
            expandable = true,
            children = listOf(
                CudaVariable(name = "[0]", value = "1.0", type = "float", varObj = "var1[0]")
            )
        )
    )

    @Test
    fun `builds frames and the variables of the selected frame`() {
        val roots = CudaFocusTreeBuilder.build(
            CudaFocusSnapshot(frames = frames, selectedFrame = 0, variables = variables)
        )

        val stack = roots.single()
        assertEquals(CudaFocusNodeKind.STACK, stack.kind)
        assertTrue(stack.expanded)

        val frameNodes = stack.children
        assertEquals(listOf("#0 vectorAdd", "#1 main"), frameNodes.map { it.label })
        assertEquals(listOf(0, 1), frameNodes.map { it.frameLevel })
        assertTrue(frameNodes[0].expanded)
        assertFalse(frameNodes[1].expanded)
        assertTrue(frameNodes[0].detail.contains("vectorAdd.cu:42"))

        val variableNodes = frameNodes[0].children
        assertEquals(listOf("sum = 1.5", "buf = float *"), variableNodes.map { it.label })
        assertFalse(variableNodes[0].expandable)
        assertTrue(variableNodes[1].expandable)
        assertTrue(variableNodes[1].expanded)
        assertEquals(CudaVariableRef(0, "buf", "var1"), variableNodes[1].variable)
        assertEquals(listOf("[0] = 1.0"), variableNodes[1].children.map { it.label })
        assertTrue(frameNodes[1].children.isEmpty())
    }

    @Test
    fun `no frames produce no stack node`() {
        val roots = CudaFocusTreeBuilder.build(CudaFocusSnapshot(variables = variables))

        assertTrue(roots.isEmpty())
    }
}
