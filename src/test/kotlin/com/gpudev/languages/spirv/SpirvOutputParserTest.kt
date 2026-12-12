/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SpirvOutputParserTest {

    @Test
    fun `parses glslc file line column diagnostics`() {
        val output = """
            /home/dev/shaders/tri.frag:12:5: error: 'uv' : undeclared identifier
            /home/dev/shaders/tri.frag:20:9: warning: variable 'n' is uninitialized
            glslc: error: Preprocessing failed
        """.trimIndent()

        val diagnostics = SpirvOutputParser.parse(output)

        assertEquals(2, diagnostics.size)
        assertEquals("/home/dev/shaders/tri.frag", diagnostics[0].file)
        assertEquals(12, diagnostics[0].line)
        assertEquals(5, diagnostics[0].column)
        assertEquals(SpirvDiagnostic.Severity.ERROR, diagnostics[0].severity)
        assertEquals("'uv' : undeclared identifier", diagnostics[0].message)
        assertEquals(SpirvDiagnostic.Severity.WARNING, diagnostics[1].severity)
        assertEquals(1, SpirvOutputParser.errorCount(output))
        assertEquals(1, SpirvOutputParser.warningCount(output))
    }

    @Test
    fun `parses glslang severity-prefixed positions`() {
        val output = """
            /home/dev/shaders/tri.frag
            ERROR: /home/dev/shaders/tri.frag:12: 'uv' : undeclared identifier
            WARNING: /home/dev/shaders/tri.frag:20: 'n' : uninitialized
            ERROR: 1 compilation errors.  No code generated.
        """.trimIndent()

        val diagnostics = SpirvOutputParser.parse(output)

        assertEquals(2, diagnostics.size)
        assertEquals("/home/dev/shaders/tri.frag", diagnostics[0].file)
        assertEquals(12, diagnostics[0].line)
        assertEquals("'uv' : undeclared identifier", diagnostics[0].message)
        assertEquals(SpirvDiagnostic.Severity.ERROR, diagnostics[0].severity)
        assertEquals(SpirvDiagnostic.Severity.WARNING, diagnostics[1].severity)
    }

    @Test
    fun `parses spirv-val diagnostics without a path`() {
        val output = """
            error: line 42: OpEntryPoint Entry Point <id> '7[%main]'s call graph contains function
            warning: line 7: something optional
        """.trimIndent()

        val diagnostics = SpirvOutputParser.parse(output)

        assertEquals(2, diagnostics.size)
        assertEquals(42, diagnostics[0].line)
        assertEquals(SpirvDiagnostic.Severity.ERROR, diagnostics[0].severity)
        assertTrue(diagnostics[0].display().startsWith("error: line 42:"))
    }

    @Test
    fun `display keeps the clickable file-line shape and errors sort first`() {
        val output = """
            /s/tri.frag:20: warning: late warning
            /s/tri.frag:12:3: error: first error
        """.trimIndent()

        val shown = SpirvOutputParser.firstDiagnostics(output, limit = 1)

        assertEquals(listOf("/s/tri.frag:12:3: error: first error"), shown)
        assertTrue(SpirvOutputParser.parse(output)[0].display().startsWith("/s/tri.frag:20: "))
    }

    @Test
    fun `unrelated tool noise is ignored`() {
        val output = """
            shaderc v2026.4
            spirv-tools v2026.4
            glslang 15.3.0
        """.trimIndent()

        assertTrue(SpirvOutputParser.parse(output).isEmpty())
        assertEquals(0, SpirvOutputParser.errorCount(output))
    }
}
