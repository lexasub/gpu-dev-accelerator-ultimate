package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.NcuReportPage
import com.gpudev.accelerator.profiling.NsysReportExport
import com.gpudev.accelerator.profiling.TemporaryProfilerReportFile
import com.gpudev.accelerator.tools.ToolResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ProfilerReportImportServiceTest {
    @Test
    fun `imports raw and source pages in order`() {
        val operations = FakeReportOperations(
            ncuPages = listOf(
                result(
                    "Metric Name,Metric Value,Metric Unit,Kernel Name\n" +
                        "sm__cycles_elapsed.avg,42,cycle,_Z6kernelPf"
                ),
                result("Function _Z6kernelPf\n/work/kernels.cu:42 sm__inst_executed.sum 3 %")
            )
        )

        val imported = ProfilerReportImportService.importNcu("run.ncu-rep", "/local/kernels.cu", operations)

        assertEquals(
            listOf(NcuReportPage.RAW to null, NcuReportPage.SASS_SOURCE to "/local/kernels.cu"),
            operations.requestedPages
        )
        assertEquals("run.ncu-rep", imported.model.reportName)
        assertEquals("sm__cycles_elapsed.avg", imported.model.metrics.single().name)
        assertEquals(42.0, imported.model.metrics.single().value)
        assertEquals("/work/kernels.cu", imported.sourceMappedMetrics.single().sourceFile)
        assertEquals(42, imported.sourceMappedMetrics.single().sourceLine)
        assertTrue(imported.diagnostics.isEmpty())
    }

    @Test
    fun `raw page failure returns diagnostic without requesting source`() {
        val operations = FakeReportOperations(ncuPages = listOf(failure("bad report")))

        val imported = ProfilerReportImportService.importNcu("run.ncu-rep", "/kernels.cu", operations)

        assertEquals(1, operations.requestedPages.size)
        assertTrue(imported.model.metrics.isEmpty())
        assertTrue(imported.diagnostics.single().message.contains("bad report"))
    }

    @Test
    fun `source page failure preserves raw metrics and reports diagnostic`() {
        val operations = FakeReportOperations(
            ncuPages = listOf(
                result("Metric Name,Metric Value,Metric Unit\nsm__cycles_elapsed.avg,42,cycle"),
                failure("source unavailable")
            )
        )

        val imported = ProfilerReportImportService.importNcu("run.ncu-rep", "/kernels.cu", operations)

        assertEquals(1, imported.model.metrics.size)
        assertTrue(imported.sourceMappedMetrics.isEmpty())
        assertTrue(imported.diagnostics.single().message.contains("source unavailable"))
    }

    @Test
    fun `imports NSYS export and closes its temporary file`() {
        val export = Files.createTempFile("profiler-import-test-", ".jsonl")
        Files.writeString(
            export,
            """{"table":"StringIds","id":1,"value":"_Z6kernelPf"}""" + "\n" +
                """{"table":"CUPTI_ACTIVITY_KIND_KERNEL","start":100,"end":350,"demangledName":1}"""
        )
        val operations = FakeReportOperations(
            nsysExport = NsysReportExport.Success(TemporaryProfilerReportFile(export.toFile()))
        )

        val imported = ProfilerReportImportService.importNsys("trace.nsys-rep", operations)

        assertEquals("trace.nsys-rep", imported.model.reportName)
        assertEquals("_Z6kernelPf", imported.model.events.single().name)
        assertEquals(250L, imported.model.events.single().durationNs)
        assertTrue(imported.diagnostics.isEmpty())
        assertFalse(Files.exists(export))
    }

    @Test
    fun `NSYS export failure returns diagnostic`() {
        val operations = FakeReportOperations(nsysExport = NsysReportExport.Failure(failure("export failed")))

        val imported = ProfilerReportImportService.importNsys("trace.nsys-rep", operations)

        assertTrue(imported.model.events.isEmpty())
        assertTrue(imported.diagnostics.single().message.contains("export failed"))
    }

    private class FakeReportOperations(
        private val ncuPages: List<ToolResult> = emptyList(),
        private val nsysExport: NsysReportExport = NsysReportExport.Failure(failure("not configured"))
    ) : ProfilerReportOperations {
        val requestedPages = mutableListOf<Pair<NcuReportPage, String?>>()

        override fun importNcuPage(page: NcuReportPage, sourcePath: String?): ToolResult {
            requestedPages.add(page to sourcePath)
            return ncuPages[requestedPages.lastIndex]
        }

        override fun exportNsysJsonLines(): NsysReportExport = nsysExport
    }

    private companion object {
        fun result(stdout: String) = ToolResult(0, stdout, "", false)
        fun failure(message: String) = ToolResult(1, "", message, false)
    }
}
