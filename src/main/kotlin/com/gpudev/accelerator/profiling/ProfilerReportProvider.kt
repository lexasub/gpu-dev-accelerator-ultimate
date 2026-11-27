package com.gpudev.accelerator.profiling

import com.gpudev.accelerator.cuda.ptx.SourceLineReference
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project

/** Profiler report types that can be attached from the assembly comparison. */
enum class ProfilerReportKind(val title: String) { NCU("NCU"), NSYS("NSYS") }

data class ProfilerReportAttachment(
    val kind: ProfilerReportKind,
    val reportName: String,
    val metrics: List<ProfilerMetric> = emptyList(),
    val summary: String? = null
)

data class ProfilerReportContext(
    val project: Project,
    val sourcePath: String,
    val sourceName: String,
    val sassReferences: List<SourceLineReference>,
    val ptxReferences: List<SourceLineReference>,
    val onAttachmentChanged: (ProfilerReportKind, ProfilerReportAttachment?) -> Unit,
    val onStatusMessage: (String?) -> Unit
)

/** Optional report importer contributed by the separate profiler UI plugin. */
interface ProfilerReportProvider {
    val kind: ProfilerReportKind
    val actionText: String

    fun attach(context: ProfilerReportContext)

    companion object {
        @JvmField
        val EP_NAME: ExtensionPointName<ProfilerReportProvider> =
            ExtensionPointName.create("com.jakubjirak.gpudev.ultimate.profilerReportProvider")
    }
}
