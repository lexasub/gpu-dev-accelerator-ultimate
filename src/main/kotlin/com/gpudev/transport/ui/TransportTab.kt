/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.transport.model.TransportParseResult
import com.gpudev.transport.model.TransportReportParser
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Hosts the transport view inside the profiler tool window: a `Load report…` button, a status line
 * and the read-only [TransportPanel]. The report is the JSON produced by a project plugin's
 * `transport-report` command, so nothing here knows about any specific engine.
 */
object TransportTab {
    fun create(project: Project): JComponent {
        val panel = TransportPanel()
        val status = JBLabel()
        val load = JButton("Load report…").apply {
            toolTipText = "Open the JSON written by the plugin's transport-report command"
            addActionListener { load(project, panel, status) }
        }
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            add(load)
            add(status)
        }
        return JPanel(BorderLayout()).apply {
            add(toolbar, BorderLayout.NORTH)
            add(panel.component, BorderLayout.CENTER)
        }
    }

    private fun load(project: Project, panel: TransportPanel, status: JBLabel) {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("json")
        val file = FileChooser.chooseFile(descriptor, project, null) ?: return
        val text = try {
            Files.readString(file.toNioPath())
        } catch (failure: Exception) {
            status.text = "Cannot read ${file.name}: ${failure.message}"
            return
        }
        when (val result = TransportReportParser.parse(text)) {
            is TransportParseResult.Ok -> {
                panel.showReport(result.report)
                status.text = "loaded ${file.name}"
            }
            is TransportParseResult.Failed -> {
                status.text = "Not a transport report: ${result.message}"
                panel.showEmpty("This file is not a transport report. Run the plugin's transport-report command.")
            }
        }
    }
}
