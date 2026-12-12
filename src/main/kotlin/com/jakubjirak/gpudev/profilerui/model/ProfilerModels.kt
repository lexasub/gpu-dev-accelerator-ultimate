package com.jakubjirak.gpudev.profilerui.model

data class ReportMetric(
    val kernelName: String?,
    val name: String,
    val value: Double,
    val unit: String
)

data class ReportDiagnostic(val message: String)

data class NcuReportModel(val reportName: String, val metrics: List<ReportMetric>)

enum class NsysEventKind { KERNEL, MEMCPY, CUDA_API }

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
