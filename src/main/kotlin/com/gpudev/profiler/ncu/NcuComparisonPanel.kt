package com.gpudev.profiler.ncu

import com.intellij.ui.JBColor
import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.model.NcuDeltaVerdict
import com.gpudev.profiler.model.NcuMetricDelta
import com.gpudev.profiler.model.label
import java.awt.BorderLayout
import java.awt.Color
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
 * Sortable A/B delta table for two imported NCU reports.
 *
 * Rows are pre-sorted by impact (largest relative change first); the top three regressions and
 * improvements are tinted so the interesting rows stand out even before the user sorts a column.
 * [onExport] receives the comparison currently shown, so the CSV/Markdown export always writes
 * what the user is looking at.
 */
internal class NcuComparisonPanel(
    private val onExport: (NcuComparisonResult) -> Unit = {}
) : JPanel(BorderLayout()) {
    private val summary = JLabel("Import an NCU report, then compare it against a second run.")
    private val exportButton = JButton("Export…").apply {
        toolTipText = "Write the A/B comparison table to a CSV or Markdown file."
        isEnabled = false
        addActionListener { lastResult?.let(onExport) }
    }
    private val table = JTable()
    private var rows = emptyList<NcuMetricDelta>()
    private var lastResult: NcuComparisonResult? = null
    private var topRegressions = emptySet<NcuMetricDelta>()
    private var topImprovements = emptySet<NcuMetricDelta>()

    init {
        summary.border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.autoCreateRowSorter = true
        table.fillsViewportHeight = true
        table.setDefaultRenderer(Double::class.java, DeltaCellRenderer())
        table.setDefaultRenderer(String::class.java, DeltaCellRenderer())
        add(JPanel(BorderLayout()).apply {
            add(summary, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 2)).apply { add(exportButton) }, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(JScrollPane(table), BorderLayout.CENTER)
        showComparison(null)
    }

    fun showComparison(result: NcuComparisonResult?) {
        lastResult = result
        rows = result?.sortedByImpact.orEmpty()
        topRegressions = rows.filter { it.verdict == NcuDeltaVerdict.REGRESSION }.take(TOP_ROWS).toSet()
        topImprovements = rows.filter { it.verdict == NcuDeltaVerdict.IMPROVEMENT }.take(TOP_ROWS).toSet()
        exportButton.isEnabled = result != null && result.deltas.isNotEmpty()
        summary.text = when {
            result == null -> "Import an NCU report, then compare it against a second run."
            result.deltas.isEmpty() -> "Both reports contain no kernel metrics to compare."
            else -> buildSummary(result)
        }
        table.model = DeltaTableModel(rows)
        table.columnModel.getColumn(1).preferredWidth = 260
    }

    private fun buildSummary(result: NcuComparisonResult): String = buildString {
        result.baselineLabel?.let { append("A: ").append(it).append(" · ") }
        result.candidateLabel?.let { append("B: ").append(it).append(" · ") }
        append(result.summaryLine())
        result.regressions.maxByOrNull(NcuMetricDelta::impact)?.let { worst ->
            append(" · worst: ").append(worst.key.kernelLabel).append(" / ").append(worst.key.metricName)
            append(' ').append(formatPercent(worst.relativeDelta))
        }
    }

    private data class Column(val title: String, val numeric: Boolean)

    private inner class DeltaTableModel(private val rows: List<NcuMetricDelta>) : AbstractTableModel() {
        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = COLUMNS.size
        override fun getColumnName(column: Int): String = COLUMNS[column].title
        override fun getColumnClass(columnIndex: Int): Class<*> =
            if (COLUMNS[columnIndex].numeric) Double::class.java else String::class.java

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val delta = rows[rowIndex]
            return when (columnIndex) {
                0 -> delta.key.kernelLabel
                1 -> delta.key.metricName
                2 -> delta.baselineValue ?: Double.NaN
                3 -> delta.candidateValue ?: Double.NaN
                4 -> delta.absoluteDelta ?: Double.NaN
                5 -> delta.relativeDelta?.times(100) ?: Double.NaN
                else -> verdictLabel(delta.verdict)
            }
        }
    }

    private inner class DeltaCellRenderer : DefaultTableCellRenderer() {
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
            val delta = rows.getOrNull(table.convertRowIndexToModel(row))
            horizontalAlignment = if (COLUMNS[column].numeric) RIGHT else LEFT
            text = cellText(column, value, delta)
            if (!isSelected && delta != null) {
                background = rowBackground(delta, table.background)
            }
            return this
        }

        private fun cellText(column: Int, value: Any?, delta: NcuMetricDelta?): String = when (column) {
            2, 3 -> formatNumber(value as? Double)
            4 -> formatSigned(value as? Double)
            5 -> formatPercentFromCell(value as? Double)
            6 -> delta?.let { verdictLabel(it.verdict) }.orEmpty()
            else -> value?.toString().orEmpty()
        }

        private fun rowBackground(delta: NcuMetricDelta, fallback: Color?): Color? = when {
            delta in topRegressions -> REGRESSION_BACKGROUND
            delta in topImprovements -> IMPROVEMENT_BACKGROUND
            delta.verdict == NcuDeltaVerdict.ONLY_IN_BASELINE ||
                delta.verdict == NcuDeltaVerdict.ONLY_IN_CANDIDATE -> MISSING_BACKGROUND
            else -> fallback
        }
    }

    private companion object {
        const val TOP_ROWS = 3
        val COLUMNS = listOf(
            Column("Kernel", numeric = false),
            Column("Metric", numeric = false),
            Column("A", numeric = true),
            Column("B", numeric = true),
            Column("Δ", numeric = true),
            Column("Δ %", numeric = true),
            Column("Verdict", numeric = false)
        )
        val REGRESSION_BACKGROUND = JBColor(Color(0xFDE7E7), Color(0x4A2A2A))
        val IMPROVEMENT_BACKGROUND = JBColor(Color(0xE6F4E6), Color(0x243A24))
        val MISSING_BACKGROUND = JBColor(Color(0xF2F2F2), Color(0x333333))

        fun verdictLabel(verdict: NcuDeltaVerdict): String = verdict.label

        fun formatNumber(value: Double?): String =
            if (value == null || value.isNaN()) "—" else String.format(Locale.ROOT, "%.4g", value)

        fun formatSigned(value: Double?): String =
            if (value == null || value.isNaN()) "—" else String.format(Locale.ROOT, "%+.4g", value)

        fun formatPercentFromCell(value: Double?): String =
            if (value == null || value.isNaN()) "—" else String.format(Locale.ROOT, "%+.1f%%", value)

        fun formatPercent(value: Double?): String =
            if (value == null) "—" else String.format(Locale.ROOT, "%+.1f%%", value * 100)
    }
}
