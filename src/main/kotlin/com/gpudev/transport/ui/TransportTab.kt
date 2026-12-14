/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.profiler.actions.importNsysReport
import com.gpudev.profiler.import.ImportedNsysReport
import com.gpudev.profiler.ui.ProfilerUiService
import com.gpudev.projectplugin.load.CommandTemplate
import com.gpudev.projectplugin.manifest.PluginManifest
import com.gpudev.projectplugin.load.PluginStatus
import com.gpudev.projectplugin.load.ProcessCommandRunner
import com.gpudev.projectplugin.load.ProjectPluginService
import com.gpudev.transport.model.NsysTransportBridge
import com.gpudev.transport.model.TransportParseResult
import com.gpudev.transport.model.TransportReportParser
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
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
        val log = actionButton(
            "Log file…",
            "Choose the transport log passed to the plugin's {log} placeholder"
        ) { chooseLog() }
        val load = actionButton(
            "Load JSON…",
            "Open the JSON written by the plugin's transport-report command"
        ) { loadJson() }
        val importNsys = actionButton(
            "Import NSYS…",
            "Import an Nsight Systems report so GPU bubbles can be derived"
        ) { importNsysReport(project) }
        val nsys = actionButton(
            "Refresh NSYS bubbles",
            "Recompute GPU busy/idle bubbles from the current NSYS report"
        ) { refreshNsys() }
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(attachButton)
            add(reloadButton)
            add(detachButton)
            add(runButton)
            add(log)
            add(load)
            add(importNsys)
            add(nsys)
            add(status)
        }
        val serviceUi = ProfilerUiService.getInstance(project)
        val listener: () -> Unit = { refreshNsys(silent = true) }
        serviceUi.addListener(listener)
        Disposer.register(project, Disposable { serviceUi.removeListener(listener) })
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

    private fun runBackground(message: String, task: () -> String) {
        if (!busy.compareAndSet(false, true)) return
        attachButton.isEnabled = false
        reloadButton.isEnabled = false
        detachButton.isEnabled = false
        runButton.isEnabled = false
        status.text = message
        val thread = Thread({
            var result = "Plugin operation failed"
            try {
                result = task()
            } catch (failure: Throwable) {
                result = "Plugin operation failed: ${failure.message ?: failure::class.java.name}"
            } finally {
                val completion = result
                SwingUtilities.invokeLater {
                    busy.set(false)
                    attachButton.isEnabled = true
                    reloadButton.isEnabled = true
                    detachButton.isEnabled = true
                    runButton.isEnabled = true
                    status.text = completion
                }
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

    private fun chooseLog() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor()
            .withTitle("Transport Log")
            .withDescription("Select the log file passed to the plugin's {log} placeholder")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        when (val checked = TransportLogInput.check(file.toNioPath())) {
            is TransportLogInput.Result.Ok -> {
                service.setLogFile(checked.path)
                status.text = "Log: ${checked.path}"
            }
            is TransportLogInput.Result.Failed -> status.text = "Cannot use log: ${checked.message}"
        }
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
        val logPath = service.logFile()
        val basePath = project.basePath?.let { Path.of(it) }
        val problem = preflightProblem(pluginStatus, logPath, basePath)
        if (problem != null) {
            status.text = problem
            return
        }
        val manifest = pluginStatus?.manifest ?: return
        val pluginDir = pluginStatus?.dir ?: return
        val projectPath = basePath ?: return
        runBackground("Running $TRANSPORT_COMMAND…") {
            when (val result = runner.run(pluginDir, manifest.commands, projectPath, logPath, TRANSPORT_COMMAND)) {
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

    /** Returns why transport-report cannot run now, or `null` when prerequisites are satisfied. */
    private fun preflightProblem(pluginStatus: PluginStatus?, logPath: Path?, basePath: Path?): String? {
        val manifest = pluginStatus?.manifest
        val command = manifest?.commands?.get(TRANSPORT_COMMAND)
        return when {
            pluginStatus == null -> "No plugin attached. Use Attach plugin… first."
            !pluginStatus.loaded -> "Plugin is not valid: ${statusSummary(pluginStatus)}"
            manifest == null -> "Plugin manifest is missing."
            command == null -> missingCommandMessageText(manifest)
            "log" in CommandTemplate.placeholders(command.argv) && logPath == null ->
                "Command '$TRANSPORT_COMMAND' reads a log file; choose one with Log file… first"
            basePath == null -> "Project base path is unavailable; cannot run transport-report."
            else -> null
        }
    }

    private fun loadJson() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("json")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        val path = file.toNioPath()
        val name = file.name
        runBackground("Loading $name…") {
            when (val read = readReportJson(path)) {
                is JsonRead.Failed -> {
                    SwingUtilities.invokeLater { panel.showEmpty(read.message) }
                    read.message
                }
                is JsonRead.Ok -> when (val result = TransportReportParser.parse(read.text)) {
                    is TransportParseResult.Ok -> {
                        SwingUtilities.invokeLater { panel.showReport(result.report) }
                        "Loaded $name (${result.report.requests.size} request(s))"
                    }
                    is TransportParseResult.Failed -> {
                        SwingUtilities.invokeLater {
                            panel.showEmpty(
                                "This file is not a transport report. Run the plugin's transport-report command."
                            )
                        }
                        "Not a transport report: ${result.message}"
                    }
                }
            }
        }
    }

    private fun refreshNsys(silent: Boolean = false) {
        val imported = nsysReport()
        if (imported == null) {
            panel.showNsysSummary(null)
            if (!silent) status.text = "No NSYS report loaded."
            return
        }
        val summary = NsysTransportBridge.summarize(imported.model)
        panel.showNsysSummary(summary)
        if (silent) return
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
    }
}

private const val MAX_REPORT_BYTES: Long = 4L * 1024L * 1024L

internal sealed interface JsonRead {
    data class Ok(val text: String) : JsonRead
    data class Failed(val message: String) : JsonRead
}

internal fun readReportJson(path: Path): JsonRead {
    val name = path.fileName?.toString() ?: path.toString()
    return try {
        when {
            !Files.isRegularFile(path) ->
                JsonRead.Failed("Cannot read $name: file is missing or not a regular file")
            else -> {
                val bytes = Files.newInputStream(path).use { input ->
                    input.readNBytes((MAX_REPORT_BYTES + 1).toInt())
                }
                if (bytes.size.toLong() > MAX_REPORT_BYTES) {
                    JsonRead.Failed("Cannot read $name: file is too large")
                } else {
                    JsonRead.Ok(String(bytes, Charsets.UTF_8))
                }
            }
        }
    } catch (failure: Exception) {
        JsonRead.Failed("Cannot read $name: ${failure.message}")
    }
}

private fun missingCommandMessageText(manifest: PluginManifest): String {
    val names = manifest.commands.keys.sorted().joinToString(", ")
    return if (names.isEmpty()) {
        "Plugin declares no commands (expected 'transport-report')."
    } else {
        "Plugin has no 'transport-report' command (available: $names)."
    }
}
