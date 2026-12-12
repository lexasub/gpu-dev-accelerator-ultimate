package com.jakubjirak.gpudev.profilerui.model

data class ReportMetric(
    val kernelName: String?,
    val name: String,
    val value: Double,
    val unit: String
)

data class ReportDiagnostic(val message: String)

data class NcuReportModel(val reportName: String, val metrics: List<ReportMetric>)

/**
 * Kind of an NSYS activity row.
 *
 * [KERNEL], [MEMCPY] and [CUDA_API] preserve the historical CUDA-only kinds (and their names in
 * the event table). [API] and [GPU_WORK] are generic kinds that can also describe non-CUDA
 * activity such as Vulkan API calls and Vulkan queue work.
 */
enum class NsysEventKind(val displayName: String) {
    KERNEL("Kernel"),
    MEMCPY("Memcpy"),
    CUDA_API("CUDA API"),
    API("API"),
    GPU_WORK("GPU work")
}

data class NsysTrack(val name: String)

data class NsysEvent(
    val name: String,
    val kind: NsysEventKind,
    val startNs: Long,
    val endNs: Long,
    val lane: String,
    val details: Map<String, String>
) {
    val durationNs: Long get() = endNs - startNs
}

data class NsysMetadata(val values: Map<String, String>) {
    fun get(vararg names: String): String? = names.firstNotNullOfOrNull(values::get)
}

data class NsysReportModel(
    val reportName: String,
    val tracks: List<NsysTrack>,
    val events: List<NsysEvent>,
    val durationNs: Long,
    val metadata: NsysMetadata = NsysMetadata(emptyMap())
)
