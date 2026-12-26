package com.gpudev.profiler.ui

import com.gpudev.profiler.ncu.NcuReportPanel
import com.gpudev.profiler.nsys.NsysTimelinePanel
import com.gpudev.profiler.ui.ProfilerReportHistoryService
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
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
import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.core.HotLineEntry
import com.gpudev.profiler.core.MappedProfilerMetric
import java.awt.BorderLayout
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import com.gpudev.profiler.nav.MappedAssemblyNavigator
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.session.ProfileInIdeAction
import com.gpudev.projectplugin.load.ProjectPluginService
import com.gpudev.transport.ui.TransportTab
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JMenuItem
import javax.swing.JPopupMenu

class ProfilerToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val service = ProfilerUiService.getInstance(project)
        val history = ProfilerReportHistoryService.getInstance(project)
        val recentReports = { history.entries() }
        val openRecent: (ProfilerReportHistoryEntry) -> Unit = { entry -> reopenRecentReport(project, entry) }
        val ncu = NcuReportPanel(
            onMetricSelected = { metric -> selectMetric(project, service, metric) },
            onCompare = { compareNcuReport(project) },
            onHotLineSelected = { entry -> selectHotLine(project, service, entry) },
            recentReports = recentReports,
            onRecentSelected = openRecent,
            onExportComparison = { result -> exportNcuComparison(project, result) }
        ).apply {
            showReport(service.currentNcu(), service.currentMappedNcuMetrics())
            showComparison(service.currentNcuComparison())
        }
        val nsys = NsysTimelinePanel(
            onKernelSelected = { event -> selectKernel(project, service, event) },
            recentReports = recentReports,
            onRecentSelected = openRecent
        ).apply { showReport(service.currentNsys()) }
        val empty = JPanel(BorderLayout()).apply {
            add(JLabel(NO_REPORT_TEXT, JLabel.CENTER))
        }
        val tabs = JTabbedPane().apply {
            addTab("Overview", empty)
            addTab("Nsight Compute", ncu)
            addTab("Nsight Systems", nsys)
            addTab("KV Transport", TransportTab.create(project) { service.currentNsys() })
        }
        val toolbar = createToolbar(project)
        val listener: () -> Unit = {
            ncu.showReport(service.currentNcu(), service.currentMappedNcuMetrics())
            ncu.showComparison(service.currentNcuComparison())
            nsys.showReport(service.currentNsys())
            empty.removeAll()
            empty.add(JLabel(service.lastMessage() ?: NO_REPORT_TEXT, JLabel.CENTER))
            empty.revalidate()
            empty.repaint()
        }
        service.addListener(listener)
        Disposer.register(project, Disposable { service.removeListener(listener) })
        val root = JPanel(BorderLayout()).apply {
            add(toolbar, BorderLayout.NORTH)
            add(tabs, BorderLayout.CENTER)
        }
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(root, "Profiler", false))
    }

    private fun selectMetric(project: Project, service: ProfilerUiService, metric: MappedProfilerMetric) {
        service.showMappedMetric(metric)
        if (service.currentMappedNcuSourcePath() == null) {
            MappedAssemblyNavigator.openKernelSource(
                project,
                metric.metric.kernelName,
                sourceLine = metric.sourceLine
            )
        }
    }

    private fun selectHotLine(project: Project, service: ProfilerUiService, entry: HotLineEntry) {
        val mappedPath = service.currentMappedNcuSourcePath()
        if (mappedPath != null) {
            MappedAssemblyNavigator.openSourceAtLine(project, mappedPath, entry.sourceLine)
        } else {
            MappedAssemblyNavigator.openKernelSource(
                project,
                entry.kernels.firstOrNull(),
                sourceLine = entry.sourceLine
            )
        }
    }

    private fun selectKernel(project: Project, service: ProfilerUiService, event: NsysEvent) {
        service.showKernelEvent(event)
        if (event.kind == NsysEventKind.KERNEL) {
            MappedAssemblyNavigator.openKernelSource(project, event.name)
        }
    }

    private fun createToolbar(project: Project): JPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
        add(JButton("Plugin ▾").apply {
            toolTipText = "Attach, reload, or detach the project plugin"
            addActionListener {
                val service = ProjectPluginService.getInstance(project)
                val menu = JPopupMenu()
                menu.add(JMenuItem("Attach plugin…").apply {
                    addActionListener {
                        val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
                            .withTitle("Attach Project Plugin")
                            .withDescription("Select the plugin directory (contains plugin.json)")
                        val dir = FileChooser.chooseFile(descriptor, project, null) ?: return@addActionListener
                        runPluginAction("attach", { service.attach(dir.toNioPath()) })
                    }
                })
                menu.add(JMenuItem("Reload").apply {
                    addActionListener { runPluginAction("reload", { service.reload() }) }
                })
                menu.add(JMenuItem("Detach").apply {
                    addActionListener { runPluginAction("detach", { service.detach() }) }
                })
                menu.show(this, 0, height)
            }
        })
        add(JButton("Profile from IDE…").apply {
            toolTipText = "Run Nsight Compute or Nsight Systems on a program and import the report"
            addActionListener { ProfileInIdeAction().profile(project) }
        })
        add(JButton("Import NCU…").apply {
            toolTipText = "Import an existing .ncu-rep report"
            addActionListener { importNcuReport(project) }
        })
        add(JButton("Import NSYS…").apply {
            toolTipText = "Import an existing .nsys-rep report"
            addActionListener { importNsysReport(project) }
        })
    }

    private fun runPluginAction(action: String, task: () -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            runCatching(task).onFailure { error ->
                LOG.warn("Project plugin action '$action' failed", error)
            }
        }
    }

    private companion object {
        const val NO_REPORT_TEXT =
            "No report loaded. Click Profile from IDE… to run a profiler, or Import NCU…/Import NSYS… " +
                "for an existing report."
        val LOG: Logger = Logger.getInstance(ProfilerToolWindowFactory::class.java)
    }
}
