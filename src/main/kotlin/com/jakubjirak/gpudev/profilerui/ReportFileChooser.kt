package com.jakubjirak.gpudev.profilerui

import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

internal fun chooseReport(project: Project, extension: String, title: String): VirtualFile? {
    val projectRoot = project.guessProjectDir() ?: return null
    val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor(extension)
        .withTitle(title)
        .withRoots(projectRoot)
    val report = FileChooser.chooseFile(descriptor, project, projectRoot) ?: return null
    val root = project.basePath?.let(::File)?.canonicalFile?.toPath() ?: return null
    val reportPath = runCatching { File(report.path).canonicalFile.toPath() }.getOrNull() ?: return null
    return report.takeIf { reportPath.startsWith(root) }
}
