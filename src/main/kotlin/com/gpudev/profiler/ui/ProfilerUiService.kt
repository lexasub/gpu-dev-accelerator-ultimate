package com.gpudev.profiler.ui

import com.gpudev.profiler.core.ProfilerReportAttachment
import com.gpudev.profiler.core.ProfilerReportContext
import com.gpudev.profiler.core.ProfilerReportKind
import com.gpudev.profiler.core.ProfilerLineMapper
import com.gpudev.profiler.core.MappedProfilerMetric
import com.gpudev.profiler.core.ProfilerMetric
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.profiler.import.ImportedNcuReport
import com.gpudev.profiler.import.ImportedNsysReport
import com.gpudev.profiler.ui.ProfilerReportHistoryService
import com.gpudev.profiler.import.ProfilerReportImportService
import com.gpudev.profiler.model.NcuComparison
import com.gpudev.profiler.model.NcuComparisonResult
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import javax.swing.JTabbedPane

/**
 * One NCU import request: the report, the context its source mapping comes from, and whether to
 * open the details tab afterwards. Grouped so [ProfilerUiService.importNcuAsync] takes one value.
 */
data class NcuImportRequest(
    val context: ProfilerReportContext?,
    val report: VirtualFile,
    val sourcePath: String? = context?.sourcePath,
    val openDetails: Boolean = false
)

// A project service deliberately exposes the whole profiler state surface (imports, mapping,
// listeners, notifications); splitting it would scatter the state shared by those entry points.
@Suppress("TooManyFunctions")
@Service(Service.Level.PROJECT)
class ProfilerUiService(private val project: Project) {
    private var importedNcu: ImportedNcuReport? = null
    private var importedNsys: ImportedNsysReport? = null
    private var ncuComparison: NcuComparisonResult? = null
    private var mappedNcu: List<MappedProfilerMetric> = emptyList()
    private var mappedNcuSourcePath: String? = null
    private val listeners = mutableSetOf<() -> Unit>()

    fun importNcuAsync(
        request: NcuImportRequest,
        onComplete: (ProfilerReportAttachment) -> Unit,
        onFailure: (String?) -> Unit
    ) {
        val report = request.report
        val context = request.context
        val sourcePath = request.sourcePath
        ApplicationManager.getApplication().executeOnPooledThread {
            val imported = runCatching {
                ProfilerReportImportService.importNcu(
                    project,
                    report,
                    sourcePath ?: report.path
                )
            }.getOrElse { error ->
                ApplicationManager.getApplication().invokeLater {
                    onFailure("Could not import NCU report: ${error.message ?: error.javaClass.simpleName}")
                }
                return@executeOnPooledThread
            }
            ApplicationManager.getApplication().invokeLater {
                importedNcu = imported
                ncuComparison = null
                val resolvedSourcePath = sourcePath ?: report.path
                mappedNcuSourcePath = resolvedSourcePath
                mappedNcu = if (imported.sourceMappedMetrics.isEmpty()) {
                    emptyList()
                } else {
                    ProfilerLineMapper.map(
                        resolvedSourcePath,
                        imported.sourceMappedMetrics,
                        context?.sassReferences.orEmpty(),
                        context?.ptxReferences.orEmpty()
                    ) { remotePath -> GpuToolchain.localPath(project, remotePath) }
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
                recordHistory(report.path, ProfilerReportKind.NCU, attachment.summary)
                onComplete(attachment)
                notifyListeners()
                if (request.openDetails) showNcu(imported)
            }
        }
    }

    /**
     * Imports a second NCU report as candidate B and compares it against the currently imported
     * report, which acts as baseline A. Neither the current report nor its source mapping changes.
     */
    fun compareNcuAsync(
        candidate: VirtualFile,
        onComplete: (NcuComparisonResult) -> Unit,
        onFailure: (String?) -> Unit
    ) {
        val baseline = importedNcu
        if (baseline == null) {
            onFailure("Import an NCU report first; the current report is used as baseline A.")
            return
        }
        if (baseline.model.metrics.isEmpty()) {
            onFailure("The current NCU report has no kernel metrics to use as baseline A.")
            return
        }
        ApplicationManager.getApplication().executeOnPooledThread {
            val imported = runCatching {
                ProfilerReportImportService.importNcu(project, candidate, candidate.path)
            }.getOrElse { error ->
                ApplicationManager.getApplication().invokeLater {
                    onFailure("Could not import candidate NCU report: ${error.message ?: error.javaClass.simpleName}")
                }
                return@executeOnPooledThread
            }
            if (imported.model.metrics.isEmpty()) {
                val reason = imported.diagnostics.firstOrNull()?.message ?: "the report has no kernel metric rows"
                ApplicationManager.getApplication().invokeLater {
                    onFailure("Could not compare NCU report: $reason")
                }
                return@executeOnPooledThread
            }
            val comparison = NcuComparison.compare(
                baseline = baseline.model.metrics,
                candidate = imported.model.metrics,
                baselineLabel = baseline.model.reportName,
                candidateLabel = imported.model.reportName
            )
            ApplicationManager.getApplication().invokeLater {
                ncuComparison = comparison
                recordHistory(
                    candidate.path,
                    ProfilerReportKind.NCU,
                    "comparison candidate vs ${baseline.model.reportName} · " +
                        "${imported.model.metrics.size} kernel metric(s)"
                )
                notifyListeners()
                onComplete(comparison)
            }
        }
    }

    fun importNsysAsync(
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
                recordHistory(report.path, ProfilerReportKind.NSYS, attachment.summary)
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
                    (content.component as? JTabbedPane)?.selectedIndex = 1
                }
            }
        }
    }

    private fun notifyListeners() = listeners.forEach { it() }

    internal fun currentNcu(): ImportedNcuReport? = importedNcu
    internal fun currentNsys(): ImportedNsysReport? = importedNsys
    fun currentNcuComparison(): NcuComparisonResult? = ncuComparison
    fun currentMappedNcuMetrics(): List<MappedProfilerMetric> = mappedNcu
    fun currentMappedNcuSourcePath(): String? = mappedNcuSourcePath

    fun clearNcu() {
        importedNcu = null
        ncuComparison = null
        mappedNcu = emptyList()
        mappedNcuSourcePath = null
        notifyListeners()
    }

    fun showKernelEvent(event: com.gpudev.profiler.model.NsysEvent) {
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

    /** Best-effort: a missing project service (lightweight contexts) must never break an import. */
    private fun recordHistory(path: String, kind: ProfilerReportKind, summary: String?) {
        runCatching { ProfilerReportHistoryService.getInstance(project).record(path, kind, summary) }
    }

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
