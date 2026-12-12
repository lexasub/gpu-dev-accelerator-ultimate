package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.HotLineEntry
import com.gpudev.accelerator.profiling.HotLineTableProjection
import com.gpudev.accelerator.profiling.MappedProfilerMetric
import com.gpudev.accelerator.profiling.ProfilerHotLines
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.table.AbstractTableModel

/**
 * Ranked "hot lines" view inside the NCU report panel.
 *
 * The panel is deliberately thin: ranking lives in [ProfilerHotLines]; this class only
 * selects a metric, renders the top-N rows and forwards a row click to the navigator.
 */
internal class NcuHotLinesPanel(
    private val onLineSelected: (HotLineEntry) -> Unit
) : JPanel(BorderLayout()) {
    private val metricSelector = JComboBox<String>().apply {
        toolTipText = "Metric used to rank source lines."
    }
    private val limitSpinner = JSpinner(
        SpinnerNumberModel(ProfilerHotLines.DEFAULT_LIMIT, 5, 500, 5)
    ).apply {
        toolTipText = "Number of hottest lines to show."
    }
    private val table = JTable()
    private val status = JLabel("No source-mapped NCU metrics yet.")
    private var mappings: List<MappedProfilerMetric> = emptyList()
    private var rows: List<HotLineEntry> = emptyList()
    private var reportName: String? = null
    private var refreshing = false

    init {
        status.border = BorderFactory.createEmptyBorder(5, 10, 7, 10)
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.autoCreateRowSorter = true
        table.fillsViewportHeight = true
        table.toolTipText = "Select a line to open the source at that line."
        metricSelector.addActionListener { if (!refreshing) refresh() }
        limitSpinner.addChangeListener { if (!refreshing) refresh() }
        table.selectionModel.addListSelectionListener { event ->
            if (event.valueIsAdjusting || table.selectedRow < 0) return@addListSelectionListener
            val modelRow = table.convertRowIndexToModel(table.selectedRow)
            rows.getOrNull(modelRow)?.let(onLineSelected)
        }
        val controls = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            border = BorderFactory.createEmptyBorder(6, 8, 0, 8)
            add(JLabel("Rank by"))
            add(metricSelector)
            add(JLabel("Top"))
            add(limitSpinner)
        }
        add(controls, BorderLayout.NORTH)
        add(JScrollPane(table), BorderLayout.CENTER)
        add(status, BorderLayout.SOUTH)
        updateTable()
    }

    /** Rebuilds the selector and the ranking from the current mapped metrics. */
    fun showMetrics(mappings: List<MappedProfilerMetric>, reportName: String?) {
        this.mappings = mappings
        this.reportName = reportName
        val available = ProfilerHotLines.availableMetrics(mappings)
        val previous = metricSelector.selectedItem as? String
        refreshing = true
        metricSelector.removeAllItems()
        available.forEach(metricSelector::addItem)
        metricSelector.isEnabled = available.isNotEmpty()
        val preferred = previous?.takeIf(available::contains) ?: available.firstOrNull()
        if (preferred != null) metricSelector.selectedItem = preferred
        refreshing = false
        refresh()
    }

    private fun refresh() {
        updateTable()
        val report = reportName?.takeIf(String::isNotBlank)?.let { "NCU · $it · " }.orEmpty()
        status.text = when {
            mappings.isEmpty() -> "No source-mapped NCU metrics; import a report with source correlation."
            rows.isEmpty() && metricSelector.selectedItem == null ->
                "No metric has mapped source lines, so there is nothing to rank."
            rows.isEmpty() -> "No mapped lines carry the selected metric."
            else -> String.format(
                Locale.ROOT,
                "%s%d hot line(s) by %s.",
                report,
                rows.size,
                metricSelector.selectedItem?.toString().orEmpty()
            )
        }
    }

    private fun updateTable() {
        val limit = (limitSpinner.value as? Number)?.toInt() ?: ProfilerHotLines.DEFAULT_LIMIT
        rows = ProfilerHotLines.rank(mappings, metricSelector.selectedItem as? String, limit)
        table.model = HotLineTableModel(rows)
        if (table.columnModel.columnCount >= 4) {
            table.columnModel.getColumn(1).preferredWidth = 260
            table.columnModel.getColumn(3).preferredWidth = 220
        }
    }

    private class HotLineTableModel(private val rows: List<HotLineEntry>) : AbstractTableModel() {
        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = HotLineTableProjection.columnCount
        override fun getColumnName(column: Int): String = HotLineTableProjection.columnName(column)

        override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
            0 -> Int::class.javaObjectType
            2 -> Double::class.javaObjectType
            else -> String::class.java
        }

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any =
            HotLineTableProjection.valueAt(rows[rowIndex], columnIndex)
    }
}
