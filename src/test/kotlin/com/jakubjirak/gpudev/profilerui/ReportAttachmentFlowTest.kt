package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.ProfilerReportAttachment
import com.gpudev.accelerator.profiling.ProfilerReportKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ReportAttachmentFlowTest {
    @Test
    fun `successful import attaches report and clears status`() {
        val changes = mutableListOf<Pair<ProfilerReportKind, ProfilerReportAttachment?>>()
        val statuses = mutableListOf<String?>()
        val attachment = ProfilerReportAttachment(ProfilerReportKind.NCU, "run.ncu-rep")

        startReportAttachment(
            ProfilerReportKind.NCU,
            { kind, attached -> changes.add(kind to attached) },
            { status -> statuses.add(status) }
        ) { complete, _ ->
            complete(attachment)
        }

        assertEquals(listOf(ProfilerReportKind.NCU to attachment), changes)
        assertEquals(listOf(null), statuses)
    }

    @Test
    fun `failed import forwards status without attaching report`() {
        val changes = mutableListOf<Pair<ProfilerReportKind, ProfilerReportAttachment?>>()
        val statuses = mutableListOf<String?>()

        startReportAttachment(
            ProfilerReportKind.NSYS,
            { kind, attached -> changes.add(kind to attached) },
            { status -> statuses.add(status) }
        ) { _, failure ->
            failure("cannot import report")
        }

        assertTrue(changes.isEmpty())
        assertEquals(listOf("cannot import report"), statuses)
    }

    @Test
    fun `cancelled selection does nothing`() {
        var selected = false
        var rejected = false

        handleReportSelection(
            report = null as String?,
            reportPath = null,
            projectRoot = null,
            onRejected = { rejected = true },
            onSelected = { selected = true }
        )

        assertFalse(selected)
        assertFalse(rejected)
    }

    @Test
    fun `selection accepts report inside root and rejects report outside root`() {
        val parent = Files.createTempDirectory("profiler-report-root-")
        val root = Files.createDirectory(parent.resolve("project"))
        val report = Files.createFile(root.resolve("run.ncu-rep"))
        val outside = Files.createFile(parent.resolve("outside.ncu-rep"))
        val selected = mutableListOf<String>()
        var rejected = false
        try {
            handleReportSelection(
                report = "inside",
                reportPath = report.toString(),
                projectRoot = root.toString(),
                onRejected = { rejected = true },
                onSelected = selected::add
            )
            handleReportSelection(
                report = "outside",
                reportPath = outside.toString(),
                projectRoot = root.toString(),
                onRejected = { rejected = true },
                onSelected = selected::add
            )

            assertEquals(listOf("inside"), selected)
            assertTrue(rejected)
        } finally {
            Files.deleteIfExists(report)
            Files.deleteIfExists(outside)
            Files.deleteIfExists(root)
            Files.deleteIfExists(parent)
        }
    }
}
