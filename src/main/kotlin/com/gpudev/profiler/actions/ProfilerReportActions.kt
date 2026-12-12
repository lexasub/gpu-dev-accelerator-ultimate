package com.gpudev.profiler.actions

import com.gpudev.profiler.core.ProfilerReportKind
import com.gpudev.profiler.ui.ProfilerReportHistoryService
import com.gpudev.profiler.ui.ProfilerUiService
import com.gpudev.profiler.ui.chooseReport
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.gpudev.profiler.model.ProfilerReportHistory
import com.gpudev.profiler.model.ProfilerReportHistoryEntry
import com.gpudev.profiler.model.ProfilerReportReopenDecision
import java.io.File

internal fun importNcuReport(project: Project) {
    val report = chooseReport(project, "ncu-rep", "Import Nsight Compute Report") ?: return
    ProfilerUiService.getInstance(project).importNcuAsync(
        context = null,
        report = report,
        openDetails = true,
        onComplete = {},
        onFailure = { message -> if (message != null) ProfilerUiService.getInstance(project).showMessage(message) }
    )
}

internal fun compareNcuReport(project: Project) {
    val candidate = chooseReport(project, "ncu-rep", "Choose Candidate NCU Report (B)") ?: return
    val service = ProfilerUiService.getInstance(project)
    service.showMessage("Comparing against ${candidate.name}…")
    service.compareNcuAsync(
        candidate = candidate,
        onComplete = {},
        onFailure = { message -> if (message != null) service.showMessage(message) }
    )
}

internal fun importNsysReport(project: Project) {
    val report = chooseReport(project, "nsys-rep", "Import Nsight Systems Report") ?: return
    ProfilerUiService.getInstance(project).importNsysAsync(
        context = null,
        report = report,
        onComplete = {},
        onFailure = { message -> if (message != null) ProfilerUiService.getInstance(project).showMessage(message) }
    )
}

/**
 * Re-imports a remembered report through the normal import path.
 *
 * A missing file never becomes a dead link: it is reported and the entry is dropped from the
 * project history. A file that exists but has since become unreadable is handled the same way.
 */
internal fun reopenRecentReport(project: Project, entry: ProfilerReportHistoryEntry) {
    val service = ProfilerUiService.getInstance(project)
    when (val decision = ProfilerReportHistory.reopenDecision(entry) { File(it).isFile }) {
        is ProfilerReportReopenDecision.Missing -> {
            ProfilerReportHistoryService.getInstance(project).remove(entry.path)
            service.showMessage("${decision.message}. Removed it from Recent reports.")
        }
        is ProfilerReportReopenDecision.Reopen -> {
            val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(decision.entry.path)
            if (file == null) {
                ProfilerReportHistoryService.getInstance(project).remove(entry.path)
                service.showMessage(
                    "Report file is no longer readable: ${decision.entry.path}. Removed it from Recent reports."
                )
                return
            }
            when (decision.entry.kind) {
                ProfilerReportKind.NCU -> service.importNcuAsync(
                    context = null,
                    report = file,
                    openDetails = true,
                    onComplete = {},
                    onFailure = { message -> if (message != null) service.showMessage(message) }
                )
                ProfilerReportKind.NSYS -> service.importNsysAsync(
                    context = null,
                    report = file,
                    onComplete = {},
                    onFailure = { message -> if (message != null) service.showMessage(message) }
                )
            }
        }
    }
}
