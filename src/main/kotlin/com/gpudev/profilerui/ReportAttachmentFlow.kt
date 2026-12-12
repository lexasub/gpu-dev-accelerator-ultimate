package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.ProfilerReportAttachment
import com.gpudev.accelerator.profiling.ProfilerReportKind
import java.io.File

internal fun <T> handleReportSelection(
    report: T?,
    reportPath: String?,
    projectRoot: String?,
    onRejected: () -> Unit,
    onSelected: (T) -> Unit
) {
    if (report == null || reportPath == null || projectRoot == null) return
    if (!reportIsWithinRoot(reportPath, projectRoot)) {
        onRejected()
        return
    }
    onSelected(report)
}

internal fun reportIsWithinRoot(reportPath: String, projectRoot: String): Boolean {
    val root = runCatching { File(projectRoot).canonicalFile.toPath() }.getOrNull() ?: return false
    val report = runCatching { File(reportPath).canonicalFile.toPath() }.getOrNull() ?: return false
    return report.startsWith(root)
}

internal fun startReportAttachment(
    kind: ProfilerReportKind,
    onAttachmentChanged: (ProfilerReportKind, ProfilerReportAttachment?) -> Unit,
    onStatusMessage: (String?) -> Unit,
    startImport: (onComplete: (ProfilerReportAttachment) -> Unit, onFailure: (String?) -> Unit) -> Unit
) {
    startImport(
        { attachment ->
            onAttachmentChanged(kind, attachment)
            onStatusMessage(null)
        },
        onStatusMessage
    )
}
