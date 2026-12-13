/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent

/**
 * Modal picker over a [CudaGdbProcessDiscovery.Snapshot].
 *
 * Selecting a row returns its PID to the caller; the "Copy DAP Attach JSON" action copies the
 * equivalent LSP4IJ/CLion `attach` arguments (`{"pid":N}`) so the same list also prefills the DAP
 * flow, which is configured as JSON rather than through this editor.
 */
internal class CudaGdbProcessPickerDialog(
    project: Project?,
    private val snapshot: CudaGdbProcessDiscovery.Snapshot
) : DialogWrapper(project, true) {

    private val model = CudaGdbProcessTableModel(snapshot.processes)
    private val table = JBTable(model)
    private val filterField = JBTextField()
    private val gpuOnlyBox = JBCheckBox("GPU processes only", model.isGpuOnly)
    private val hintLabel = JBLabel()
    private val statusLabel = JBLabel()

    var selectedProcess: CudaGdbProcess? = null
        private set

    private val copyAttachJsonAction = object : DialogWrapperAction("Copy DAP Attach JSON") {
        override fun doAction(e: ActionEvent) {
            val process = currentSelection() ?: return
            val json = CudaGdbProcessList.attachJson(process.pid)
            CopyPasteManager.getInstance().setContents(StringSelection(json))
            updateStatus("Copied $json for the DAP attach configuration")
        }
    }

    init {
        title = "Select Process to Attach"
        configureTable()
        configureFilter()

        hintLabel.text = buildHint()
        selectFirstRow()
        updateStatus()
        init()
    }

    override fun createCenterPanel(): JComponent {
        val searchRow = JPanel(BorderLayout(8, 0)).apply {
            add(filterField, BorderLayout.CENTER)
            add(gpuOnlyBox, BorderLayout.EAST)
        }
        val header = JPanel(BorderLayout(0, 6)).apply {
            add(hintLabel, BorderLayout.NORTH)
            add(searchRow, BorderLayout.SOUTH)
        }
        return JPanel(BorderLayout(0, 6)).apply {
            add(header, BorderLayout.NORTH)
            add(JBScrollPane(table), BorderLayout.CENTER)
            add(statusLabel, BorderLayout.SOUTH)
            preferredSize = Dimension(920, 380)
        }
    }

    override fun getPreferredFocusedComponent(): JComponent = filterField

    override fun doOKAction() {
        val process = currentSelection()
        if (process == null) {
            Messages.showInfoMessage(table, "Select a process first.", title)
            return
        }
        selectedProcess = process
        super.doOKAction()
    }

    override fun createActions(): Array<Action> = arrayOf(okAction, copyAttachJsonAction, cancelAction)

    private fun configureTable() {
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.emptyText.text = "No process matches the filter"
        table.columnModel.getColumn(0).preferredWidth = 90
        table.columnModel.getColumn(1).preferredWidth = 220
        table.columnModel.getColumn(2).preferredWidth = 110
        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount == 2) doOKAction()
            }
        })
    }

    private fun configureFilter() {
        filterField.emptyText.text = "Filter by PID, name or command line"
        filterField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(event: DocumentEvent) {
                model.setQuery(filterField.text)
                selectFirstRow()
            }
        })
        gpuOnlyBox.isEnabled = model.hasGpuProcesses
        gpuOnlyBox.addActionListener {
            model.setGpuOnly(gpuOnlyBox.isSelected)
            selectFirstRow()
        }
    }

    private fun currentSelection(): CudaGdbProcess? {
        val row = table.selectedRow
        return if (row < 0) null else model.processAt(row)
    }

    private fun selectFirstRow() {
        if (model.rowCount > 0) {
            table.selectionModel.setSelectionInterval(0, 0)
        }
        updateStatus()
    }

    private fun updateStatus(prefix: String? = null) {
        statusLabel.text = prefix ?: buildString {
            append(snapshot.gpuProcesses.size)
            append(" GPU process(es) of ")
            append(snapshot.processes.size)
            append(" listed on ")
            append(snapshot.targetLabel)
        }
    }

    private fun buildHint(): String {
        val text = if (snapshot.gpuProcesses.isEmpty()) {
            "No process currently holds a CUDA context on ${snapshot.targetLabel}; all processes are listed."
        } else {
            "Select the CUDA process cuda-gdb should attach to on ${snapshot.targetLabel}."
        }
        val warnings = snapshot.warnings.joinToString(" ")
        return if (warnings.isEmpty()) text else "$text $warnings"
    }
}
