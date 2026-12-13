/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ExportTextTest {

    @Test
    fun `csv leaves a plain field untouched and appends no newline`() {
        val field = ExportText.csvField("gpu__time_duration.sum")

        assertEquals("gpu__time_duration.sum", field)
        assertFalse(field.endsWith("\n") || field.endsWith("\r"))
    }

    @Test
    fun `csv quotes commas quotes and line breaks per RFC 4180`() {
        assertEquals("\"kernel,grid\"", ExportText.csvField("kernel,grid"))
        assertEquals("\"say \"\"hi\"\"\"", ExportText.csvField("say \"hi\""))
        assertEquals("\"two\nlines\"", ExportText.csvField("two\nlines"))
        assertEquals("\"two\r\nlines\"", ExportText.csvField("two\r\nlines"))
    }

    @Test
    fun `csv prefixes spreadsheet formula triggers with an apostrophe`() {
        assertEquals("'=SUM(A1)", ExportText.csvField("=SUM(A1)"))
        assertEquals("'+1", ExportText.csvField("+1"))
        assertEquals("'-1", ExportText.csvField("-1"))
        assertEquals("'@cmd", ExportText.csvField("@cmd"))
        assertEquals("'\tindented", ExportText.csvField("\tindented"))
        // The injected quote is part of the field, so quoting is decided after the prefix.
        assertEquals("\"'=a,b\"", ExportText.csvField("=a,b"))
    }

    @Test
    fun `csv keeps an empty field empty`() {
        assertEquals("", ExportText.csvField(""))
    }

    @Test
    fun `markdown escapes pipes and backslashes without adding a newline`() {
        assertEquals("a\\|b", ExportText.markdownField("a|b"))
        assertEquals("x\\\\y", ExportText.markdownField("x\\y"))
        // Backslash is escaped first, so an already escaped pipe gains a real backslash.
        assertEquals("a\\\\\\|b", ExportText.markdownField("a\\|b"))
        assertEquals("plain, \"quoted\"", ExportText.markdownField("plain, \"quoted\""))
        assertFalse(ExportText.markdownField("plain").endsWith("\n"))
    }

    @Test
    fun `markdown folds every line break form into br`() {
        assertEquals("a<br>b", ExportText.markdownField("a\nb"))
        assertEquals("a<br>b", ExportText.markdownField("a\r\nb"))
        assertEquals("a<br>b", ExportText.markdownField("a\rb"))
        assertEquals("a<br><br>b", ExportText.markdownField("a\n\nb"))
        assertEquals("", ExportText.markdownField(""))
    }
}
