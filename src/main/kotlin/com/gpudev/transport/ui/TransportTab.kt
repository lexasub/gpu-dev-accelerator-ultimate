/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.profiler.import.ImportedNsysReport
import com.gpudev.profiler.ui.installDiagnosticBehavior
import com.gpudev.profiler.ui.ProfilerUiService
import com.gpudev.projectplugin.command.PluginCommandRunResult
import com.gpudev.projectplugin.command.PluginCommandRunner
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
import javax.swing.JComboBox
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
    private val commandRunner = PluginCommandRunner(ProcessCommandRunner())
    private val captureFlow = CaptureReportFlow(commandRunner, runner)
    private val panel = TransportPanel()
    private val status = JBLabel().apply { installDiagnosticBehavior(this) }
    private val busy = AtomicBoolean(false)
    private val commandSelector = JComboBox<String>().apply {
        toolTipText = "Commands declared by the attached plugin"
        prototypeDisplayValue = "Commands…"
    }
    private val syncCommands: () -> Unit = {
        val selected = commandSelector.selectedItem as? String
        val names = service.status()?.manifest?.commands?.keys?.sorted().orEmpty()
        commandSelector.removeAllItems()
        names.forEach { commandSelector.addItem(it) }
        when {
            selected != null && selected in names -> commandSelector.selectedItem = selected
            names.isNotEmpty() -> commandSelector.selectedIndex = 0
        }
    }

    private val runButton = actionButton(
        "Run transport-report",
        "Run the plugin's transport-report command and load its report"
    ) { runTransportReport() }
    private val captureButton = actionButton(
        "Capture & report",
        "Run the plugin's capture command to produce a log, then run transport-report"
    ) { captureAndReport() }
    private val runCommandButton = actionButton(
        "Run command",
        "Run the selected plugin command and show its exit code and output summary"
    ) {
        val commandName = commandSelector.selectedItem as? String
        val pluginStatus = service.status()
        val logPath = service.logFile()
        val basePath = project.basePath?.let { Path.of(it) }
        val problem = if (commandName == null) {
            "No command selected. Choose a command first."
        } else {
            preflightProblem(commandName, pluginStatus, logPath, basePath)
        }
        if (problem != null) {
            status.text = problem
        } else if (commandName != null) {
            val manifest = pluginStatus?.manifest
            val pluginDir = pluginStatus?.dir
            if (manifest != null && pluginDir != null) {
                basePath?.let { projectPath ->
                    val command = manifest.commands[commandName]
                    if (command != null) {
                        runBackground("Running $commandName…") {
                            when (val result = commandRunner.run(pluginDir, commandName, command, projectPath, logPath)) {
                                is PluginCommandRunResult.Ok -> {
                                    val summarize: (String) -> String = { text ->
                                        val flat = text.trim().replace(Regex("\\s+"), " ")
                                        when {
                                            flat.isEmpty() -> "<empty>"
                                            flat.length > 200 -> flat.take(200) + "..."
                                            else -> flat
                                        }
                                    }
                                    "Ran $commandName (exit ${result.exitCode}); " +
                                        "stdout: ${summarize(result.stdout)}; stderr: ${summarize(result.stderr)}"
                                }
                                is PluginCommandRunResult.Failed -> result.message
                            }
                        }
                    }
                }
            }
        }
    }

    fun component(): JComponent {
        val log = actionButton(
            "Log file…",
            "Choose the transport log passed to the plugin's {log} placeholder"
        ) { chooseLog() }
        val load = actionButton(
            "Load JSON…",
            "Open the JSON written by the plugin's transport-report command"
        ) { loadJson() }
        val nsys = actionButton(
            "Refresh NSYS bubbles",
            "Recompute GPU busy/idle bubbles from the current NSYS report"
        ) { refreshNsys() }
        val commandsLabel = JBLabel("Commands:")
        val mainRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(runButton)
            add(captureButton)
            add(log)
            add(load)
        }
        val secondRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(nsys)
            add(commandsLabel)
            add(commandSelector)
            add(runCommandButton)
        }
        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(status)
        }
        val toolbar = JPanel().apply {
            layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
            add(mainRow)
            add(secondRow)
            add(statusRow)
        }
        val serviceUi = ProfilerUiService.getInstance(project)
        val listener: () -> Unit = { refreshNsys(silent = true) }
        serviceUi.addListener(listener)
        Disposer.register(project, Disposable { serviceUi.removeListener(listener) })
        service.addChangeListener(project) {
            SwingUtilities.invokeLater { refreshFromService() }
        }
        syncCommands()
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
        runButton.isEnabled = false
        captureButton.isEnabled = false
        commandSelector.isEnabled = false
        runCommandButton.isEnabled = false
        status.text = message
        val thread = Thread({
            var result = "Cannot complete plugin operation"
            try {
                result = task()
            } catch (failure: Throwable) {
                result = "Cannot complete plugin operation: ${failure.message ?: failure::class.java.name}"
            } finally {
                val completion = result
                SwingUtilities.invokeLater {
                    busy.set(false)
                    runButton.isEnabled = true
                    captureButton.isEnabled = true
                    commandSelector.isEnabled = true
                    runCommandButton.isEnabled = true
                    syncCommands()
                    status.text = completion
                }
            }
        }, "gpudev-transport-plugin")
        thread.isDaemon = true
        thread.start()
    }

    private fun restoreOnOpen() {
        refreshFromService()
        if (service.status() == null && service.pluginDir() != null) {
            runBackground("Loading attached plugin…") {
                val loaded = service.reload()
                if (loaded == null) {
                    "No plugin attached"
                } else {
                    statusSummary(loaded) + logSuffix()
                }
            }
        }
    }

    private fun refreshFromService() {
        val current = service.status()
        syncCommands()
        if (current == null) {
            panel.showEmpty("No plugin attached. Attach a plugin from Plugin ▾ to run transport-report.")
            status.text = "No plugin attached" + logSuffix()
        } else {
            status.text = statusSummary(current) + logSuffix()
        }
    }

    private fun logSuffix(): String {
        val name = service.logFile()?.fileName?.toString() ?: return ""
        return " · log: $name"
    }

    private fun chooseLog() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor()
            .withTitle("Transport Log")
            .withDescription("Select the log file passed to the plugin's {log} placeholder")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        when (val checked = TransportLogInput.check(file.toNioPath())) {
            is TransportLogInput.Result.Ok -> {
                service.setLogFile(checked.path)
                val name = checked.path.fileName?.toString() ?: checked.path.toString()
                status.text = "Loaded: log $name"
            }
            is TransportLogInput.Result.Failed -> {
                status.text = "Cannot use log: ${checked.message}"
            }
        }
    }

    private fun runTransportReport() {
        val pluginStatus = service.status()
        val logPath = service.logFile()
        val basePath = project.basePath?.let { Path.of(it) }
        val problem = preflightProblem(TRANSPORT_COMMAND, pluginStatus, logPath, basePath)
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
                    "Loaded: transport report from ${manifest.id} " +
                        "(${result.report.requests.size} request(s))"
                }
                is TransportRunResult.Failed -> {
                    SwingUtilities.invokeLater {
                        panel.showEmpty("Cannot run $TRANSPORT_COMMAND: ${result.message}")
                    }
                    "Cannot run $TRANSPORT_COMMAND: ${result.message}"
                }
            }
        }
    }

    private fun captureAndReport() {
        val pluginStatus = service.status()
        val basePath = project.basePath?.let { Path.of(it) }
        val problem = preflightProblem(CaptureReportFlow.CAPTURE_COMMAND, pluginStatus, null, basePath)
        if (problem != null) {
            status.text = problem
            return
        }
        val manifest = pluginStatus?.manifest ?: return
        val pluginDir = pluginStatus.dir ?: return
        val projectPath = basePath ?: return
        runBackground("Running ${CaptureReportFlow.CAPTURE_COMMAND}…") {
            when (val result = captureFlow.run(pluginDir, manifest, projectPath, service.logFile())) {
                is CaptureReportResult.Failed -> result.message
                is CaptureReportResult.Ok -> {
                    service.setLogFile(result.logFile)
                    SwingUtilities.invokeLater { panel.showReport(result.report) }
                    "Loaded: capture + transport report (${result.report.requests.size} request(s))"
                }
            }
        }
    }

    /** Returns why [commandName] cannot run now, or `null` when prerequisites are satisfied. */
    private fun preflightProblem(
        commandName: String,
        pluginStatus: PluginStatus?,
        logPath: Path?,
        basePath: Path?
    ): String? {
        val manifest = pluginStatus?.manifest
        val command = manifest?.commands?.get(commandName)
        return when {
            pluginStatus == null -> "No plugin attached. Use Attach plugin… first."
            !pluginStatus.loaded -> "Cannot run $commandName: plugin is not valid — ${statusSummary(pluginStatus)}"
            manifest == null -> "Cannot run $commandName: plugin manifest is missing."
            command == null -> missingCommandMessageText(manifest, commandName)
            "log" in CommandTemplate.placeholders(command.argv) && logPath == null ->
                "Cannot run $commandName: it needs a log file. Choose one with Log file… first"
            basePath == null -> "Cannot run $commandName: project base path is unavailable."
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
                        "Loaded: $name (${result.report.requests.size} request(s))"
                    }
                    is TransportParseResult.Failed -> {
                        SwingUtilities.invokeLater {
                            panel.showEmpty(
                                "No transport report found in this file. " +
                                    "Run the plugin's transport-report command."
                            )
                        }
                        "Cannot load report: not a transport report (${result.message})"
                    }
                }
            }
        }
    }

    private fun refreshNsys(silent: Boolean = false) {
        val imported = nsysReport()
        if (imported == null) {
            panel.showNsysSummary(null)
            if (!silent) status.text = "No NSYS report loaded. Use Import NSYS… in the header first."
            return
        }
        val summary = NsysTransportBridge.summarize(imported.model)
        panel.showNsysSummary(summary)
        if (silent) return
        status.text = if (summary.windowNs == null) {
            "No NSYS GPU work events found; no bubbles to show."
        } else {
            "Loaded: NSYS bubbles (busy ${"%.3f".format(java.util.Locale.US, summary.gpuBusyMs)} ms, " +
                "idle ${"%.3f".format(java.util.Locale.US, summary.gpuGapMs)} ms)"
        }
    }

    private fun statusSummary(pluginStatus: PluginStatus?): String {
        if (pluginStatus == null) return "No plugin attached"
        val manifest = pluginStatus.manifest
        val id = manifest?.id ?: "<no manifest>"
        val dirName = pluginStatus.dir.fileName?.toString() ?: pluginStatus.dir.toString()
        val base = "Plugin: $id @ $dirName"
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

private fun missingCommandMessageText(manifest: PluginManifest, commandName: String): String {
    val names = manifest.commands.keys.sorted().joinToString(", ")
    return if (names.isEmpty()) {
        "No commands declared (expected '$commandName')."
    } else {
        "No '$commandName' command declared (available: $names)."
    }
}
