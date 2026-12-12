package com.gpudev.profiler.ui

import com.gpudev.profiler.ncu.NcuReportPanel
import com.gpudev.profiler.nsys.NsysTimelinePanel
import com.gpudev.profiler.ui.ProfilerReportHistoryService
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import com.gpudev.profiler.actions.compareNcuReport
import com.gpudev.profiler.actions.exportNcuComparison
import com.gpudev.profiler.actions.importNcuReport
import com.gpudev.profiler.actions.importNsysReport
import com.gpudev.profiler.actions.reopenRecentReport
import com.gpudev.profiler.model.ProfilerReportHistoryEntry
import java.awt.BorderLayout
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import com.gpudev.profiler.nav.MappedAssemblyNavigator

class ProfilerToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val service = ProfilerUiService.getInstance(project)
        val history = ProfilerReportHistoryService.getInstance(project)
        val recentReports = { history.entries() }
        val openRecent: (ProfilerReportHistoryEntry) -> Unit = { entry -> reopenRecentReport(project, entry) }
        val ncu = NcuReportPanel(
            onMetricSelected = { metric -> service.showMappedMetric(metric) },
            onImport = { importNcuReport(project) },
            onCompare = { compareNcuReport(project) },
            onHotLineSelected = { entry ->
                MappedAssemblyNavigator.openSourceAtLine(
                    project,
                    service.currentMappedNcuSourcePath(),
                    entry.sourceLine
                )
            },
            recentReports = recentReports,
            onRecentSelected = openRecent,
            onExportComparison = { result -> exportNcuComparison(project, result) }
        ).apply {
            showReport(service.currentNcu(), service.currentMappedNcuMetrics())
            showComparison(service.currentNcuComparison())
        }
        val nsys = NsysTimelinePanel(
            onKernelSelected = { event -> service.showKernelEvent(event) },
            onImport = { importNsysReport(project) },
            recentReports = recentReports,
            onRecentSelected = openRecent
        ).apply { showReport(service.currentNsys()) }
        val empty = JPanel(BorderLayout()).apply {
            add(JLabel("Import an NCU or NSYS report from the GPU Dev > Profiler menu.", JLabel.CENTER))
        }
        val tabs = JTabbedPane().apply {
            addTab("Overview", empty)
            addTab("Nsight Compute", ncu)
            addTab("Nsight Systems", nsys)
        }
        val listener: () -> Unit = {
            ncu.showReport(service.currentNcu(), service.currentMappedNcuMetrics())
            ncu.showComparison(service.currentNcuComparison())
            nsys.showReport(service.currentNsys())
            empty.removeAll()
            empty.add(JLabel(
                service.lastMessage() ?: "Import an NCU or NSYS report from the GPU Dev > Profiler menu.",
                JLabel.CENTER
            ))
            empty.revalidate()
            empty.repaint()
        }
        service.addListener(listener)
        Disposer.register(project, Disposable { service.removeListener(listener) })
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(tabs, "Profiler", false))
    }
}
