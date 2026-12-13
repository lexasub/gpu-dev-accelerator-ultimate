package com.gpudev.profiler.nsys

import com.gpudev.profiler.model.NsysEventKind
import java.util.Locale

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
 * ## Verified Vulkan tables
 * Confirmed against a real `nsys profile --trace=vulkan` export (JSON Lines, NSYS 2026.3.2,
 * export schema 3.28.0) captured 2026-12-13 on an NVIDIA GeForce RTX 3060, driver 580.65.06:
 *
 * | Table name        | Kind                     |
 * |-------------------|--------------------------|
 * | `VULKAN_API`      | [NsysEventKind.API]      |
 * | `VULKAN_WORKLOAD` | [NsysEventKind.GPU_WORK] |
 *
 * The same export also carries `VULKAN_MEMORY_OPERATION`, `VULKAN_MEMORY_TYPES`,
 * `VULKAN_PIPELINE_STAGE_EVENTS` and `VULKAN_PIPELINE_CREATION_EVENTS`. They are not activity
 * ranges (no `start`/`end`) and are intentionally not mapped.
 *
 * `VULKAN_GPU_WORK` is kept as a backward-compatible candidate alias (some naming schemes
 * suggested it); it is not removed so older/other exports that use it still parse.
 *
 * **Not verified:** no RADV/AMDVLK or non-NVIDIA export has been captured, so the mappings above
 * are proven for the NVIDIA Vulkan layer only. See `docs/qa/nsys-vulkan-tables-2026-12-13.md`.
 *
 * ## Conservative inference
 * [lookup] additionally recognises activity tables it has never seen when the name itself states
 * the activity (`*_API`, `*GPU_WORK*`, `*WORKLOAD*`, `*KERNEL*`, `*MEMCPY*`). Inference never
 * invents records: the row still needs a valid `start`/`end` range, and tables that do not match a
 * known activity pattern (for example `NVTX_EVENTS` or unknown `CUPTI_ACTIVITY_KIND_*` rows) are
 * dropped exactly as before.
 */
internal object NsysTableCatalog {
    const val VULKAN_PREFIX: String = "VULKAN_"

    private val CUDA_KERNEL = NsysTableMapping(NsysEventKind.KERNEL, NsysActivityFamily.CUDA, true)
    private val CUDA_MEMCPY = NsysTableMapping(NsysEventKind.MEMCPY, NsysActivityFamily.CUDA, true)
    private val CUDA_API = NsysTableMapping(NsysEventKind.CUDA_API, NsysActivityFamily.CUDA, true)

    private val VULKAN_API = NsysTableMapping(NsysEventKind.API, NsysActivityFamily.VULKAN, true)
    private val VULKAN_WORKLOAD = NsysTableMapping(NsysEventKind.GPU_WORK, NsysActivityFamily.VULKAN, true)

    // Backward-compatible candidate alias; not observed in the verified NSYS 2026.3.2 export.
    private val VULKAN_WORKLOAD_ALIAS =
        NsysTableMapping(NsysEventKind.GPU_WORK, NsysActivityFamily.VULKAN, false)

    private val explicitMappings: Map<String, NsysTableMapping> = mapOf(
        "CUPTI_ACTIVITY_KIND_KERNEL" to CUDA_KERNEL,
        "CUPTI_ACTIVITY_KIND_MEMCPY" to CUDA_MEMCPY,
        "CUPTI_ACTIVITY_KIND_RUNTIME" to CUDA_API,
        "VULKAN_API" to VULKAN_API,
        "VULKAN_WORKLOAD" to VULKAN_WORKLOAD,
        "VULKAN_GPU_WORK" to VULKAN_WORKLOAD_ALIAS
    )

    /**
     * Resolves a raw table name. Names are matched case-insensitively and tolerate surrounding
     * whitespace so a hand-edited or re-serialised export does not silently lose activity.
     */
    fun lookup(tableName: String): NsysTableMapping? {
        val normalized = normalize(tableName)
        if (normalized.isEmpty()) return null
        return explicitMappings[normalized] ?: infer(normalized)
    }

    /** Canonical form used for matching: trimmed and upper-cased with a locale-independent rule. */
    fun normalize(tableName: String): String = tableName.trim().uppercase(Locale.ROOT)

    /** True when the name is in the Vulkan family, mapped or not (e.g. `VULKAN_MEMORY_OPERATION`). */
    fun isVulkanTable(tableName: String): Boolean = normalize(tableName).startsWith(VULKAN_PREFIX)

    private fun infer(tableName: String): NsysTableMapping? {
        val kind = when {
            "GPU_WORK" in tableName || "WORKLOAD" in tableName -> NsysEventKind.GPU_WORK
            tableName.endsWith("_API") || "_API_" in tableName -> NsysEventKind.API
            "KERNEL" in tableName -> NsysEventKind.KERNEL
            "MEMCPY" in tableName -> NsysEventKind.MEMCPY
            else -> return null
        }
        return NsysTableMapping(kind, familyOf(tableName), verified = false)
    }

    private fun familyOf(tableName: String): NsysActivityFamily = when {
        tableName.startsWith("CUPTI_") || tableName.startsWith("CUDA_") -> NsysActivityFamily.CUDA
        tableName.startsWith(VULKAN_PREFIX) -> NsysActivityFamily.VULKAN
        else -> NsysActivityFamily.GENERIC
    }
}
