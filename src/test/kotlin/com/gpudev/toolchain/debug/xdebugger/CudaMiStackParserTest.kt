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

class CudaMiStackParserTest {

    @Test
    fun `parses frames with file, line and pc`() {
        val frames = CudaMiStackParser.parseFrames(
            "stack=[frame={level=\"0\",addr=\"0x00000000004011\",func=\"vectorAdd(float*, float*)\"," +
                "file=\"vectorAdd.cu\",fullname=\"/src/vectorAdd.cu\",line=\"42\"}," +
                "frame={level=\"1\",addr=\"0x00000000004010\",func=\"main\"}]"
        )

        assertEquals(2, frames.size)
        assertEquals(0, frames[0].level)
        assertEquals("vectorAdd(float*, float*)", frames[0].function)
        assertEquals("vectorAdd.cu", frames[0].file)
        assertEquals("/src/vectorAdd.cu", frames[0].fullName)
        assertEquals(42, frames[0].line)
        assertEquals("vectorAdd.cu:42", frames[0].location)
        assertEquals("0x00000000004010", frames[1].address)
        assertEquals("", frames[1].location)
    }

    @Test
    fun `parses arguments and locals`() {
        val variables = CudaMiStackParser.parseVariables(
            "variables=[{name=\"blockIdx\",arg=\"1\",type=\"uint3\",value=\"{x = 0, y = 0, z = 0}\"}," +
                "{name=\"sum\",type=\"float\",value=\"1.5\"},{name=\"buf\",type=\"float *\",value=\"0x0\"}]"
        )

        assertEquals(3, variables.size)
        assertTrue(variables[0].isArgument)
        assertFalse(variables[1].isArgument)
        assertEquals("1.5", variables[1].value)
        assertTrue(variables[2].expandable)
    }

    @Test
    fun `parses var create and children results`() {
        val created = CudaMiStackParser.parseVarCreate(
            "name=\"var1\",numchild=\"2\",value=\"{x = 1, y = 2}\",type=\"struct Point\""
        )
        val children = CudaMiStackParser.parseVarChildren(
            "numchild=\"2\",children=[child={name=\"var1.x\",exp=\"x\",numchild=\"0\",type=\"int\",value=\"1\"}," +
                "child={name=\"var1.y\",exp=\"y\",numchild=\"0\",type=\"int\",value=\"2\"}],has_more=\"0\""
        )

        assertEquals("var1", created?.name)
        assertEquals(2, created?.numChildren)
        assertEquals("struct Point", created?.type)
        assertEquals(2, children?.children?.size)
        assertEquals("x", children?.children?.first()?.name)
        assertEquals("var1.y", children?.children?.last()?.varObj)
        assertEquals("2", children?.children?.last()?.value)
        assertFalse(children?.hasMore ?: true)
    }

    @Test
    fun `expansion hints follow pointer, aggregate and array types`() {
        assertTrue(CudaMiStackParser.canExpand(1, "int"))
        assertTrue(CudaMiStackParser.canExpand(0, "float *"))
        assertTrue(CudaMiStackParser.canExpand(0, "int &"))
        assertTrue(CudaMiStackParser.canExpand(0, "struct Point"))
        assertTrue(CudaMiStackParser.canExpand(0, "std::vector<int>"))
        assertTrue(CudaMiStackParser.canExpand(0, "uint3"))
        assertTrue(CudaMiStackParser.canExpand(0, "float[4]"))
        assertTrue(CudaMiStackParser.canExpand(0, "const Point"))
        assertTrue(CudaMiStackParser.canExpand(0, "@local const std::vector<int>"))
        assertFalse(CudaMiStackParser.canExpand(0, "int"))
        assertFalse(CudaMiStackParser.canExpand(0, "const int"))
        assertFalse(CudaMiStackParser.canExpand(0, ""))
    }

    @Test
    fun `__restrict pointers and qualified or template names are expandable`() {
        assertTrue(CudaMiStackParser.canExpand(0, "float * __restrict"))
        assertTrue(CudaMiStackParser.canExpand(0, "const float * __restrict"))
        assertTrue(CudaMiStackParser.canExpand(0, "__restrict__ float *"))
        assertTrue(CudaMiStackParser.canExpand(0, "@generic float * __restrict"))

        assertTrue(CudaMiStackParser.canExpand(0, "ns::Point"))
        assertTrue(CudaMiStackParser.canExpand(0, "my::nested::Type"))
        assertTrue(CudaMiStackParser.canExpand(0, "MyContainer<int>"))
        assertTrue(CudaMiStackParser.canExpand(0, "ns::Vec<int>"))
    }

    @Test
    fun `malformed rows are skipped`() {
        assertTrue(CudaMiStackParser.parseFrames("stack=[frame={func=\"main\"},frame={level=\"x\"}]").isEmpty())
        assertTrue(CudaMiStackParser.parseVariables("variables=[{type=\"int\"},garbage]").isEmpty())
        assertNull(CudaMiStackParser.parseVarCreate("numchild=\"2\""))
        assertEquals(0, CudaMiStackParser.parseVarChildren("garbage")?.children?.size)
    }
}
