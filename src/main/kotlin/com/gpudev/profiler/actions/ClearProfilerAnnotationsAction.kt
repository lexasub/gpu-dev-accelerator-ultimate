package com.gpudev.profiler.actions

import com.gpudev.profiler.ui.ProfilerSourceAnnotationService
import com.gpudev.profiler.ui.ProfilerUiService
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

class ClearProfilerAnnotationsAction : AnAction() {
    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ProfilerSourceAnnotationService.getInstance(project).clear()
        ProfilerUiService.getInstance(project).showMessage("Profiler annotations cleared.")
    }

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabled = project != null &&
            ProfilerUiService.getInstance(project).currentMappedNcuMetrics().isNotEmpty()
    }
}
