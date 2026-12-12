package com.jakubjirak.gpudev.profilerui

import com.intellij.openapi.project.Project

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

internal fun importNsysReport(project: Project) {
    val report = chooseReport(project, "nsys-rep", "Import Nsight Systems Report") ?: return
    ProfilerUiService.getInstance(project).importNsysAsync(
        context = null,
        report = report,
        onComplete = {},
        onFailure = { message -> if (message != null) ProfilerUiService.getInstance(project).showMessage(message) }
    )
}
