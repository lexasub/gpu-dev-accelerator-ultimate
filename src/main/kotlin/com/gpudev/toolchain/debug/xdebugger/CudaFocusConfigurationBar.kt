/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.gpudev.toolchain.debug.runconfig.CudaGdbRunConfiguration
import com.gpudev.toolchain.debug.runconfig.CudaGdbRunConfigurationType
import com.gpudev.toolchain.debug.runconfig.CudaGdbRunMode
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.impl.EditConfigurationsDialog
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JPanel

/**
 * The "Configuration:" row of the GPU CUDA Debug tool window.
 *
 * It makes the two steps explicit instead of telling the user to "create or select a configuration":
 * the combo lists every `CUDA GDB` configuration, **New…** opens the Run Manager on a fresh one, and
 * **Edit…** opens the full Run Manager. The selected configuration is also made the Run Manager
 * selection, so the standard Run menu and this panel agree.
 */
internal class CudaFocusConfigurationBar(
    private val project: Project,
    private val service: CudaFocusService
) : JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)) {

    private val configBox = ComboBox<CudaGdbRunConfiguration>()
    private val newButton = JButton("New…")
    private val editButton = JButton("Edit…")
    private var refreshing = false

    init {
        configBox.renderer = SimpleListCellRenderer.create<CudaGdbRunConfiguration>("") { labelFor(it) }
        configBox.addActionListener {
            if (!refreshing) service.select(selectedConfiguration())
        }
        newButton.margin = JBUI.insets(2, 8)
        newButton.toolTipText = "Create a CUDA GDB run configuration and choose the executable or attach PID"
        newButton.addActionListener { createConfiguration() }
        editButton.margin = JBUI.insets(2, 8)
        editButton.toolTipText = "Edit all run configurations in the Run Manager"
        editButton.addActionListener { editConfiguration() }
        add(JBLabel("Configuration:"))
        add(configBox)
        add(newButton)
        add(editButton)
        refresh(service.selectedConfiguration())
    }

    fun selectedConfiguration(): CudaGdbRunConfiguration? =
        configBox.selectedItem as? CudaGdbRunConfiguration

    fun isEmpty(): Boolean = configBox.itemCount == 0

    /** Re-reads the Run Manager list, keeping [preferred] (or the current selection) when possible. */
    fun refresh(preferred: CudaGdbRunConfiguration? = null) {
        refreshing = true
        try {
            val configurations = service.configurations()
            val current = preferred ?: selectedConfiguration()
            configBox.model = CollectionComboBoxModel(configurations)
            val target = current?.takeIf { it in configurations } ?: configurations.firstOrNull()
            if (target != null) configBox.selectedItem = target
        } finally {
            refreshing = false
        }
        editButton.isEnabled = selectedConfiguration() != null
    }

    fun ensureLoaded() {
        if (isEmpty()) refresh(service.selectedConfiguration())
    }

    /** Opens the Run Manager on a fresh CUDA GDB configuration and selects the result. */
    fun createConfiguration() {
        val before = service.configurations().toSet()
        val selectedBefore = selectedConfiguration()
        val type = ConfigurationTypeUtil.findConfigurationType(CudaGdbRunConfigurationType.ID)
        val factory = type?.configurationFactories?.firstOrNull()
        if (factory == null) {
            service.report("The CUDA GDB run configuration type is not registered in this IDE")
            return
        }
        EditConfigurationsDialog(project, factory).show()
        val after = service.configurations()
        val created = after.firstOrNull { it !in before }
        refresh(created ?: selectedBefore)
        created?.let(service::select)
    }

    /** Opens the full Run Manager dialog, then re-reads the configuration list. */
    private fun editConfiguration() {
        val selected = selectedConfiguration()
        EditConfigurationsDialog(project).show()
        refresh(selected)
    }

    private fun labelFor(configuration: CudaGdbRunConfiguration?): String {
        if (configuration == null) return ""
        val spec = configuration.toSpec()
        val target = when (spec.mode) {
            CudaGdbRunMode.ATTACH -> spec.pid.trim().takeIf { it.isNotEmpty() }
                ?.let { "attach PID $it" } ?: "attach (no PID)"
            CudaGdbRunMode.LAUNCH -> spec.executable.trim().takeIf { it.isNotEmpty() }
                ?.substringAfterLast('/')?.substringAfterLast('\\')
                ?.let { "launch $it" } ?: "launch (no executable)"
        }
        return "${configuration.name} — $target"
    }
}
