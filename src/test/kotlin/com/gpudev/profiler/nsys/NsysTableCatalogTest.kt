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
import org.junit.jupiter.api.Assertions.assertNull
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

    @Test
    fun `table lookup tolerates case and surrounding whitespace`() {
        val variants = listOf(" vulkan_api ", "Vulkan_Api", "\tVULKAN_WORKLOAD\n", "vulkan_workload")
        for (name in variants) {
            assertNotNull(NsysTableCatalog.lookup(name), "lookup failed for '$name'")
        }
        assertEquals(NsysEventKind.API, NsysTableCatalog.lookup(" vUlKaN_aPi ")!!.kind)
        assertEquals(NsysEventKind.GPU_WORK, NsysTableCatalog.lookup("vulkan_workload ")!!.kind)
        assertEquals("VULKAN_API", NsysTableCatalog.normalize("  vulkan_api  "))
        assertNull(NsysTableCatalog.lookup("   "))
        assertNull(NsysTableCatalog.lookup(""))
    }

    @Test
    fun `unverified workload table variants are inferred without being marked verified`() {
        val variant = NsysTableCatalog.lookup("VULKAN_WORKLOAD_V2")
        assertNotNull(variant)
        assertEquals(NsysEventKind.GPU_WORK, variant!!.kind)
        assertEquals(NsysActivityFamily.VULKAN, variant.family)
        assertFalse(variant.verified)
    }

    @Test
    fun `non-activity Vulkan tables are not mapped to events`() {
        for (name in listOf("VULKAN_MEMORY_OPERATION", "VULKAN_MEMORY_TYPES", "VULKAN_PIPELINE_STAGE_EVENTS")) {
            assertNull(NsysTableCatalog.lookup(name), "unexpected activity mapping for $name")
            assertTrue(NsysTableCatalog.isVulkanTable(name))
        }
        assertNull(NsysTableCatalog.lookup("StringIds"))
        assertFalse(NsysTableCatalog.isVulkanTable("CUPTI_ACTIVITY_KIND_KERNEL"))
    }

    @Test
    fun `CUDA table behaviour is unchanged`() {
        val expectations = mapOf(
            "CUPTI_ACTIVITY_KIND_KERNEL" to NsysEventKind.KERNEL,
            "CUPTI_ACTIVITY_KIND_MEMCPY" to NsysEventKind.MEMCPY,
            "CUPTI_ACTIVITY_KIND_RUNTIME" to NsysEventKind.CUDA_API
        )
        for ((name, kind) in expectations) {
            val mapping = NsysTableCatalog.lookup(name)
            assertNotNull(mapping, "CUDA table $name is no longer mapped")
            assertEquals(kind, mapping!!.kind)
            assertEquals(NsysActivityFamily.CUDA, mapping.family)
            assertTrue(mapping.verified)
            assertTrue(mapping.isFirstClassCuda)
        }
    }

    @Test
    fun `trimmed real 2026_3_2 NVIDIA export imports Vulkan API and workload events`() {
        val resource = javaClass.classLoader.getResource("nsys-vulkan-2026.3.2-nvidia-trimmed.jsonl")
        assertNotNull(resource, "trimmed real export fixture missing from test resources")
        val file = File(resource!!.toURI())

        val parsed = NsysJsonLinesParser.parse(file, "vkcube-vulkan.nsys-rep")

        assertTrue(parsed.diagnostics.isEmpty(), "Unexpected diagnostics: ${parsed.diagnostics}")
        assertEquals("2026.3.2.476", parsed.model.metadata.get("EXPORT_PRODUCT_VERSION"))
        assertEquals(5, parsed.model.events.size)

        val api = parsed.model.events.filter { it.kind == NsysEventKind.API }
        assertEquals(3, api.size)
        assertEquals(
            listOf("Vulkan profiling started", "vkQueueSubmit", "vkDestroyDevice"),
            api.sortedBy { it.startNs }.map { it.name }
        )
        val submit = api.single { it.name == "vkQueueSubmit" }
        assertEquals(420016773L, submit.startNs)
        assertEquals(420051039L, submit.endNs)
        assertEquals("VULKAN_API", submit.details["table"])
        assertEquals("4", submit.details["correlation"])
        assertTrue(submit.lane.startsWith("Vulkan API · thread "), "Unexpected lane: ${submit.lane}")

        val workload = parsed.model.events.filter { it.kind == NsysEventKind.GPU_WORK }
        assertEquals(2, workload.size)
        val first = workload.minByOrNull { it.startNs }!!
        assertEquals(420066774L, first.startNs)
        assertEquals(420068695L, first.endNs)
        assertEquals("GPU 0 · queue 2", first.lane)
        assertEquals("VULKAN_WORKLOAD", first.details["table"])
        assertEquals("4", first.details["correlation"])
    }

    @Test
    fun `pure CUDA reports get no Vulkan coverage diagnostics`() {
        val diagnostics = NsysTableCoverage.diagnostics(
            setOf("StringIds", "CUPTI_ACTIVITY_KIND_KERNEL", "CUPTI_ACTIVITY_KIND_RUNTIME"),
            mapOf("CAPTURE_EVENT_TYPE" to "Cuda", "EXPORT_PRODUCT_VERSION" to "2026.3.2.476")
        )
        assertTrue(diagnostics.isEmpty(), "Unexpected CUDA diagnostics: $diagnostics")
    }

    @Test
    fun `requested Vulkan capture without activity tables explains the gap`() {
        val diagnostics = NsysTableCoverage.diagnostics(
            setOf("StringIds", "VULKAN_MEMORY_OPERATION"),
            mapOf("CAPTURE_EVENT_TYPE" to "Vulkan", "VULKAN_OPTIONS:COLLECT_GPU_WORKLOAD" to "true")
        )
        assertEquals(1, diagnostics.size)
        assertTrue(diagnostics.single().contains("VULKAN_API"), diagnostics.single())
        assertTrue(diagnostics.single().contains("VULKAN_MEMORY_OPERATION"), diagnostics.single())
        assertTrue(diagnostics.single().contains("--trace=vulkan"), diagnostics.single())
    }

    @Test
    fun `Vulkan options metadata alone is enough to flag an empty export`() {
        val diagnostics = NsysTableCoverage.diagnostics(
            setOf("StringIds"),
            mapOf("VULKAN_OPTIONS:COLLECT_GPU_WORKLOAD" to "true")
        )
        assertEquals(1, diagnostics.size)
        assertTrue(diagnostics.single().contains("no Vulkan tables at all"), diagnostics.single())
    }

    @Test
    fun `Vulkan tables without capture metadata still explain missing activity`() {
        val diagnostics = NsysTableCoverage.diagnostics(
            setOf("VULKAN_MEMORY_OPERATION"),
            emptyMap()
        )
        assertEquals(1, diagnostics.size)
        assertTrue(diagnostics.single().contains("none is a recognised"), diagnostics.single())
    }

    @Test
    fun `Vulkan activity tables suppress coverage diagnostics`() {
        val diagnostics = NsysTableCoverage.diagnostics(
            setOf("VULKAN_API", "VULKAN_WORKLOAD"),
            mapOf("CAPTURE_EVENT_TYPE" to "Vulkan")
        )
        assertTrue(diagnostics.isEmpty(), "Unexpected diagnostics: $diagnostics")
    }
}
