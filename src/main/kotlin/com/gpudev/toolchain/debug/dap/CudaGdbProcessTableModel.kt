/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.hostkit.ui.FilterableTableModel

/**
 * Swing table model for the attach process picker.
 *
 * Holds the full snapshot and applies [CudaGdbProcessList.matches] for the search field and the
 * "GPU processes only" toggle, so the visible rows and the selection mapping stay trivial.
 * Row bookkeeping itself lives in [FilterableTableModel].
 */
internal class CudaGdbProcessTableModel(private val allProcesses: List<CudaGdbProcess>) :
    FilterableTableModel<CudaGdbProcess>(allProcesses) {

    private var gpuOnly: Boolean = allProcesses.any { it.gpu }

    init {
        // The toggle starts checked when the snapshot has GPU processes, so the first render must
        // already be filtered.
        refresh()
    }

    val isGpuOnly: Boolean get() = gpuOnly
    val hasGpuProcesses: Boolean get() = allProcesses.any { it.gpu }

    fun setGpuOnly(value: Boolean) {
        if (value == gpuOnly) return
        gpuOnly = value
        refresh()
    }

    override fun matches(item: CudaGdbProcess, query: String): Boolean =
        CudaGdbProcessList.matches(item, query, gpuOnly)

    override fun getColumnCount(): Int = COLUMNS.size

    override fun getColumnName(column: Int): String = COLUMNS[column]

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any? {
        val process = visibleRows[rowIndex]
        return when (columnIndex) {
            COLUMN_PID -> process.pid
            COLUMN_NAME -> process.name.ifBlank { "?" }
            // Keep null: a process without GPU memory must render as an empty cell, and tests
            // distinguish "unknown memory" from an empty string.
            COLUMN_MEMORY -> process.usedMemory
            else -> process.commandLine.orEmpty()
        }
    }

    private companion object {
        val COLUMNS = listOf("PID", "Process", "GPU memory", "Command line")
        const val COLUMN_PID = 0
        const val COLUMN_NAME = 1
        const val COLUMN_MEMORY = 2
    }
}
