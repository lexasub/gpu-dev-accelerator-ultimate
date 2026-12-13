/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.core

import com.gpudev.profiler.nav.CoreDiffReportProvider
import com.gpudev.profiler.nav.NsysCoreDiffReportProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerReportProviderTest {

    @Test
    fun `report kinds carry their display title`() {
        assertEquals(listOf("NCU", "NSYS"), ProfilerReportKind.entries.map { it.title })
        assertNotEquals(ProfilerReportKind.NCU.title, ProfilerReportKind.NSYS.title)
    }

    @Test
    fun `unknown report kind name is rejected instead of falling back`() {
        assertThrows(IllegalArgumentException::class.java) { ProfilerReportKind.valueOf("RGP") }
        assertThrows(IllegalArgumentException::class.java) { ProfilerReportKind.valueOf("ncu") }
        assertEquals(ProfilerReportKind.NCU, ProfilerReportKind.valueOf("NCU"))
    }

    @Test
    fun `each registered provider declares the report kind it handles`() {
        val ncu = CoreDiffReportProvider()
        val nsys = NsysCoreDiffReportProvider()

        assertEquals(ProfilerReportKind.NCU, ncu.kind)
        assertEquals(ProfilerReportKind.NSYS, nsys.kind)
        assertNotEquals(ncu.kind, nsys.kind)
    }

    @Test
    fun `provider action text names the kind it attaches`() {
        assertTrue(CoreDiffReportProvider().actionText.contains("NCU"))
        assertTrue(NsysCoreDiffReportProvider().actionText.contains("NSYS"))
    }

    @Test
    fun `extension point name matches the plugin descriptor registration`() {
        assertEquals(
            "com.jakubjirak.gpudev.ultimate.profilerReportProvider",
            ProfilerReportProvider.EP_NAME.name
        )
    }

    @Test
    fun `attachment defaults to no metrics and no summary`() {
        val attachment = ProfilerReportAttachment(ProfilerReportKind.NSYS, "run.nsys-rep")

        assertEquals(emptyList<ProfilerMetric>(), attachment.metrics)
        assertNull(attachment.summary)
        assertEquals(ProfilerReportKind.NSYS, attachment.copy(summary = "9 event(s)").kind)
    }
}
