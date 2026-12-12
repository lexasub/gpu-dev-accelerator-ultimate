/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.nsys

import com.gpudev.profiler.import.NsysJsonLinesParser
import com.gpudev.profiler.model.NsysEventKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class NsysTableCatalogTest {
    @Test
    fun `verified Vulkan table names map to the expected kinds`() {
        val api = NsysTableCatalog.lookup("VULKAN_API")
        assertNotNull(api)
        assertEquals(NsysEventKind.API, api!!.kind)
        assertEquals(NsysActivityFamily.VULKAN, api.family)
        assertTrue(api.verified)

        val workload = NsysTableCatalog.lookup("VULKAN_WORKLOAD")
        assertNotNull(workload)
        assertEquals(NsysEventKind.GPU_WORK, workload!!.kind)
        assertEquals(NsysActivityFamily.VULKAN, workload.family)
        assertTrue(workload.verified)
    }

    @Test
    fun `candidate Vulkan GPU work alias remains supported for backward compatibility`() {
        val legacy = NsysTableCatalog.lookup("VULKAN_GPU_WORK")
        assertNotNull(legacy)
        assertEquals(NsysEventKind.GPU_WORK, legacy!!.kind)
        assertEquals(NsysActivityFamily.VULKAN, legacy.family)
        assertFalse(legacy.verified)
    }

    @Test
    fun `real Vulkan export fixture imports API and GPU workload events`() {
        val resource = javaClass.classLoader.getResource("nsys-vulkan.jsonl")
        assertNotNull(resource, "nsys-vulkan.jsonl fixture missing from test resources")
        val file = File(resource!!.toURI())

        val parsed = NsysJsonLinesParser.parse(file, "vulkan-trace.nsys-rep")

        assertTrue(parsed.diagnostics.isEmpty(), "Unexpected diagnostics: ${parsed.diagnostics}")
        assertEquals(3, parsed.model.events.size)

        val apiEvents = parsed.model.events.filter { it.kind == NsysEventKind.API }
        assertEquals(2, apiEvents.size)
        val begin = apiEvents.single { it.name == "vkBeginCommandBuffer" }
        assertEquals("Vulkan API · thread 4200", begin.lane)
        assertEquals("7", begin.details["correlation"])
        assertEquals("VULKAN_API", begin.details["table"])

        val submit = apiEvents.single { it.name == "vkQueueSubmit" }
        assertEquals("Vulkan API · thread 4200", submit.lane)
        assertEquals("8", submit.details["correlation"])

        val gpuWork = parsed.model.events.single { it.kind == NsysEventKind.GPU_WORK }
        assertEquals("vkQueueSubmit", gpuWork.name)
        assertEquals(320L, gpuWork.startNs)
        assertEquals(500L, gpuWork.endNs)
        assertEquals("GPU 0 · queue 2", gpuWork.lane)
        assertEquals("VULKAN_WORKLOAD", gpuWork.details["table"])
        assertEquals("8", gpuWork.details["correlation"])

        assertEquals(
            listOf("GPU 0 · queue 2", "Vulkan API · thread 4200"),
            parsed.model.tracks.map { it.name }
        )
    }
}
