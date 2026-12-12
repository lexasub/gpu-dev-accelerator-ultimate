package com.gpudev.profiler.actions

import com.gpudev.languages.cuda.CudaFileType
import com.gpudev.profiler.nav.MappedAssemblyNavigator
import com.gpudev.profiler.ui.ProfilerUiService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.Project

/**
 * Editor action: open/navigate the assembly comparison to the PTX/SASS lines
 * mapped to the caret's source line. Only acts on explicit invocation; hover
 * stays free of generation work.
 */
class ShowAssemblyForLineAction : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabled = project != null &&
            file?.fileType == CudaFileType.INSTANCE &&
            ProfilerUiService.getInstance(project).currentMappedNcuMetrics().isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val service = ProfilerUiService.getInstance(project)
        val mappedSourcePath = service.currentMappedNcuSourcePath()
        if (mappedSourcePath != null && !MappedAssemblyNavigator.samePath(file.path, mappedSourcePath)) {
            notify(
                project,
                "No profiler mapping for this file",
                "Imported NCU annotations belong to $mappedSourcePath.",
                NotificationType.INFORMATION
            )
            return
        }
        val sourceLine = editor.caretModel.logicalPosition.line + 1
        val metrics = service.currentMappedNcuMetrics().filter { it.sourceLine == sourceLine }
        if (metrics.isEmpty()) {
            notify(
                project,
                "No profiler metrics on line $sourceLine",
                "Place the caret on a line that has profiler gutter annotations.",
                NotificationType.INFORMATION
            )
            return
        }
        MappedAssemblyNavigator.show(project, file.path, sourceLine, metrics)
    }

    private fun notify(
        project: Project,
        title: String,
        content: String,
        type: NotificationType
    ) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content, type)
            .notify(project)
    }
}
