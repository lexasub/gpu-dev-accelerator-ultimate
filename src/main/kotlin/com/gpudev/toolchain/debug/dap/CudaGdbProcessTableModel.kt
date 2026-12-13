/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import javax.swing.table.AbstractTableModel

/**
 * Swing table model for the attach process picker.
 *
 * Holds the full snapshot and applies [CudaGdbProcessList.filter] for the search field and the
 * "GPU processes only" toggle, so the visible rows and the selection mapping stay trivial.
 */
internal class CudaGdbProcessTableModel(private val allProcesses: List<CudaGdbProcess>) :
    AbstractTableModel() {

    private var query: String = ""
    private var gpuOnly: Boolean = allProcesses.any { it.gpu }
    private var rows: List<CudaGdbProcess> = filteredRows()

    val isGpuOnly: Boolean get() = gpuOnly
    val hasGpuProcesses: Boolean get() = allProcesses.any { it.gpu }

    fun setQuery(value: String) {
        if (value == query) return
        query = value
        refresh()
    }

    fun setGpuOnly(value: Boolean) {
        if (value == gpuOnly) return
        gpuOnly = value
        refresh()
    }

    fun processAt(row: Int): CudaGdbProcess? = rows.getOrNull(row)

    override fun getRowCount(): Int = rows.size

    override fun getColumnCount(): Int = COLUMNS.size

    override fun getColumnName(column: Int): String = COLUMNS[column]

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any? {
        val process = rows[rowIndex]
        return when (columnIndex) {
            COLUMN_PID -> process.pid
            COLUMN_NAME -> process.name.ifBlank { "?" }
            // Keep null: a process without GPU memory must render as an empty cell, and tests
            // distinguish "unknown memory" from an empty string.
            COLUMN_MEMORY -> process.usedMemory
            else -> process.commandLine.orEmpty()
        }
    }

    private fun refresh() {
        rows = filteredRows()
        fireTableDataChanged()
    }

    private fun filteredRows(): List<CudaGdbProcess> =
        CudaGdbProcessList.filter(allProcesses, query, gpuOnly)

    private companion object {
        val COLUMNS = listOf("PID", "Process", "GPU memory", "Command line")
        const val COLUMN_PID = 0
        const val COLUMN_NAME = 1
        const val COLUMN_MEMORY = 2
    }
}
