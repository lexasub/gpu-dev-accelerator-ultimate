/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.profiler.import.ImportedNsysReport
import com.gpudev.projectplugin.load.PluginStatus
import com.gpudev.projectplugin.load.ProcessCommandRunner
import com.gpudev.projectplugin.load.ProjectPluginService
import com.gpudev.transport.model.NsysTransportBridge
import com.gpudev.transport.model.TransportParseResult
import com.gpudev.transport.model.TransportReportParser
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Hosts the transport view inside the profiler tool window.
 *
 * It can attach a project plugin and run its `transport-report` command (producing a
 * [com.gpudev.transport.model.TransportReport]) or load a report JSON manually as a fallback.
 * The NSYS bubble section is fed from a real [ImportedNsysReport] via [nsysReport]; no GPU ranges
 * are invented from transport data.
 */
object TransportTab {
    private const val MAX_REPORT_BYTES: Long = 4L * 1024L * 1024L

    internal fun create(
        project: Project,
        nsysReport: () -> ImportedNsysReport? = { null }
    ): JComponent {
        val panel = TransportPanel()
        val status = JBLabel()
        val service = ProjectPluginService.getInstance(project)
        val runner = TransportReportRunner(runner = ProcessCommandRunner(), tempDirectory = TransportTempDirectory.SYSTEM)
        val busy = AtomicBoolean(false)

        lateinit var attach: JButton
        lateinit var reload: JButton
        lateinit var detach: JButton
        lateinit var run: JButton

        fun setBusy(value: Boolean, message: String? = null) {
            busy.set(value)
            attach.isEnabled = !value
            reload.isEnabled = !value
            detach.isEnabled = !value
            run.isEnabled = !value
            if (message != null) status.text = message
        }

        fun runBackground(message: String, task: () -> String) {
            if (!busy.compareAndSet(false, true)) return
            setBusy(true, message)
            val thread = Thread({
                val result = try {
                    task()
                } catch (failure: Exception) {
                    "Plugin operation failed: ${failure.message ?: failure::class.java.name}"
                }
                SwingUtilities.invokeLater {
                    setBusy(false)
                    status.text = result
                }
            }, "gpudev-transport-plugin")
            thread.isDaemon = true
            thread.start()
        }

        attach = JButton("Attach plugin…").apply {
            toolTipText = "Choose a plugin directory (folder containing plugin.json)"
            addActionListener {
                val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
                    .withTitle("Attach Project Plugin")
                    .withDescription("Select the plugin directory (contains plugin.json)")
                val dir = FileChooser.chooseFile(descriptor, project, null) ?: return@addActionListener
                val selected = dir.toNioPath()
                runBackground("Attaching plugin…") {
                    statusSummary(service.attach(selected))
                }
            }
        }
        reload = JButton("Reload").apply {
            toolTipText = "Re-read and re-validate the attached plugin"
            addActionListener {
                runBackground("Reloading plugin…") {
                    val pluginStatus = service.reload()
                    if (pluginStatus == null) "No plugin attached" else statusSummary(pluginStatus)
                }
            }
        }
        detach = JButton("Detach").apply {
            toolTipText = "Detach the plugin from this project"
            addActionListener {
                if (busy.get()) return@addActionListener
                service.detach()
                status.text = "No plugin attached"
            }
        }
        run = JButton("Run transport-report").apply {
            toolTipText = "Run the plugin's transport-report command and load its report"
            addActionListener {
                runTransportReport(project, service, runner, panel, status, ::runBackground)
            }
        }
        val load = JButton("Load JSON…").apply {
            toolTipText = "Open the JSON written by the plugin's transport-report command"
            addActionListener { loadJson(project, panel, status) }
        }
        val nsys = JButton("Refresh NSYS bubbles").apply {
            toolTipText = "Show GPU busy/idle bubbles derived from the current NSYS report"
            addActionListener { refreshNsys(nsysReport, panel, status) }
        }

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(attach)
            add(reload)
            add(detach)
            add(run)
            add(load)
            add(nsys)
            add(status)
        }

        val existing = service.status()
        if (existing != null) {
            showStatus(existing, status)
        } else if (service.pluginDir() != null) {
            runBackground("Loading attached plugin…") {
                val loaded = service.reload()
                if (loaded == null) "No plugin attached" else statusSummary(loaded)
            }
        } else {
            status.text = "No plugin attached"
        }

        return JPanel(BorderLayout()).apply {
            add(toolbar, BorderLayout.NORTH)
            add(panel.component, BorderLayout.CENTER)
        }
    }

    private fun runTransportReport(
        project: Project,
        service: ProjectPluginService,
        runner: TransportReportRunner,
        panel: TransportPanel,
        status: JBLabel,
        runBackground: (String, () -> String) -> Unit
    ) {
        val pluginStatus = service.status()
        if (pluginStatus == null) {
            status.text = "No plugin attached. Use Attach plugin… first."
            return
        }
        if (!pluginStatus.loaded) {
            status.text = "Plugin is not valid: ${statusSummary(pluginStatus)}"
            return
        }
        val manifest = pluginStatus.manifest ?: run {
            status.text = "Plugin manifest is missing."
            return
        }
        val command = manifest.commands[TRANSPORT_COMMAND]
        if (command == null) {
            val names = manifest.commands.keys.sorted().joinToString(", ")
            status.text = if (names.isEmpty()) {
                "Plugin declares no commands (expected '$TRANSPORT_COMMAND')."
            } else {
                "Plugin has no '$TRANSPORT_COMMAND' command (available: $names)."
            }
            return
        }
        val basePath = project.basePath?.let { Path.of(it) }
        if (basePath == null) {
            status.text = "Project base path is unavailable; cannot run transport-report."
            return
        }
        val pluginDir = pluginStatus.dir
        runBackground("Running $TRANSPORT_COMMAND…") {
            when (val result = runner.run(pluginDir, manifest.commands, basePath, TRANSPORT_COMMAND)) {
                is TransportRunResult.Ok -> {
                    SwingUtilities.invokeLater { panel.showReport(result.report) }
                    "Transport report loaded (${result.report.requests.size} request(s)) from $pluginDir"
                }
                is TransportRunResult.Failed -> {
                    SwingUtilities.invokeLater {
                        panel.showEmpty("Transport report command failed. ${result.message}")
                    }
                    result.message
                }
            }
        }
    }

    private fun loadJson(project: Project, panel: TransportPanel, status: JBLabel) {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("json")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        val path = file.toNioPath()
        val text = try {
            if (!Files.isRegularFile(path) || Files.size(path) > MAX_REPORT_BYTES) {
                status.text = "Cannot read ${file.name}: file is missing or too large"
                return
            }
            Files.readString(path)
        } catch (failure: Exception) {
            status.text = "Cannot read ${file.name}: ${failure.message}"
            return
        }
        when (val result = TransportReportParser.parse(text)) {
            is TransportParseResult.Ok -> {
                panel.showReport(result.report)
                status.text = "Loaded ${file.name} (${result.report.requests.size} request(s))"
            }
            is TransportParseResult.Failed -> {
                status.text = "Not a transport report: ${result.message}"
                panel.showEmpty("This file is not a transport report. Run the plugin's transport-report command.")
            }
        }
    }

    private fun refreshNsys(
        nsysReport: () -> ImportedNsysReport?,
        panel: TransportPanel,
        status: JBLabel
    ) {
        val imported = nsysReport()
        if (imported == null) {
            panel.showNsysSummary(null)
            status.text = "No NSYS report loaded."
            return
        }
        val summary = NsysTransportBridge.summarize(imported.model)
        panel.showNsysSummary(summary)
        status.text = if (summary.windowNs == null) {
            "NSYS report has no GPU work events; no bubbles to show."
        } else {
            "NSYS bubbles: busy ${formatMs(summary.gpuBusyMs)} ms, idle ${formatMs(summary.gpuGapMs)} ms"
        }
    }

    private fun showStatus(pluginStatus: PluginStatus?, status: JBLabel) {
        status.text = statusSummary(pluginStatus)
    }

    private fun statusSummary(pluginStatus: PluginStatus?): String {
        if (pluginStatus == null) return "No plugin attached"
        val manifest = pluginStatus.manifest
        val id = manifest?.id ?: "<no manifest>"
        val base = "Plugin $id @ ${pluginStatus.dir}"
        val report = pluginStatus.report
        return when {
            pluginStatus.loaded && report.warnings.isEmpty() -> "$base (valid)"
            pluginStatus.loaded -> {
                val first = report.warnings.first().message
                "$base (valid, ${report.warnings.size} warning(s): $first)"
            }
            else -> {
                val first = report.errors.firstOrNull()?.message ?: "validation failed"
                "$base (invalid, ${report.errors.size} error(s), ${report.warnings.size} warning(s): $first)"
            }
        }
    }

    private fun formatMs(value: Double): String = String.format(java.util.Locale.US, "%.3f", value)

    private const val TRANSPORT_COMMAND = "transport-report"
}
