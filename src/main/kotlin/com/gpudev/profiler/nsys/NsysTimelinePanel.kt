package com.gpudev.profiler.nsys

import com.gpudev.profiler.core.ProfilerReportKind
import com.gpudev.profiler.model.NsysAggregates
import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.model.NsysReportModel
import com.gpudev.profiler.model.ProfilerReportHistoryEntry
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel
import com.gpudev.profiler.import.ImportedNsysReport
import com.gpudev.profiler.ui.installDiagnosticBehavior
import com.gpudev.profiler.ui.RecentReportsButton

internal class NsysTimelinePanel(
    private val onKernelSelected: (NsysEvent) -> Unit,
    recentReports: () -> List<ProfilerReportHistoryEntry> = { emptyList() },
    onRecentSelected: (ProfilerReportHistoryEntry) -> Unit = {}
) : JPanel(BorderLayout()) {
    private val header = JLabel("Import an NSYS report from the header to explore CPU/GPU activity")
    private val recentButton = RecentReportsButton(ProfilerReportKind.NSYS, recentReports, onRecentSelected)
    private val detail = JLabel("Select an event to inspect exact timing and identity.")
    private val model = NsysEventTableModel(emptyList())
    private val table = JTable(model)
    private val zoom = JSlider(1, 100, 100)
    private val canvas = TimelineCanvas(onKernelSelected)
    private val kindFilter = JCheckBox("GPU work only", true).apply {
        toolTipText = "Aggregate kernels and GPU queue work only; disable to include API calls and memcpys."
        addActionListener { refreshAggregates() }
    }
    private val zoomRangeButton = JButton("Zoom to range").apply {
        toolTipText = "Shrink the timeline to the shift-drag selection; the selection stays highlighted."
        isEnabled = false
        addActionListener {
            if (canvas.zoomToRange()) updateZoomButtons()
        }
    }
    private val resetZoomButton = JButton("Reset zoom").apply {
        toolTipText = "Show the whole report again; the range selection is kept."
        isEnabled = false
        addActionListener {
            canvas.resetZoom()
            updateZoomButtons()
        }
    }
    private val aggregatePanel = NsysAggregatePanel { clearRangeSelection() }
    private val lowerTabs = JTabbedPane().apply {
        addTab("Events", JScrollPane(table))
        addTab("Kernels", aggregatePanel)
    }
    private var currentReport: NsysReportModel? = null

    /** Last shift-drag range, so the footer can be recomputed when the kind filter changes. */
    private var lastRange: LongRange? = null

    init {
        header.border = BorderFactory.createEmptyBorder(8, 10, 6, 10)
        detail.border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
        installDiagnosticBehavior(detail)
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.autoCreateRowSorter = true
        table.setDefaultEditor(Any::class.java, null)
        val controls = JPanel(BorderLayout()).apply {
            add(kindFilter, BorderLayout.WEST)
            add(zoom, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(zoomRangeButton)
                add(resetZoomButton)
            }, BorderLayout.EAST)
        }
        val top = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(recentButton)
            }, BorderLayout.EAST)
            add(controls, BorderLayout.SOUTH)
        }
        val timeline = JScrollPane(canvas).apply { preferredSize = Dimension(900, 330) }
        lowerTabs.preferredSize = Dimension(900, 240)
        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, timeline, lowerTabs).apply {
            resizeWeight = 0.62
            dividerSize = 6
        }
        add(top, BorderLayout.NORTH)
        add(split, BorderLayout.CENTER)
        add(detail, BorderLayout.SOUTH)
        zoom.addChangeListener {
            canvas.zoom = zoom.value / 100.0
            canvas.repaint()
            updateZoomButtons()
        }
        canvas.onRangeSelected = { from, to -> showSelection(from, to) }
        table.selectionModel.addListSelectionListener { event ->
            if (!event.valueIsAdjusting && table.selectedRow >= 0) {
                val row = table.convertRowIndexToModel(table.selectedRow)
                canvas.selectFromTable(model.events.getOrNull(row))
                detail.setDiagnosticText(model.events.getOrNull(row)?.let(::eventDetail)
                    ?: "Select an event to inspect exact timing and identity.")
            }
        }
    }

    fun showReport(report: ImportedNsysReport?) {
        currentReport = report?.model
        lastRange = null
        if (report == null) {
            header.text = "Import an NSYS report from the header to explore CPU/GPU activity"
            model.updateEvents(emptyList())
            canvas.setReport(null)
            refreshAggregates()
            aggregatePanel.showSelection(null)
            updateZoomButtons()
            return
        }
        val session = report.model.metadata.get("Session Name", "SessionName", "SESSION_NAME")
        val title = session?.takeIf(String::isNotBlank) ?: report.model.reportName
        header.text = "NSYS · $title · ${report.model.events.size} events · ${report.model.tracks.size} tracks"
        detail.setDiagnosticText(report.diagnostics.joinToString(" · ").ifBlank {
            "Select an event to inspect exact timing and identity."
        })
        model.updateEvents(report.model.events)
        canvas.setReport(report.model)
        refreshAggregates()
        updateZoomButtons()
    }

    private fun JLabel.setDiagnosticText(value: String) {
        if (text != value) text = value
    }

    private fun activeKinds(): Set<NsysEventKind> =
        if (kindFilter.isSelected) NsysAggregates.defaultKinds else NsysAggregates.allKinds

    private fun scopeLabel(kinds: Set<NsysEventKind>): String = NsysAggregates.scopeLabel(kinds)

    private fun refreshAggregates() {
        val report = currentReport
        if (report == null) {
            aggregatePanel.showAggregates(emptyList(), null)
            return
        }
        val kinds = activeKinds()
        val aggregates = NsysAggregates.byName(report.events, kinds)
        aggregatePanel.showAggregates(
            aggregates,
            "NSYS · ${aggregates.size} name(s) from ${scopeLabel(kinds)} · ${report.events.size} event(s) in report"
        )
        lastRange?.let { range ->
            aggregatePanel.showSelection(
                NsysAggregates.selectionStats(report.events, range.first, range.last, kinds),
                scopeLabel(kinds)
            )
        } ?: aggregatePanel.showSelection(null, scopeLabel(kinds))
    }

    private fun showSelection(fromNs: Long, toNs: Long) {
        val events = currentReport?.events.orEmpty()
        val kinds = activeKinds()
        lastRange = fromNs..toNs
        aggregatePanel.showSelection(
            NsysAggregates.selectionStats(events, fromNs, toNs, kinds),
            scopeLabel(kinds)
        )
        lowerTabs.selectedComponent = aggregatePanel
        updateZoomButtons()
    }

    private fun clearRangeSelection() {
        canvas.clearRangeSelection()
        lastRange = null
        aggregatePanel.showSelection(null, scopeLabel(activeKinds()))
        updateZoomButtons()
    }

    private fun updateZoomButtons() {
        zoomRangeButton.isEnabled = canvas.selectedRange != null
        resetZoomButton.isEnabled = canvas.isRangeZoomed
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
