package com.gpudev.profiler.actions

import com.gpudev.profiler.core.ProfilerAnnotationExport
import com.gpudev.profiler.ui.ProfilerUiService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Files
import java.nio.file.Path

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
            notify(
                project,
                "No profiler annotations to export",
                "Import an NCU report first; annotations are mapped once a source-correlated report is attached.",
                NotificationType.INFORMATION
            )
            return
        }

        val descriptor = FileSaverDescriptor(
            "Export Profiler Annotations",
            "Write mapped kernel/metric/source/SASS/PTX annotations to CSV or Markdown",
            "csv",
            "md"
        )
        val wrapper = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(null as VirtualFile?, "profiler-annotations.csv") ?: return

        val target = wrapper.file
        val path: Path = target.toPath()
        val markdown = target.extension.lowercase() in setOf("md", "markdown")
        val content = if (markdown) {
            ProfilerAnnotationExport.toMarkdown(ProfilerAnnotationExport.rows(metrics))
        } else {
            ProfilerAnnotationExport.toCsv(ProfilerAnnotationExport.rows(metrics))
        }

        ApplicationManager.getApplication().executeOnPooledThread {
            val failure = runCatching {
                path.parent?.let { Files.createDirectories(it) }
                Files.writeString(path, content)
                LocalFileSystem.getInstance()
                    .refreshAndFindFileByPath(path.toString().replace('\\', '/'))
            }.exceptionOrNull()
            ApplicationManager.getApplication().invokeLater {
                if (failure == null) {
                    notify(
                        project,
                        "Exported ${metrics.size} profiler annotation(s)",
                        path.toString(),
                        NotificationType.INFORMATION
                    )
                } else {
                    notify(
                        project,
                        "Could not export profiler annotations",
                        "${path}: ${failure.message ?: failure.javaClass.simpleName}",
                        NotificationType.ERROR
                    )
                }
            }
        }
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
