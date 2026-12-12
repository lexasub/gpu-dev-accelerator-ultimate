package com.gpudev.profiler.ui

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Files
import java.nio.file.Path

/**
 * Shared "save a rendered export" plumbing for the profiler: the CSV/Markdown file saver dialog,
 * the background write (parent directories created, VFS refreshed) and the result notification.
 *
 * Rendering stays in the pure `profiler.core` serializers; this object only touches IDE APIs, so
 * every export entry point behaves identically instead of re-implementing the flow.
 */
internal object ProfilerExportFiles {

    /** Titles of the two notifications a save can produce. */
    data class Outcome(val successTitle: String, val successDetail: String, val failureTitle: String)

    /** File-saver dialog restricted to `.csv`/`.md`, or `null` when the user cancelled. */
    fun choose(project: Project, title: String, description: String, defaultName: String): Path? =
        FileChooserFactory.getInstance()
            .createSaveFileDialog(FileSaverDescriptor(title, description, "csv", "md"), project)
            .save(null as VirtualFile?, defaultName)
            ?.file
            ?.toPath()

    /** True for the Markdown extensions the saver can produce. */
    fun isMarkdown(path: Path): Boolean =
        path.fileName?.toString()?.substringAfterLast('.', "")?.lowercase() in MARKDOWN_EXTENSIONS

    /**
     * Writes [content] to [path] off the EDT, then notifies with the final path. A failed write is
     * reported as an error notification; nothing is silently swallowed.
     */
    fun write(project: Project, path: Path, content: String, outcome: Outcome) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val failure = runCatching {
                path.parent?.let { Files.createDirectories(it) }
                Files.writeString(path, content)
                LocalFileSystem.getInstance().refreshAndFindFileByPath(path.toString().replace('\\', '/'))
            }.exceptionOrNull()
            ApplicationManager.getApplication().invokeLater {
                if (failure == null) {
                    notify(project, outcome.successTitle, outcome.successDetail, NotificationType.INFORMATION)
                } else {
                    notify(
                        project,
                        outcome.failureTitle,
                        "$path: ${failure.message ?: failure.javaClass.simpleName}",
                        NotificationType.ERROR
                    )
                }
            }
        }
    }

    fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP)
            .createNotification(title, content, type)
            .notify(project)
    }

    private val MARKDOWN_EXTENSIONS = setOf("md", "markdown")
    private const val NOTIFICATION_GROUP = "GPU Dev Accelerator"
}
