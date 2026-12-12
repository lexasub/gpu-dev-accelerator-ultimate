package com.jakubjirak.gpudev.profilerui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ReportParserTest {
    @Test
    fun `parses csv with quoted comma, quoted thousands and multiline cells`() {
        val rows = NcuCsvParser.parseCsvRows(
            """
                Function Name,Metric Name,Metric Value,Metric Unit,Note
                "kernel, variant",sm__cycles_elapsed.avg,"1,234",cycle,"first line
                second line"
            """.trimIndent()
        )

        assertEquals("kernel, variant", rows[1][0])
        assertEquals("1,234", rows[1][2])
        assertEquals("first line\nsecond line", rows[1][4])
    }

    @Test
    fun `parses NCU source lines only when an exact source location row exists`() {
        val metrics = NcuSourcePageParser.parse(
            """
                Function _Z6kernelPf
                /remote/workspace/kernels/kernel.cu:42 sm__inst_executed.sum 3.5 %
                explanatory text without a line coordinate
            """.trimIndent()
        )

        assertEquals(1, metrics.size)
        assertEquals("/remote/workspace/kernels/kernel.cu", metrics.single().sourceFile)
        assertEquals(42, metrics.single().sourceLine)
        assertEquals("sm__inst_executed.sum", metrics.single().metricName)
        assertEquals("_Z6kernelPf", metrics.single().kernelName)
        assertEquals(3.5, metrics.single().value)
    }

    @Test
    fun `parses NSYS JSON Lines events into tracks and exact kernel timing`() {
        val file = Files.createTempFile("profiler-fixture-", ".jsonl").toFile()
        try {
            file.writeText(
                listOf(
                    """{"table":"StringIds","id":1,"value":"_Z6kernelPf"}""",
                    """{"table":"CUPTI_ACTIVITY_KIND_KERNEL","start":100,"end":350,"deviceId":0,""" +
                        """"streamId":4,"correlationId":9,"demangledName":1,"gridX":16,""" +
                        """"gridY":1,"gridZ":1,"blockX":128,"blockY":1,"blockZ":1,""" +
                        """"registersPerThread":24}""",
                    """{"table":"CUPTI_ACTIVITY_KIND_MEMCPY","start":50,"end":90,""" +
                        """"deviceId":0,"streamId":4,"bytes":8192}"""
                ).joinToString("\n")
            )
            val parsed = NsysJsonLinesParser.parse(file, "trace.nsys-rep")

            assertEquals("trace.nsys-rep", parsed.model.reportName)
            assertEquals(300L, parsed.model.durationNs)
            assertEquals(2, parsed.model.events.size)
            val kernel = parsed.model.events.last()
            assertEquals("_Z6kernelPf", kernel.name)
            assertEquals(250L, kernel.durationNs)
            assertEquals("GPU 0 · stream 4", kernel.lane)
            assertEquals("16×1×1", kernel.details["grid"])
            assertTrue(parsed.diagnostics.isEmpty())
        } finally {
            file.delete()
        }
    }
}
