/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class TextExportFilesTest {

    @Test
    fun `the md extension is markdown`() {
        assertTrue(TextExportFiles.isMarkdown(Path.of("report.md")))
    }

    @Test
    fun `the long markdown extension is markdown`() {
        assertTrue(TextExportFiles.isMarkdown(Path.of("report.markdown")))
    }

    @Test
    fun `extension matching ignores case`() {
        assertTrue(TextExportFiles.isMarkdown(Path.of("REPORT.MD")))
        assertTrue(TextExportFiles.isMarkdown(Path.of("Report.MarkDown")))
    }

    @Test
    fun `the csv extension is not markdown`() {
        assertFalse(TextExportFiles.isMarkdown(Path.of("events.csv")))
    }

    @Test
    fun `a name without an extension is not markdown`() {
        assertFalse(TextExportFiles.isMarkdown(Path.of("report")))
        assertFalse(TextExportFiles.isMarkdown(Path.of("report.")))
    }

    @Test
    fun `only the last dot decides the extension`() {
        assertFalse(TextExportFiles.isMarkdown(Path.of("report.md.csv")))
        assertTrue(TextExportFiles.isMarkdown(Path.of("report.csv.md")))
    }

    @Test
    fun `an outcome keeps the titles it was built with`() {
        val outcome = TextExportFiles.Outcome(
            successTitle = "Export saved",
            successDetail = "Written to disk",
            failureTitle = "Export failed"
        )

        assertEquals("Export saved", outcome.successTitle)
        assertEquals("Written to disk", outcome.successDetail)
        assertEquals("Export failed", outcome.failureTitle)
        assertEquals(outcome, outcome.copy())
        assertNotEquals(outcome, outcome.copy(failureTitle = "Something else"))
    }
}
