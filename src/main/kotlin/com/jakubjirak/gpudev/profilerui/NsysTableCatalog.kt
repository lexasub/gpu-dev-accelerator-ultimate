package com.jakubjirak.gpudev.profilerui

import com.jakubjirak.gpudev.profilerui.model.NsysEventKind

/**
 * GPU API family an NSYS table belongs to.
 *
 * The family only drives human-readable event names and lane labels; parsing never branches on it.
 * [CUDA] labels are the historical ones and must stay byte-identical for CUDA reports.
 */
internal enum class NsysActivityFamily(val displayName: String, val gpuLaneUnit: String) {
    CUDA("CUDA", "stream"),
    VULKAN("Vulkan", "queue"),
    GENERIC("GPU", "stream")
}

/**
 * How one NSYS JSON Lines table is mapped to an [NsysEventKind].
 *
 * [verified] is `true` only for table names confirmed by a test fixture or a real `nsys export`.
 * Candidate names (no sample report available yet) are still surfaced, but tagged with a `table`
 * detail so the UI never pretends an unverified name is authoritative.
 */
internal data class NsysTableMapping(
    val kind: NsysEventKind,
    val family: NsysActivityFamily,
    val verified: Boolean
) {
    val isFirstClassCuda: Boolean get() = verified && family == NsysActivityFamily.CUDA
}

/**
 * Mapping layer between NSYS JSON Lines table names and the importer's event model.
 *
 * ## First-class (verified) CUDA tables
 * `CUPTI_ACTIVITY_KIND_KERNEL`, `CUPTI_ACTIVITY_KIND_MEMCPY` and `CUPTI_ACTIVITY_KIND_RUNTIME`
 * are the table names the importer has always consumed. They are verified by the existing
 * fixtures and keep their historical event names, kinds and lanes.
 *
 * ## Vulkan candidates (unverified)
 * No `.nsys-rep` containing Vulkan events is available in this repository, so the exact JSON
 * Lines table names below are **candidates**, not confirmed facts. They are plausible under the
 * same naming convention NSYS uses for CUDA tables, but must be validated against a real
 * `nsys export --type jsonlines` before being treated as first-class:
 *
 * | Candidate table    | Kind       |
 * |--------------------|------------|
 * | `VULKAN_API`       | [NsysEventKind.API]      |
 * | `VULKAN_GPU_WORK`  | [NsysEventKind.GPU_WORK] |
 *
 * ## Conservative inference
 * [lookup] additionally recognises activity tables it has never seen when the name itself states
 * the activity (`*_API`, `*GPU_WORK*`, `*KERNEL*`, `*MEMCPY*`). Inference never invents records:
 * the row still needs a valid `start`/`end` range, and tables that do not match a known activity
 * pattern (for example `NVTX_EVENTS` or unknown `CUPTI_ACTIVITY_KIND_*` rows) are dropped exactly
 * as before.
 */
internal object NsysTableCatalog {
    private val CUDA_KERNEL = NsysTableMapping(NsysEventKind.KERNEL, NsysActivityFamily.CUDA, true)
    private val CUDA_MEMCPY = NsysTableMapping(NsysEventKind.MEMCPY, NsysActivityFamily.CUDA, true)
    private val CUDA_API = NsysTableMapping(NsysEventKind.CUDA_API, NsysActivityFamily.CUDA, true)

    private val explicitMappings: Map<String, NsysTableMapping> = mapOf(
        "CUPTI_ACTIVITY_KIND_KERNEL" to CUDA_KERNEL,
        "CUPTI_ACTIVITY_KIND_MEMCPY" to CUDA_MEMCPY,
        "CUPTI_ACTIVITY_KIND_RUNTIME" to CUDA_API,
        "VULKAN_API" to NsysTableMapping(NsysEventKind.API, NsysActivityFamily.VULKAN, false),
        "VULKAN_GPU_WORK" to NsysTableMapping(NsysEventKind.GPU_WORK, NsysActivityFamily.VULKAN, false)
    )

    fun lookup(tableName: String): NsysTableMapping? =
        explicitMappings[tableName] ?: infer(tableName)

    private fun infer(tableName: String): NsysTableMapping? {
        val kind = when {
            "GPU_WORK" in tableName -> NsysEventKind.GPU_WORK
            tableName.endsWith("_API") || "_API_" in tableName -> NsysEventKind.API
            "KERNEL" in tableName -> NsysEventKind.KERNEL
            "MEMCPY" in tableName -> NsysEventKind.MEMCPY
            else -> return null
        }
        return NsysTableMapping(kind, familyOf(tableName), verified = false)
    }

    private fun familyOf(tableName: String): NsysActivityFamily = when {
        tableName.startsWith("CUPTI_") || tableName.startsWith("CUDA_") -> NsysActivityFamily.CUDA
        tableName.startsWith("VULKAN_") -> NsysActivityFamily.VULKAN
        else -> NsysActivityFamily.GENERIC
    }
}
