package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.MappedProfilerMetric
import com.gpudev.accelerator.profiling.ProfilerMetric
import com.gpudev.accelerator.profiling.ProfilerMetricTableProjection
import com.intellij.ui.JBColor
import java.awt.BorderLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer

internal class NcuReportPanel(
    private val onMetricSelected: (MappedProfilerMetric) -> Unit,
    private val onImport: () -> Unit
) : JPanel(BorderLayout()) {
    private val title = JLabel("Import an NCU report to inspect kernel metrics")
    private val importButton = JButton("Import NCU report…").apply { addActionListener { onImport() } }
    private val table = JTable()
    private var rows = emptyList<NcuMetricRow>()
    private val status = JLabel("")

    init {
        title.border = BorderFactory.createEmptyBorder(8, 10, 6, 10)
        status.border = BorderFactory.createEmptyBorder(5, 10, 7, 10)
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.autoCreateRowSorter = true
        table.fillsViewportHeight = true
        table.setDefaultRenderer(Double::class.java, MetricNumberRenderer())
        table.selectionModel.addListSelectionListener { event ->
            if (event.valueIsAdjusting || table.selectedRow < 0) return@addListSelectionListener
            val modelRow = table.convertRowIndexToModel(table.selectedRow)
            rows.getOrNull(modelRow)?.mapping?.let(onMetricSelected)
        }
        add(JPanel(BorderLayout()).apply {
            add(title, BorderLayout.CENTER)
            add(importButton, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(JScrollPane(table), BorderLayout.CENTER)
        add(status, BorderLayout.SOUTH)
        showReport(null, emptyList())
    }

    fun showReport(report: ImportedNcuReport?, mappings: List<MappedProfilerMetric>) {
        if (report == null) {
            rows = emptyList()
            title.text = "Import an NCU report to inspect kernel metrics"
            status.text = "Reports are imported from the project tree; profiler runs are not started here."
            table.model = MetricTableModel(emptyList())
            return
        }
        val mappedByMetric = mappings
            .filter { it.sourceLine != null || it.sassOutputLines.isNotEmpty() || it.ptxOutputLines.isNotEmpty() }
            .associateBy(MappedProfilerMetric::metric)
        val reportRows = buildList {
            report.model.metrics.forEach { row ->
                val metric = ProfilerMetric(row.kernelName, row.name, row.value, row.unit)
                add(NcuMetricRow(metric, mappedByMetric[metric]))
            }
            report.sourceMappedMetrics.forEach { metric ->
                add(NcuMetricRow(metric, mappedByMetric[metric]))
            }
        }
        rows = reportRows
        title.text = "NCU · ${report.model.reportName}"
        status.text = report.diagnostics.joinToString(" · ").ifBlank {
            "${report.model.metrics.size} kernel metric row(s); " +
                "${mappings.size} source-correlated metric row(s)"
        }
        table.model = MetricTableModel(rows)
        table.columnModel.getColumn(2).preferredWidth = 240
    }

    private data class NcuMetricRow(val metric: ProfilerMetric, val mapping: MappedProfilerMetric?)

    private inner class MetricTableModel(private val rows: List<NcuMetricRow>) : AbstractTableModel() {
        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = ProfilerMetricTableProjection.columnCount
        override fun getColumnName(column: Int): String = ProfilerMetricTableProjection.columnName(column)
        override fun getColumnClass(columnIndex: Int): Class<*> =
            if (columnIndex == 2) Double::class.java else String::class.java
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val row = rows[rowIndex]
            return ProfilerMetricTableProjection.valueAt(row.metric, row.mapping?.sourceLine, columnIndex)
        }
    }

    private class MetricNumberRenderer : DefaultTableCellRenderer() {
        init {
            horizontalAlignment = RIGHT
            setFont(java.awt.Font("Monospaced", java.awt.Font.PLAIN, 12))
            foreground = JBColor(0x252525, 0xE5E5E5)
        }
    }
}
