/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerModelsTest {
    @Test
    fun `event kinds keep historical display names and expose generic ones`() {
        assertEquals(
            listOf("Kernel", "Memcpy", "CUDA API", "API", "GPU work"),
            NsysEventKind.entries.map { it.displayName }
        )
        assertEquals("Kernel", NsysEventKind.KERNEL.displayName)
        assertEquals("GPU work", NsysEventKind.GPU_WORK.displayName)
    }

    @Test
    fun `event duration is derived from end minus start`() {
        val event = event(startNs = 1_000, endNs = 4_250)

        assertEquals(3_250L, event.durationNs)
        assertEquals(0L, event.copy(endNs = 1_000).durationNs)
        assertEquals(-5L, event.copy(startNs = 100, endNs = 95).durationNs)
    }

    @Test
    fun `metadata get returns the first matching alias`() {
        val metadata = NsysMetadata(
            mapOf(
                "gpu" to "NVIDIA RTX 4090",
                "gpuAlias" to "ignored",
                "driver" to "550.54"
            )
        )

        assertEquals("NVIDIA RTX 4090", metadata.get("missing", "gpuAlias2", "gpu"))
        assertEquals("NVIDIA RTX 4090", metadata.get("gpu", "gpuAlias"))
        assertEquals("550.54", metadata.get("driver"))
        assertNull(metadata.get("missing", "alsoMissing"))
        assertNull(metadata.get())
    }

    @Test
    fun `report model defaults to empty metadata and keeps explicit values`() {
        val defaulted = NsysReportModel(
            reportName = "trace",
            tracks = listOf(NsysTrack("GPU 0")),
            events = emptyList(),
            durationNs = 0
        )
        assertTrue(defaulted.metadata.values.isEmpty())
        assertNull(defaulted.metadata.get("gpu"))

        val explicit = defaulted.copy(metadata = NsysMetadata(mapOf("gpu" to "A100")))
        assertEquals("A100", explicit.metadata.get("gpu"))
        assertNotEquals(defaulted, explicit)
    }

    @Test
    fun `events and metrics compare by value including nested details`() {
        val event = event(startNs = 10, endNs = 20)
        val sameEvent = event(startNs = 10, endNs = 20)
        val differentDetails = event(details = mapOf("bytes" to "64"))

        assertEquals(event, sameEvent)
        assertEquals(event.hashCode(), sameEvent.hashCode())
        assertNotEquals(event, differentDetails)
        assertNotEquals(event, event.copy(name = "other"))

        val metric = ReportMetric(kernelName = null, name = "gpu__time", value = 12.5, unit = "ns")
        assertEquals(metric, metric.copy())
        assertNull(metric.kernelName)
        assertNotEquals(metric, metric.copy(value = 13.0))
    }

    @Test
    fun `report and diagnostic wrappers preserve their payloads`() {
        val metrics = listOf(
            ReportMetric(kernelName = "kernel_a", name = "sm__cycles", value = 1.0, unit = "cycle"),
            ReportMetric(kernelName = null, name = "dram__bytes", value = 2.0, unit = "byte")
        )
        val report = NcuReportModel("ncu-report", metrics)

        assertEquals("ncu-report", report.reportName)
        assertEquals(metrics, report.metrics)
        assertEquals(1, report.metrics.count { it.kernelName == null })
        assertEquals(ReportDiagnostic("bad row"), ReportDiagnostic("bad row"))
        assertEquals("bad row", ReportDiagnostic("bad row").message)
    }

    private fun event(
        startNs: Long = 0,
        endNs: Long = 10,
        details: Map<String, String> = mapOf("grid" to "16x1x1")
    ) = NsysEvent(
        name = "kernel",
        kind = NsysEventKind.KERNEL,
        startNs = startNs,
        endNs = endNs,
        lane = "GPU 0 · stream 4",
        details = details
    )
}
