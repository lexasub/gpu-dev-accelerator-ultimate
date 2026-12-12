package com.gpudev.profiler.actions

import com.gpudev.profiler.core.ProfilerAnnotationExport
import com.gpudev.profiler.ui.ProfilerExportFiles
import com.gpudev.profiler.ui.ProfilerUiService
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

/**
 * Exports the currently mapped profiler annotations to a user-chosen CSV or
 * Markdown file. Rendering lives in [ProfilerAnnotationExport] so it is covered
 * by plain unit tests.
 */
class ExportProfilerAnnotationsAction : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabled = project != null &&
            ProfilerUiService.getInstance(project).currentMappedNcuMetrics().isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val metrics = ProfilerUiService.getInstance(project).currentMappedNcuMetrics()
        if (metrics.isEmpty()) {
            ProfilerExportFiles.notify(
                project,
                "No profiler annotations to export",
                "Import an NCU report first; annotations are mapped once a source-correlated report is attached.",
                NotificationType.INFORMATION
            )
            return
        }

        val path = ProfilerExportFiles.choose(
            project = project,
            title = "Export Profiler Annotations",
            description = "Write mapped kernel/metric/source/SASS/PTX annotations to CSV or Markdown",
            defaultName = "profiler-annotations.csv"
        ) ?: return

        val rows = ProfilerAnnotationExport.rows(metrics)
        val content = if (ProfilerExportFiles.isMarkdown(path)) {
            ProfilerAnnotationExport.toMarkdown(rows)
        } else {
            ProfilerAnnotationExport.toCsv(rows)
        }
        ProfilerExportFiles.write(
            project = project,
            path = path,
            content = content,
            outcome = ProfilerExportFiles.Outcome(
                successTitle = "Exported ${metrics.size} profiler annotation(s)",
                successDetail = path.toString(),
                failureTitle = "Could not export profiler annotations"
            )
        )
    }
}
