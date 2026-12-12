package com.gpudev.profiler.nav

import com.gpudev.profiler.core.ProfilerReportContext
import com.gpudev.profiler.core.ProfilerReportKind
import com.gpudev.profiler.core.ProfilerReportProvider
import com.gpudev.profiler.ui.ProfilerUiService
import com.gpudev.profiler.ui.handleReportSelection
import com.gpudev.profiler.ui.startReportAttachment
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

class CoreDiffReportProvider : ProfilerReportProvider {
    override val kind: ProfilerReportKind = ProfilerReportKind.NCU
    override val actionText: String = "Attach NCU report…"

    override fun attach(context: ProfilerReportContext) = attachReport(context, "ncu-rep", "Nsight Compute") { report ->
        val service = ProfilerUiService.getInstance(context.project)
        startReportAttachment(kind, context.onAttachmentChanged, context.onStatusMessage) { complete, failure ->
            service.importNcuAsync(
                context = context,
                report = report,
                sourcePath = context.sourcePath,
                onComplete = complete,
                onFailure = failure
            )
        }
    }
}

class NsysCoreDiffReportProvider : ProfilerReportProvider {
    override val kind: ProfilerReportKind = ProfilerReportKind.NSYS
    override val actionText: String = "Attach NSYS report…"

    override fun attach(context: ProfilerReportContext) = attachReport(
        context,
        "nsys-rep",
        "Nsight Systems"
    ) { report ->
        val service = ProfilerUiService.getInstance(context.project)
        startReportAttachment(kind, context.onAttachmentChanged, context.onStatusMessage) { complete, failure ->
            service.importNsysAsync(
                context = context,
                report = report,
                onComplete = complete,
                onFailure = failure
            )
        }
    }
}

private fun attachReport(
    context: ProfilerReportContext,
    extension: String,
    title: String,
    onSelected: (VirtualFile) -> Unit
) {
    val projectRoot = context.project.guessProjectDir() ?: return
    val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor(extension)
        .withTitle("Attach $title Report")
        .withRoots(projectRoot)
    val report = FileChooser.chooseFile(descriptor, context.project, projectRoot)
    val root = context.project.basePath?.let(::File)?.canonicalPath ?: return
    handleReportSelection(
        report = report,
        reportPath = report?.path,
        projectRoot = root,
        onRejected = { context.onStatusMessage("Choose a profiler report under the project’s mapped root.") }
    ) { selected ->
        context.onStatusMessage("Reading $title report ${selected.name}…")
        onSelected(selected)
    }
}
