package com.gpudev.profiler.ncu

import com.gpudev.profiler.core.HotLineEntry
import com.gpudev.profiler.core.MappedProfilerMetric
import com.gpudev.profiler.core.ProfilerMetric
import com.gpudev.profiler.core.ProfilerMetricTableProjection
import com.gpudev.profiler.core.ProfilerReportKind
import com.intellij.ui.JBColor
import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.model.ProfilerReportHistoryEntry
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer
import com.gpudev.profiler.import.ImportedNcuReport
import com.gpudev.profiler.ui.installDiagnosticBehavior
import com.gpudev.profiler.ui.RecentReportsButton

@Suppress("LongParameterList")
internal class NcuReportPanel(
    private val onMetricSelected: (MappedProfilerMetric) -> Unit,
    private val onCompare: () -> Unit,
    private val onHotLineSelected: (HotLineEntry) -> Unit = {},
    recentReports: () -> List<ProfilerReportHistoryEntry> = { emptyList() },
    onRecentSelected: (ProfilerReportHistoryEntry) -> Unit = {},
    onExportComparison: (NcuComparisonResult) -> Unit = {}
) : JPanel(BorderLayout()) {
    private val title = JLabel("Import an NCU report from the header to inspect kernel metrics")
    private val recentButton = RecentReportsButton(ProfilerReportKind.NCU, recentReports, onRecentSelected)
    private val compareButton = JButton("Compare with report B…").apply {
        toolTipText = "Import a second NCU report and diff its kernel metrics against the current one."
        isEnabled = false
        addActionListener { onCompare() }
    }
    private val table = JTable()
    private val comparisonPanel = NcuComparisonPanel(onExportComparison)
    private val hotLinesPanel = NcuHotLinesPanel(onHotLineSelected)
    private val tabs = JTabbedPane().apply {
        addTab("Metrics", JScrollPane(table))
        addTab("Hot lines", hotLinesPanel)
        addTab("A/B Δ", comparisonPanel)
    }
    private var rows = emptyList<NcuMetricRow>()
    private var lastComparison: NcuComparisonResult? = null
    private val status = JLabel("")

    init {
        title.border = BorderFactory.createEmptyBorder(8, 10, 6, 10)
        status.border = BorderFactory.createEmptyBorder(5, 10, 7, 10)
        installDiagnosticBehavior(status)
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
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(recentButton)
                add(compareButton)
            }, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(tabs, BorderLayout.CENTER)
        add(status, BorderLayout.SOUTH)
        showReport(null, emptyList())
    }

    fun showReport(report: ImportedNcuReport?, mappings: List<MappedProfilerMetric>) {
        compareButton.isEnabled = report != null
        if (report == null) {
            rows = emptyList()
            title.text = "Import an NCU report from the header to inspect kernel metrics"
            status.setDiagnosticText("Reports are imported from the project tree; profiler runs are not started here.")
            table.model = MetricTableModel(emptyList())
            hotLinesPanel.showMetrics(emptyList(), null)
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
        status.setDiagnosticText(report.diagnostics.joinToString(" · ").ifBlank {
            "${report.model.metrics.size} kernel metric row(s); " +
                "${mappings.size} source-correlated metric row(s)"
        })
        table.model = MetricTableModel(rows)
        table.columnModel.getColumn(2).preferredWidth = 240
        hotLinesPanel.showMetrics(mappings, report.model.reportName)
    }

    fun showComparison(result: NcuComparisonResult?) {
        val changed = result != lastComparison
        lastComparison = result
        comparisonPanel.showComparison(result)
        if (changed && result != null) tabs.selectedComponent = comparisonPanel
    }

    private fun JLabel.setDiagnosticText(value: String) {
        if (text != value) text = value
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
            setFont(Font("Monospaced", Font.PLAIN, 12))
            foreground = JBColor(0x252525, 0xE5E5E5)
        }
    }
}
