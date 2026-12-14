/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.profiler.import.ImportedNsysReport
import com.gpudev.projectplugin.manifest.PluginManifest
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
    internal fun create(
        project: Project,
        nsysReport: () -> ImportedNsysReport? = { null }
    ): JComponent = TransportTabController(project, nsysReport).component()
}

private class TransportTabController(
    private val project: Project,
    private val nsysReport: () -> ImportedNsysReport?
) {
    private val service = ProjectPluginService.getInstance(project)
    private val runner = TransportReportRunner(
        runner = ProcessCommandRunner(),
        tempDirectory = TransportTempDirectory.SYSTEM
    )
    private val panel = TransportPanel()
    private val status = JBLabel()
    private val busy = AtomicBoolean(false)

    private val attachButton = actionButton(
        "Attach plugin…",
        "Choose a plugin directory (folder containing plugin.json)"
    ) { chooseAndAttach() }
    private val reloadButton = actionButton(
        "Reload",
        "Re-read and re-validate the attached plugin"
    ) { reloadPlugin() }
    private val detachButton = actionButton(
        "Detach",
        "Detach the plugin from this project"
    ) { detachPlugin() }
    private val runButton = actionButton(
        "Run transport-report",
        "Run the plugin's transport-report command and load its report"
    ) { runTransportReport() }

    fun component(): JComponent {
        val load = actionButton(
            "Load JSON…",
            "Open the JSON written by the plugin's transport-report command"
        ) { loadJson() }
        val nsys = actionButton(
            "Refresh NSYS bubbles",
            "Show GPU busy/idle bubbles derived from the current NSYS report"
        ) { refreshNsys() }
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(attachButton)
            add(reloadButton)
            add(detachButton)
            add(runButton)
            add(load)
            add(nsys)
            add(status)
        }
        restoreOnOpen()
        return JPanel(BorderLayout()).apply {
            add(toolbar, BorderLayout.NORTH)
            add(panel.component, BorderLayout.CENTER)
        }
    }

    private fun actionButton(label: String, tooltip: String, action: () -> Unit): JButton =
        JButton(label).apply {
            toolTipText = tooltip
            addActionListener { action() }
        }

    private fun setBusy(value: Boolean) {
        busy.set(value)
        attachButton.isEnabled = !value
        reloadButton.isEnabled = !value
        detachButton.isEnabled = !value
        runButton.isEnabled = !value
    }

    private fun runBackground(message: String, task: () -> String) {
        if (!busy.compareAndSet(false, true)) return
        setBusy(true)
        status.text = message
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

    private fun restoreOnOpen() {
        val existing = service.status()
        when {
            existing != null -> status.text = statusSummary(existing)
            service.pluginDir() != null -> runBackground("Loading attached plugin…") {
                val loaded = service.reload()
                if (loaded == null) "No plugin attached" else statusSummary(loaded)
            }
            else -> status.text = "No plugin attached"
        }
    }

    private fun chooseAndAttach() {
        val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
            .withTitle("Attach Project Plugin")
            .withDescription("Select the plugin directory (contains plugin.json)")
        val dir = FileChooser.chooseFile(descriptor, project, null) ?: return
        val selected = dir.toNioPath()
        runBackground("Attaching plugin…") { statusSummary(service.attach(selected)) }
    }

    private fun reloadPlugin() {
        runBackground("Reloading plugin…") {
            val pluginStatus = service.reload()
            if (pluginStatus == null) "No plugin attached" else statusSummary(pluginStatus)
        }
    }

    private fun detachPlugin() {
        if (busy.get()) return
        service.detach()
        status.text = "No plugin attached"
    }

    private fun runTransportReport() {
        val pluginStatus = service.status()
        if (pluginStatus == null) {
            status.text = "No plugin attached. Use Attach plugin… first."
            return
        }
        if (!pluginStatus.loaded) {
            status.text = "Plugin is not valid: ${statusSummary(pluginStatus)}"
            return
        }
        val manifest = pluginStatus.manifest
        if (manifest == null) {
            status.text = "Plugin manifest is missing."
            return
        }
        if (TRANSPORT_COMMAND !in manifest.commands) {
            status.text = missingCommandMessage(manifest)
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

    private fun missingCommandMessage(manifest: PluginManifest): String {
        val names = manifest.commands.keys.sorted().joinToString(", ")
        return if (names.isEmpty()) {
            "Plugin declares no commands (expected '$TRANSPORT_COMMAND')."
        } else {
            "Plugin has no '$TRANSPORT_COMMAND' command (available: $names)."
        }
    }

    private fun loadJson() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("json")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        val text = readJson(file.toNioPath()) ?: return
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

    private fun readJson(path: Path): String? {
        val name = path.fileName?.toString() ?: path.toString()
        return try {
            if (!Files.isRegularFile(path)) {
                status.text = "Cannot read $name: file is missing or not a regular file"
                return null
            }
            val bytes = Files.newInputStream(path).use { input ->
                input.readNBytes((MAX_REPORT_BYTES + 1).toInt())
            }
            if (bytes.size.toLong() > MAX_REPORT_BYTES) {
                status.text = "Cannot read $name: file is too large"
                return null
            }
            String(bytes, Charsets.UTF_8)
        } catch (failure: Exception) {
            status.text = "Cannot read $name: ${failure.message}"
            null
        }
    }

    private fun refreshNsys() {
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
            "NSYS bubbles: busy ${"%.3f".format(java.util.Locale.US, summary.gpuBusyMs)} ms, " +
                "idle ${"%.3f".format(java.util.Locale.US, summary.gpuGapMs)} ms"
        }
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

    private companion object {
        const val TRANSPORT_COMMAND = "transport-report"
        const val MAX_REPORT_BYTES: Long = 4L * 1024L * 1024L
    }
}
