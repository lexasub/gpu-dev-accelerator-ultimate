/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.nsys

/**
 * Explains why a Vulkan capture produced no timeline events.
 *
 * The importer already reports a generic "no supported activity" diagnostic when the event list
 * is empty. That message cannot tell the user whether they imported a CUDA-only report (nothing
 * wrong) or requested Vulkan tracing and got an export without Vulkan activity tables (a real
 * capture problem). The NSYS metadata written by `nsys profile` distinguishes the two:
 *
 * - `META_DATA_CAPTURE` carries `CAPTURE_EVENT_TYPE` = `Vulkan`;
 * - it also carries `VULKAN_OPTIONS:<key>` entries and a per-process
 *   `COLLECT_VULKAN_TRACE` flag.
 *
 * This object is pure: the caller passes the table names and metadata it saw, so it stays
 * unit-testable without a report on disk and is independent of the importer's parsing loop.
 */
internal object NsysTableCoverage {
    private const val VULKAN_CAPTURE_EVENT_TYPE = "Vulkan"
    private const val VULKAN_OPTIONS_PREFIX = "VULKAN_OPTIONS:"
    private const val VULKAN_TRACE_FLAG_SUFFIX = ":COLLECT_VULKAN_TRACE"

    /**
     * Returns zero or more diagnostics describing a missing/unexpected Vulkan activity table.
     *
     * A pure CUDA report (no Vulkan tables and no Vulkan capture metadata) yields an empty list so
     * existing CUDA imports stay byte-identical and are not spammed with Vulkan advice.
     */
    fun diagnostics(tableNames: Collection<String>, metadata: Map<String, String>): List<String> {
        val normalized = tableNames.map(NsysTableCatalog::normalize).filter(String::isNotEmpty).toSet()
        val vulkanTables = normalized.filter(NsysTableCatalog::isVulkanTable).sorted()
        val hasVulkanActivity = normalized.any { NsysTableCatalog.lookup(it)?.family == NsysActivityFamily.VULKAN }
        if (hasVulkanActivity) return emptyList()

        val traceRequested = requestsVulkanTracing(metadata)
        return when {
            traceRequested -> listOf(traceRequestedMessage(vulkanTables))
            vulkanTables.isNotEmpty() -> listOf(noActivityTablesMessage(vulkanTables))
            else -> emptyList()
        }
    }

    private fun traceRequestedMessage(vulkanTables: List<String>): String {
        val seen = if (vulkanTables.isEmpty()) {
            "no Vulkan tables at all"
        } else {
            "only non-activity Vulkan tables (${vulkanTables.joinToString()})"
        }
        return "Vulkan tracing was requested but the export contains $seen and no VULKAN_API or " +
            "VULKAN_WORKLOAD rows, so no Vulkan events were imported. The driver may not expose " +
            "Vulkan API tracing (RADV/AMDVLK support is not verified) or the profiled workload " +
            "issued no Vulkan calls. Re-capture with `nsys profile --trace=vulkan`."
    }

    private fun noActivityTablesMessage(vulkanTables: List<String>): String =
        "Export contains Vulkan tables (${vulkanTables.joinToString()}) but none is a recognised " +
            "VULKAN_API / VULKAN_WORKLOAD activity table, so no Vulkan timeline events were produced."

    private fun requestsVulkanTracing(metadata: Map<String, String>): Boolean =
        metadata.any { (key, value) ->
            val vulkanCapture = key.equals("CAPTURE_EVENT_TYPE", ignoreCase = true) &&
                value.equals(VULKAN_CAPTURE_EVENT_TYPE, ignoreCase = true)
            val vulkanOptions = key.startsWith(VULKAN_OPTIONS_PREFIX, ignoreCase = true)
            val vulkanTraceFlag = key.endsWith(VULKAN_TRACE_FLAG_SUFFIX, ignoreCase = true) &&
                value.equals("true", ignoreCase = true)
            vulkanCapture || vulkanOptions || vulkanTraceFlag
        }
}
