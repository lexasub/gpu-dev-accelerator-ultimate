package com.gpudev.accelerator.profiling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerAnnotationExportTest {
    private fun row(
        kernel: String? = "kernel",
        metric: String = "metric",
        value: Double = 12.5,
        unit: String = "cycle",
        sourceLine: Int? = 3,
        sassLines: List<Int> = emptyList(),
        ptxLines: List<Int> = emptyList()
    ) = ProfilerAnnotationRow(kernel, metric, value, unit, sourceLine, sassLines, ptxLines)

    @Test
    fun `csv starts with stable header and keeps row order`() {
        val csv = ProfilerAnnotationExport.toCsv(
            listOf(row(metric = "first", sassLines = listOf(10, 11)), row(metric = "second"))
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
            listOf(row(kernel = "a,1", metric = "say \"hi\"", unit = "line1\nline2", value = 0.0))
        )

        assertTrue(csv.contains("\"a,1\",\"say \"\"hi\"\"\",0.0,\"line1\nline2\",3,,\n"), csv)
    }

    @Test
    fun `markdown escapes pipes and newlines and uses the same column order`() {
        val markdown = ProfilerAnnotationExport.toMarkdown(
            listOf(row(kernel = "k|pipe", unit = "u\nv", ptxLines = listOf(7), value = 1.0))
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
        val csv = ProfilerAnnotationExport.toCsv(listOf(row(kernel = "plain_kernel", unit = "")))

        assertTrue(csv.contains("plain_kernel,metric,12.5,,3,,\n"), csv)
    }
}
