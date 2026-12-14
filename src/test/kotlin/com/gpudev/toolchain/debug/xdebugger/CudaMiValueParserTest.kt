/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaMiValueParserTest {

    @Test
    fun `parses repeated frame keys inside a list`() {
        val fields = CudaMiValueParser.parseFields(
            "stack=[frame={level=\"0\",func=\"main\",file=\"a.cu\"}," +
                "frame={level=\"1\",func=\"run\",line=\"9\"}]"
        )

        val frames = fields.tuples("stack")

        assertEquals(2, frames.size)
        assertEquals("0", frames[0].text("level"))
        assertEquals("main", frames[0].text("func"))
        assertEquals("run", frames[1].text("func"))
        assertEquals("9", frames[1].text("line"))
    }

    @Test
    fun `parses a list of bare tuples`() {
        val fields = CudaMiValueParser.parseFields(
            "variables=[{name=\"x\",type=\"int\",value=\"3\"},{name=\"p\",type=\"float *\"}]"
        )

        val variables = fields.tuples("variables")

        assertEquals(2, variables.size)
        assertEquals("x", variables[0].text("name"))
        assertNull(variables[1].text("value"))
    }

    @Test
    fun `decodes C string escapes in values`() {
        val fields = CudaMiValueParser.parseFields("value=\"say \\\"hi\\\"\\n\"")
        assertEquals("say \"hi\"\n", fields.text("value"))
    }

    @Test
    fun `parses a nested child wrapper`() {
        val fields = CudaMiValueParser.parseFields(
            "children=[child={name=\"var1.x\",exp=\"x\",value=\"1\"}," +
                "child={name=\"var1.y\",exp=\"y\",value=\"2\"}]"
        )

        val children = fields.tuples("children")

        assertEquals(listOf("var1.x", "var1.y"), children.map { it.text("name") })
        assertEquals("2", children[1].text("value"))
    }

    @Test
    fun `malformed fields keep the valid prefix`() {
        val fields = CudaMiValueParser.parseFields("name=\"var1\",numchild=\"2\",broken=")

        assertEquals("var1", fields.text("name"))
        assertEquals("2", fields.text("numchild"))
    }

    @Test
    fun `parses a standalone value and rejects empty input`() {
        val value = CudaMiValueParser.parseValue("{name=\"var1\"}")

        assertTrue(value is CudaMiValue.Tuple)
        assertEquals("var1", (value as CudaMiValue.Tuple).text("name"))
        assertNull(CudaMiValueParser.parseValue(""))
    }

    @Test
    fun `malformed tuple key without equals keeps parsed prefix`() {
        val value = CudaMiValueParser.parseValue("{name=\"ok\",broken other=\"x\"}") as CudaMiValue.Tuple

        assertEquals(1, value.fields.size)
        assertEquals("ok", value.text("name"))
        assertNull(value.text("other"))
    }

    @Test
    fun `malformed top-level key without equals does not consume following field`() {
        val fields = CudaMiValueParser.parseFields("name=\"ok\",broken other=\"x\"")

        assertEquals(1, fields.fields.size)
        assertEquals("ok", fields.text("name"))
        assertNull(fields.text("other"))
    }
}
