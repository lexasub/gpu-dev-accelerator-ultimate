package com.gpudev.profiler.nsys

import com.gpudev.profiler.model.NsysAggregateTableProjection
import com.gpudev.profiler.model.NsysDurationFormat
import com.gpudev.profiler.model.NsysKernelAggregate
import com.gpudev.profiler.model.NsysSelectionStats
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer

/**
 * Kernel aggregate table plus the selected-range stats footer for the NSYS panel.
 *
 * All numbers come from [com.gpudev.profiler.model.NsysAggregates]; this class only
 * renders them and offers a way to clear the timeline range selection.
 */
internal class NsysAggregatePanel(
    private val onClearRange: () -> Unit
) : JPanel(BorderLayout()) {
    private val summary = JLabel("Import an NSYS report to aggregate kernels.")
    private val selection = JLabel("Shift-drag on the timeline to select a range and see its stats.")
    private val clearButton = JButton("Clear range").apply {
        toolTipText = "Drop the selected time range and show full-report stats."
        isEnabled = false
        addActionListener { onClearRange() }
    }
    private val table = JTable()
    private var rows: List<NsysKernelAggregate> = emptyList()

    init {
        summary.border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
        selection.border = BorderFactory.createEmptyBorder(5, 10, 7, 10)
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.autoCreateRowSorter = true
        table.fillsViewportHeight = true
        table.setDefaultRenderer(Any::class.java, AggregateCellRenderer())
        add(summary, BorderLayout.NORTH)
        add(JScrollPane(table), BorderLayout.CENTER)
        add(JPanel(BorderLayout()).apply {
            add(selection, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply { add(clearButton) }, BorderLayout.EAST)
        }, BorderLayout.SOUTH)
        showAggregates(emptyList(), null)
    }

    fun showAggregates(aggregates: List<NsysKernelAggregate>, summaryText: String?) {
        rows = aggregates
        table.model = AggregateTableModel(aggregates)
        summary.text = summaryText ?: "Import an NSYS report to aggregate kernels."
    }

    /** Shows stats for the range [stats] describes; null means "no range selected". */
    fun showSelection(stats: NsysSelectionStats?, scope: String? = null) {
        clearButton.isEnabled = stats != null
        val scopeSuffix = scope?.takeIf(String::isNotBlank)?.let { " · scope: $it" }.orEmpty()
        selection.text = when {
            stats == null && rows.isEmpty() ->
                "Shift-drag on the timeline to select a range and see its stats."
            stats == null ->
                "Full report: ${rows.size} kernel(s) sorted by total GPU time$scopeSuffix"
            stats.isEmpty -> String.format(
                Locale.ROOT,
                "Range %s – %s: no events start in this range",
                NsysDurationFormat.humanNs(stats.fromNs),
                NsysDurationFormat.humanNs(stats.toNs)
            ) + scopeSuffix
            else -> String.format(
                Locale.ROOT,
                "Range %s – %s: %d event(s) · total %s · avg %s · min %s · max %s",
                NsysDurationFormat.humanNs(stats.fromNs),
                NsysDurationFormat.humanNs(stats.toNs),
                stats.eventCount,
                NsysDurationFormat.humanNs(stats.totalNs),
                NsysDurationFormat.humanNs(stats.averageNs.toLong()),
                NsysDurationFormat.humanNs(stats.minNs ?: 0L),
                NsysDurationFormat.humanNs(stats.maxNs ?: 0L)
            ) + scopeSuffix
        }
    }

    private class AggregateTableModel(private val rows: List<NsysKernelAggregate>) : AbstractTableModel() {
        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = NsysAggregateTableProjection.columnCount
        override fun getColumnName(column: Int): String = NsysAggregateTableProjection.columnName(column)

        override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
            2 -> Int::class.javaObjectType
            4 -> Double::class.javaObjectType
            3, 5, 6 -> Long::class.javaObjectType
            else -> String::class.java
        }

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any =
            NsysAggregateTableProjection.valueAt(rows[rowIndex], columnIndex)
    }

    private class AggregateCellRenderer : DefaultTableCellRenderer() {
        init {
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        }

        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
            val modelColumn = table.convertColumnIndexToModel(column)
            horizontalAlignment = if (NsysAggregateTableProjection.isNumeric(modelColumn)) RIGHT else LEFT
            return this
        }
    }
}
