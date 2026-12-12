package com.gpudev.profiler.actions

import com.gpudev.profiler.core.NcuComparisonExport
import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.ui.ProfilerExportFiles
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project

/**
 * Writes the current A/B comparison to a user-chosen CSV or Markdown file.
 *
 * The panel offers this next to [compareNcuReport]; rendering lives in [NcuComparisonExport], so
 * the file is correct even when the panel itself cannot be tested. An empty comparison never
 * creates an empty file: the user gets an explanatory notification instead.
 */
internal fun exportNcuComparison(project: Project, result: NcuComparisonResult) {
    if (result.deltas.isEmpty()) {
        ProfilerExportFiles.notify(
            project,
            "Nothing to compare yet",
            "Import a baseline and a candidate NCU report; the comparison has no metric rows to export.",
            NotificationType.INFORMATION
        )
        return
    }

    val path = ProfilerExportFiles.choose(
        project = project,
        title = "Export A/B Comparison",
        description = "Write kernel, metric, A, B, delta, verdict and direction to CSV or Markdown",
        defaultName = "ncu-comparison.csv"
    ) ?: return

    val content = if (ProfilerExportFiles.isMarkdown(path)) {
        NcuComparisonExport.toMarkdown(result)
    } else {
        NcuComparisonExport.toCsv(result)
    }
    ProfilerExportFiles.write(
        project = project,
        path = path,
        content = content,
        outcome = ProfilerExportFiles.Outcome(
            successTitle = "Exported A/B comparison",
            successDetail = "${result.deltas.size} metric row(s) written to $path",
            failureTitle = "Could not export the A/B comparison"
        )
    )
}
