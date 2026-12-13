/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.MouseEvent
import java.time.format.DateTimeFormatter
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.table.AbstractTableModel

/**
 * Lists the profiling runs found below `.gpudev/profiler` and lets the user tick the ones to
 * delete. Runs that cannot be removed safely are shown but stay unticked and unclickable, with the
 * reason in a tooltip and in the note below the table. The dialog itself never touches the
 * filesystem; the action owns scanning, confirmation and deletion.
 */
class ProfilerCleanupDialog(
    project: Project?,
    private val scan: ProfilerRunScan
) : DialogWrapper(project) {

    private val model = RunTableModel(scan.runs)
    private val table = RunTable(model)
    private val summary = JBLabel()
    private val notes = JBLabel().apply { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }

    init {
        title = "Clean Up Profiling Runs"
        init()
        model.addTableModelListener { updateSummary() }
        updateSummary()
    }

    /** Runs ticked in the table; empty when the dialog was cancelled. */
    val selectedRuns: List<ProfilerRunDirectory>
        get() = model.selectedRuns()

    override fun createCenterPanel(): JComponent {
        val header = JBLabel(
            "<html>Runs below <code>${scan.root}</code>. Deleting a run removes exactly the " +
                "selected directories and their reports.</html>"
        )
        table.rowHeight = JBUI.scale(22)
        table.columnModel.getColumn(0).preferredWidth = JBUI.scale(52)
        table.columnModel.getColumn(1).preferredWidth = JBUI.scale(230)
        table.columnModel.getColumn(2).preferredWidth = JBUI.scale(170)
        table.columnModel.getColumn(3).preferredWidth = JBUI.scale(160)
        table.columnModel.getColumn(4).preferredWidth = JBUI.scale(90)
        table.columnModel.getColumn(5).preferredWidth = JBUI.scale(60)
        notes.text = lockedNote()
        notes.isVisible = notes.text.isNotBlank()

        val south = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.emptyTop(6)
            add(summary, BorderLayout.NORTH)
            add(notes, BorderLayout.SOUTH)
        }
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            preferredSize = Dimension(JBUI.scale(780), JBUI.scale(340))
            add(header, BorderLayout.NORTH)
            add(JBScrollPane(table), BorderLayout.CENTER)
            add(south, BorderLayout.SOUTH)
        }
    }

    private fun updateSummary() {
        val selected = model.selectedRuns()
        val bytes = selected.sumOf { it.sizeBytes }
        summary.text = if (selected.isEmpty()) {
            "No runs selected."
        } else {
            "${selected.size} of ${scan.runs.size} run(s) selected · " +
                "${ProfilerRunCleanup.humanReadableSize(bytes)} to reclaim"
        }
        isOKActionEnabled = selected.isNotEmpty()
    }

    private fun lockedNote(): String = buildList {
        scan.message?.let(::add)
        val locked = scan.runs.filter { it.unsafeReason != null }
        if (locked.isNotEmpty()) {
            add("Not deletable: " + locked.joinToString("; ") { "${it.name} — ${it.unsafeReason}" })
        }
    }.joinToString(" ")

    /** Shows the per-run lock reason when hovering the row. */
    private class RunTable(private val model: RunTableModel) : JBTable(model) {
        override fun getToolTipText(event: MouseEvent): String? {
            val row = rowAtPoint(event.point).takeIf { it >= 0 } ?: return null
            val run = model.runAt(convertRowIndexToModel(row)) ?: return null
            return run.unsafeReason?.let { "${run.name}: $it" }
        }
    }

    private class RunTableModel(private val runs: List<ProfilerRunDirectory>) : AbstractTableModel() {
        private val selected = BooleanArray(runs.size)

        override fun getRowCount(): Int = runs.size

        override fun getColumnCount(): Int = COLUMNS.size

        override fun getColumnName(column: Int): String = COLUMNS[column]

        override fun getColumnClass(column: Int): Class<*> =
            if (column == 0) java.lang.Boolean::class.java else String::class.java

        override fun isCellEditable(row: Int, column: Int): Boolean =
            column == 0 && runs[row].unsafeReason == null

        override fun getValueAt(row: Int, column: Int): Any = when (column) {
            0 -> selected[row]
            1 -> runs[row].name
            2 -> runs[row].tool.label
            3 -> runs[row].timestamp.format(DISPLAY_TIMESTAMP)
            4 -> ProfilerRunCleanup.humanReadableSize(runs[row].sizeBytes)
            else -> runs[row].fileCount.toString()
        }

        override fun setValueAt(value: Any?, row: Int, column: Int) {
            if (column != 0) return
            selected[row] = value as? Boolean ?: false
            fireTableCellUpdated(row, column)
        }

        fun selectedRuns(): List<ProfilerRunDirectory> =
            runs.filterIndexed { index, _ -> selected[index] }

        fun runAt(row: Int): ProfilerRunDirectory? = runs.getOrNull(row)

        private companion object {
            val COLUMNS = listOf("Delete", "Run", "Tool", "Started", "Size", "Files")
        }
    }

    private companion object {
        val DISPLAY_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
