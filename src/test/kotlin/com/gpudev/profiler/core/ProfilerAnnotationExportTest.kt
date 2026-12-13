package com.gpudev.profiler.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerAnnotationExportTest {
    private val defaultRow =
        ProfilerAnnotationRow("kernel", "metric", 12.5, "cycle", 3, emptyList(), emptyList())

    @Test
    fun `csv starts with stable header and keeps row order`() {
        val csv = ProfilerAnnotationExport.toCsv(
            listOf(defaultRow.copy(metric = "first", sassLines = listOf(10, 11)), defaultRow.copy(metric = "second"))
        )

        assertEquals(
            listOf(
                "Kernel,Metric,Value,Unit,Source line,SASS lines,PTX lines",
                "kernel,first,12.5,cycle,3,10 11,",
                "kernel,second,12.5,cycle,3,,"
            ),
            csv.trimEnd('\n').lines()
        )
        assertTrue(csv.endsWith("\n"))
    }

    @Test
    fun `csv quotes commas quotes and newlines`() {
        val csv = ProfilerAnnotationExport.toCsv(
            listOf(defaultRow.copy(kernel = "a,1", metric = "say \"hi\"", unit = "line1\nline2", value = 0.0))
        )

        assertTrue(csv.contains("\"a,1\",\"say \"\"hi\"\"\",0.0,\"line1\nline2\",3,,\n"), csv)
    }

    @Test
    fun `markdown escapes pipes and newlines and uses the same column order`() {
        val markdown = ProfilerAnnotationExport.toMarkdown(
            listOf(defaultRow.copy(kernel = "k|pipe", unit = "u\nv", ptxLines = listOf(7), value = 1.0))
        )
        val lines = markdown.trimEnd('\n').lines()

        assertEquals(
            "| Kernel | Metric | Value | Unit | Source line | SASS lines | PTX lines |",
            lines[0]
        )
        assertEquals("| --- | --- | --- | --- | --- | --- | --- |", lines[1])
        assertEquals("| k\\|pipe | metric | 1.0 | u<br>v | 3 |  | 7 |", lines[2])
    }

    @Test
    fun `maps mapped metrics into rows including empty line lists and null fields`() {
        val mapped = MappedProfilerMetric(
            ProfilerMetric(null, "sm__cycles.avg", 4.0, "cycle"),
            sourceLine = null,
            sassOutputLines = emptyList(),
            ptxOutputLines = listOf(21)
        )

        assertEquals(
            listOf(ProfilerAnnotationRow(null, "sm__cycles.avg", 4.0, "cycle", null, emptyList(), listOf(21))),
            ProfilerAnnotationExport.rows(listOf(mapped))
        )
    }

    @Test
    fun `empty annotation lists still emit headers`() {
        assertEquals(
            "Kernel,Metric,Value,Unit,Source line,SASS lines,PTX lines\n",
            ProfilerAnnotationExport.toCsv(emptyList())
        )
        assertEquals(
            "| Kernel | Metric | Value | Unit | Source line | SASS lines | PTX lines |\n" +
                "| --- | --- | --- | --- | --- | --- | --- |\n",
            ProfilerAnnotationExport.toMarkdown(emptyList())
        )
    }

    @Test
    fun `csv field without special characters is not quoted`() {
        val csv = ProfilerAnnotationExport.toCsv(listOf(defaultRow.copy(kernel = "plain_kernel", unit = "")))

        assertTrue(csv.contains("plain_kernel,metric,12.5,,3,,\n"), csv)
    }

    @Test
    fun `csv neutralizes spreadsheet formula prefixes`() {
        val csv = ProfilerAnnotationExport.toCsv(
            listOf(defaultRow.copy(kernel = "=HYPERLINK(\"https://example.com\")", metric = "+cmd"))
        )

        assertTrue(csv.contains("'=HYPERLINK"), csv)
        assertTrue(csv.contains(",'+cmd,"), csv)
    }
}
