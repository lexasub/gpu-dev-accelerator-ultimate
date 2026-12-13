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

class CudaStackModelTest {

    @Test
    fun `frame construction uses empty defaults for the optional fields`() {
        val frame = CudaStackFrame(level = 2, function = "vectorAdd")

        assertEquals(2, frame.level)
        assertEquals("vectorAdd", frame.function)
        assertEquals("", frame.file)
        assertEquals("", frame.fullName)
        assertNull(frame.line)
        assertEquals("", frame.address)
    }

    @Test
    fun `frame construction keeps every explicit field`() {
        val frame = CudaStackFrame(
            level = 0,
            function = "main",
            file = "main.cu",
            fullName = "/src/project/main.cu",
            line = 17,
            address = "0x4011"
        )

        assertEquals(0, frame.level)
        assertEquals("main", frame.function)
        assertEquals("main.cu", frame.file)
        assertEquals("/src/project/main.cu", frame.fullName)
        assertEquals(17, frame.line)
        assertEquals("0x4011", frame.address)
    }

    @Test
    fun `location appends the line to the short file name`() {
        val frame = CudaStackFrame(
            level = 0,
            function = "vectorAdd",
            file = "vectorAdd.cu",
            fullName = "/src/vectorAdd.cu",
            line = 42
        )

        assertEquals("vectorAdd.cu:42", frame.location)
    }

    @Test
    fun `location omits the line when it is unknown`() {
        val frame = CudaStackFrame(level = 1, function = "main", file = "main.cu")

        assertEquals("main.cu", frame.location)
    }

    @Test
    fun `location falls back to the full name when the short name is blank`() {
        val frame = CudaStackFrame(
            level = 3,
            function = "kernel",
            file = "   ",
            fullName = "/src/kernel.cu",
            line = 9
        )

        assertEquals("/src/kernel.cu:9", frame.location)
    }

    @Test
    fun `location is blank when no file information is available`() {
        val frame = CudaStackFrame(level = 0, function = "vectorAdd", line = 7)

        assertEquals("", frame.location)
    }

    @Test
    fun `location keeps a zero line number`() {
        val frame = CudaStackFrame(level = 0, function = "vectorAdd", file = "vectorAdd.cu", line = 0)

        assertEquals("vectorAdd.cu:0", frame.location)
    }

    @Test
    fun `variable construction uses empty defaults and is not expandable`() {
        val variable = CudaVariable(name = "sum")

        assertEquals("sum", variable.name)
        assertEquals("", variable.value)
        assertEquals("", variable.type)
        assertFalse(variable.isArgument)
        assertEquals("", variable.varObj)
        assertFalse(variable.expandable)
        assertTrue(variable.children.isEmpty())
    }

    @Test
    fun `variable construction keeps flags and nested children in order`() {
        val child = CudaVariable(
            name = "[0]",
            value = "1.0",
            type = "float",
            varObj = "var1[0]",
            isArgument = true,
            expandable = true
        )
        val variable = CudaVariable(
            name = "buf",
            value = "",
            type = "float *",
            varObj = "var1",
            expandable = true,
            children = listOf(child)
        )

        assertEquals("float *", variable.type)
        assertEquals("var1", variable.varObj)
        assertTrue(variable.expandable)
        assertEquals(listOf(child), variable.children)
        assertTrue(variable.children.single().isArgument)
        assertEquals("var1[0]", variable.children.single().varObj)
    }

    @Test
    fun `display value prefers the printed MI value over the type`() {
        val variable = CudaVariable(name = "sum", value = "1.5", type = "float", expandable = true)

        assertEquals("1.5", variable.displayValue)
    }

    @Test
    fun `display value falls back to the type when the value is blank`() {
        val variable = CudaVariable(name = "sum", value = "  ", type = "float", expandable = true)

        assertEquals("float", variable.displayValue)
    }

    @Test
    fun `display value shows a placeholder for an expandable value with no type`() {
        val variable = CudaVariable(name = "buf", type = "", expandable = true)

        assertEquals("{...}", variable.displayValue)
    }

    @Test
    fun `display value marks a missing value as unavailable`() {
        val variable = CudaVariable(name = "missing", value = "", type = "", expandable = false)

        assertEquals("<unavailable>", variable.displayValue)
    }

    @Test
    fun `access specifier rows are recognised only without a type`() {
        assertTrue(CudaVariable(name = "public", type = "").isAccessSpecifier)
        assertTrue(CudaVariable(name = "private", type = " ").isAccessSpecifier)
        assertTrue(CudaVariable(name = "protected", type = "").isAccessSpecifier)
        assertFalse(CudaVariable(name = "public", type = "int").isAccessSpecifier)
        assertFalse(CudaVariable(name = "Public", type = "").isAccessSpecifier)
        assertFalse(CudaVariable(name = "sum", type = "float").isAccessSpecifier)
    }

    @Test
    fun `var object construction keeps the discovered value and child count`() {
        val varObject = CudaVarObject(name = "var1", value = "{...}", type = "struct cell", numChildren = 3)

        assertEquals("var1", varObject.name)
        assertEquals("{...}", varObject.value)
        assertEquals("struct cell", varObject.type)
        assertEquals(3, varObject.numChildren)
        assertEquals(0, CudaVarObject(name = "var2").numChildren)
        assertEquals("", CudaVarObject(name = "var2").value)
        assertEquals("", CudaVarObject(name = "var2").type)
    }

    @Test
    fun `var children construction defaults to no further pages`() {
        val child = CudaVariable(name = "x", value = "1", type = "int")
        val defaulted = CudaVarChildren(children = listOf(child))
        val paged = CudaVarChildren(children = listOf(child), hasMore = true)

        assertEquals(listOf(child), defaulted.children)
        assertFalse(defaulted.hasMore)
        assertTrue(paged.hasMore)
    }

    @Test
    fun `variable reference construction defaults to an empty MI handle`() {
        val reference = CudaVariableRef(level = 4, expression = "buf[2]")

        assertEquals(4, reference.level)
        assertEquals("buf[2]", reference.expression)
        assertEquals("", reference.varObj)
        assertEquals("var7", CudaVariableRef(level = 4, expression = "buf[2]", varObj = "var7").varObj)
        assertEquals(reference, CudaVariableRef(4, "buf[2]"))
    }
}
