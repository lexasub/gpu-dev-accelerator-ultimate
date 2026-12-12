package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.ProfilerReportAttachment
import com.gpudev.accelerator.profiling.ProfilerReportContext
import com.gpudev.accelerator.profiling.ProfilerReportKind
import com.gpudev.accelerator.profiling.ProfilerLineMapper
import com.gpudev.accelerator.profiling.MappedProfilerMetric
import com.gpudev.accelerator.profiling.ProfilerMetric
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import java.io.File

@Service(Service.Level.PROJECT)
class ProfilerUiService(private val project: Project) {
    private var importedNcu: ImportedNcuReport? = null
    private var importedNsys: ImportedNsysReport? = null
    private var mappedNcu: List<MappedProfilerMetric> = emptyList()
    private var mappedNcuSourcePath: String? = null
    private val listeners = mutableSetOf<() -> Unit>()

    fun importNcuAsync(
        context: ProfilerReportContext?,
        report: VirtualFile,
        sourcePath: String? = context?.sourcePath,
        openDetails: Boolean = false,
        onComplete: (ProfilerReportAttachment) -> Unit,
        onFailure: (String?) -> Unit
    ) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val imported = runCatching {
                ProfilerReportImportService.importNcu(
                    project,
                    report,
                    sourcePath ?: context?.sourcePath ?: report.path
                )
            }.getOrElse { error ->
                ApplicationManager.getApplication().invokeLater {
                    onFailure("Could not import NCU report: ${error.message ?: error.javaClass.simpleName}")
                }
                return@executeOnPooledThread
            }
            ApplicationManager.getApplication().invokeLater {
                importedNcu = imported
                val sourcePath = sourcePath ?: context?.sourcePath ?: report.path
                mappedNcuSourcePath = sourcePath
                mappedNcu = if (imported.sourceMappedMetrics.isEmpty()) {
                    emptyList()
                } else {
                    ProfilerLineMapper.map(
                        sourcePath,
                        imported.sourceMappedMetrics,
                        context?.sassReferences.orEmpty(),
                        context?.ptxReferences.orEmpty()
                    ) { remotePath -> com.gpudev.accelerator.tools.GpuToolchain.localPath(project, remotePath) }
                }
                val allMetrics = imported.model.metrics.map { row ->
                    ProfilerMetric(row.kernelName, row.name, row.value, row.unit)
                } + imported.sourceMappedMetrics
                val attachment = ProfilerReportAttachment(
                    ProfilerReportKind.NCU,
                    report.name,
                    allMetrics,
                    "${imported.model.metrics.size} kernel metric(s); " +
                        "${imported.sourceMappedMetrics.size} source-correlated metric(s)"
                )
                onComplete(attachment)
                notifyListeners()
                if (openDetails) showNcu(imported)
            }
        }
    }

    fun importNsysAsync(
        context: ProfilerReportContext?,
        report: VirtualFile,
        onComplete: (ProfilerReportAttachment) -> Unit,
        onFailure: (String?) -> Unit
    ) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val imported = runCatching {
                ProfilerReportImportService.importNsys(project, report)
            }.getOrElse { error ->
                ApplicationManager.getApplication().invokeLater {
                    onFailure("Could not import NSYS report: ${error.message ?: error.javaClass.simpleName}")
                }
                return@executeOnPooledThread
            }
            ApplicationManager.getApplication().invokeLater {
                importedNsys = imported
                val attachment = ProfilerReportAttachment(
                    ProfilerReportKind.NSYS,
                    report.name,
                    summary = "${imported.model.events.size} event(s), ${imported.model.tracks.size} track(s)"
                )
                onComplete(attachment)
                showNsys(imported)
            }
        }
    }

    internal fun showNcu(report: ImportedNcuReport) {
        importedNcu = report
        openNcuTab()
        notifyListeners()
    }

    internal fun showNsys(report: ImportedNsysReport) {
        importedNsys = report
        showToolWindow()
        notifyListeners()
    }

    private fun openNcuTab() {
        ToolWindowManager.getInstance(project).getToolWindow("GPU Profiler")?.let { window ->
            window.show {
                window.contentManager.contents.firstOrNull { it.displayName == "Profiler" }?.let { content ->
                    (content.component as? javax.swing.JTabbedPane)?.selectedIndex = 1
                }
            }
        }
    }

    private fun notifyListeners() = listeners.forEach { it() }

    internal fun currentNcu(): ImportedNcuReport? = importedNcu
    internal fun currentNsys(): ImportedNsysReport? = importedNsys
    fun currentMappedNcuMetrics(): List<MappedProfilerMetric> = mappedNcu
    fun currentMappedNcuSourcePath(): String? = mappedNcuSourcePath

    fun clearNcu() {
        importedNcu = null
        mappedNcu = emptyList()
        mappedNcuSourcePath = null
        notifyListeners()
    }

    fun showKernelEvent(event: com.jakubjirak.gpudev.profilerui.model.NsysEvent) {
        showMessage("${event.name} · ${event.lane} · ${event.durationNs} ns")
    }

    fun showMappedMetric(metric: MappedProfilerMetric) {
        val text = buildString {
            append(metric.metric.kernelName ?: "Kernel")
            append(" · ")
            append(metric.metric.metricName)
            append(": ")
            append(metric.metric.value)
            append(' ')
            append(metric.metric.unit)
            if (metric.sourceLine != null) append(" · source line ${metric.sourceLine}")
            if (metric.sassOutputLines.isNotEmpty()) append(" · SASS ${metric.sassOutputLines.joinToString()}")
            if (metric.ptxOutputLines.isNotEmpty()) append(" · PTX ${metric.ptxOutputLines.joinToString()}")
        }
        showMessage(text)
    }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun showMessage(message: String) {
        lastMessage = message
        showToolWindow()
        listeners.forEach { it() }
    }

    fun lastMessage(): String? = lastMessage

    private var lastMessage: String? = null

    private fun showToolWindow() {
        ToolWindowManager.getInstance(project).getToolWindow("GPU Profiler")?.show()
    }

    companion object {
        fun getInstance(project: Project): ProfilerUiService = project.getService(ProfilerUiService::class.java)
    }
}
