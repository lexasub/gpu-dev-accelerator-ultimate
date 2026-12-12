package com.jakubjirak.gpudev.profilerui

import com.jakubjirak.gpudev.profilerui.model.NsysEvent
import com.jakubjirak.gpudev.profilerui.model.NsysReportModel
import java.awt.BorderLayout
import java.awt.Dimension
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.JSplitPane
import javax.swing.table.AbstractTableModel

internal class NsysTimelinePanel(
    private val onKernelSelected: (NsysEvent) -> Unit,
    private val onImport: () -> Unit
) : JPanel(BorderLayout()) {
    private val header = JLabel("Import an NSYS report to explore CPU/GPU activity")
    private val importButton = JButton("Import NSYS report…").apply { addActionListener { onImport() } }
    private val detail = JLabel("Select an event to inspect exact timing and identity.")
    private val model = NsysEventTableModel(emptyList())
    private val table = JTable(model)
    private val zoom = JSlider(1, 100, 100)
    private val canvas = TimelineCanvas(onKernelSelected)

    init {
        header.border = BorderFactory.createEmptyBorder(8, 10, 6, 10)
        detail.border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.autoCreateRowSorter = true
        table.setDefaultEditor(Any::class.java, null)
        val top = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.CENTER)
            add(importButton, BorderLayout.EAST)
            add(zoom, BorderLayout.SOUTH)
        }
        val timeline = JScrollPane(canvas).apply { preferredSize = Dimension(900, 330) }
        val tablePane = JScrollPane(table).apply { preferredSize = Dimension(900, 240) }
        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, timeline, tablePane).apply {
            resizeWeight = 0.62
            dividerSize = 6
        }
        add(top, BorderLayout.NORTH)
        add(split, BorderLayout.CENTER)
        add(detail, BorderLayout.SOUTH)
        zoom.addChangeListener {
            canvas.zoom = zoom.value / 100.0
            canvas.repaint()
        }
        table.selectionModel.addListSelectionListener { event ->
            if (!event.valueIsAdjusting && table.selectedRow >= 0) {
                val row = table.convertRowIndexToModel(table.selectedRow)
                canvas.selectFromTable(model.events.getOrNull(row))
                detail.text = model.events.getOrNull(row)?.let(::eventDetail)
                    ?: "Select an event to inspect exact timing and identity."
            }
        }
    }

    fun showReport(report: ImportedNsysReport?) {
        if (report == null) {
            header.text = "Import an NSYS report to explore CPU/GPU activity"
            model.updateEvents(emptyList())
            canvas.setReport(null)
            return
        }
        val session = report.model.metadata.get("Session Name", "SessionName", "SESSION_NAME")
        val title = session?.takeIf(String::isNotBlank) ?: report.model.reportName
        header.text = "NSYS · $title · ${report.model.events.size} events · ${report.model.tracks.size} tracks"
        detail.text = report.diagnostics.joinToString(" · ").ifBlank {
            "Select an event to inspect exact timing and identity."
        }
        model.updateEvents(report.model.events)
        canvas.setReport(report.model)
    }

    private fun eventDetail(event: NsysEvent): String {
        val seconds = event.startNs / 1e9
        val durationUs = event.durationNs / 1e3
        val extra = event.details.entries.joinToString("  ") { (key, value) -> "$key=$value" }
        return String.format(Locale.ROOT, "%s · %.6f s · %.3f μs · %s", event.name, seconds, durationUs, event.lane) +
            if (extra.isBlank()) "" else " · $extra"
    }

    private class NsysEventTableModel(var events: List<NsysEvent>) : AbstractTableModel() {
        private val columns = arrayOf("Track", "Event", "Start (ns)", "Duration (ns)", "Kind")
        override fun getRowCount(): Int = events.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val event = events[rowIndex]
            return when (columnIndex) {
                0 -> event.lane
                1 -> event.name
                2 -> event.startNs
                3 -> event.durationNs
                else -> event.kind.name
            }
        }
        override fun getColumnClass(columnIndex: Int): Class<*> =
            if (columnIndex == 2 || columnIndex == 3) Long::class.javaObjectType else String::class.java
        fun updateEvents(next: List<NsysEvent>) {
            events = next
            fireTableDataChanged()
        }
    }
}
