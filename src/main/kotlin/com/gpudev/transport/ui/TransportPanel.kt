/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.transport.model.BudgetSlice
import com.gpudev.transport.model.NsysBubbleSummary
import com.gpudev.transport.model.TimestampMode
import com.gpudev.transport.model.TransportBudget
import com.gpudev.transport.model.TransportReport
import com.gpudev.transport.model.TransportRequest
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.util.Locale
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer
import kotlin.math.round

/** Placeholder for a value the report does not carry. Never render an unknown as `0`. */
internal const val DASH = "—"

private const val EMPTY_HINT = "No transport report loaded. Run the plugin's transport-report command."
internal const val GPU_NOTE_NO_REPORT = "GPU bubble: needs NSYS report (transport data has no GPU ranges)"
internal const val GPU_NOTE_NO_WORK = "GPU bubble: no GPU work events in NSYS report"
internal const val GPU_NOTE_TITLE = "GPU bubbles · NSYS report"
internal const val EMPTY_REPORT_NOTE = "Report loaded, but it contains 0 requests."
private const val SOURCE_NOT_REPORTED = "source not reported"
private const val NO_BUDGET = "no phase budget recorded"
private const val FIRST_TOKEN_NOT_CARRIED = "First-token latency is not carried by the transport report."
private const val MAX_BAR_ROWS = 8
private const val CARD_REPORT = "report"
private const val CARD_EMPTY = "empty"
private const val BYTES_PER_UNIT = 1024.0

private val BYTE_UNITS = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB")
private val REQUEST_COLUMN_WIDTHS = intArrayOf(90, 110, 80, 60, 100, 80, 90)

/**
 * Read-only transport view: phase budget bar, per-request transfer cost and the request table.
 *
 * Everything in the report section comes from a [TransportReport]; values the report does not carry
 * are shown as [DASH] and never as a made-up zero. The GPU section is independent: it shows an
 * honest note until a real [NsysBubbleSummary] is supplied via [showNsysSummary]. No GPU ranges are
 * ever invented from transport data.
 */
class TransportPanel {
    private val header = HeaderPanel()
    private val budgetLegend = JBLabel()
    private val budgetBar = StackedBar()
    private val barRows = JPanel(GridLayout(0, 1, 0, JBUI.scale(2))).apply { isOpaque = false }
    private val barsNote = JBLabel().apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        isVisible = false
    }
    private val gpuNote = JBLabel(GPU_NOTE_NO_REPORT).apply {
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        toolTipText = "GPU bubbles need an NSYS report with GPU work events."
    }
    private val gpuDetails = JPanel(GridLayout(0, 1, 0, JBUI.scale(2))).apply {
        isOpaque = false
        isVisible = false
    }
    private val gpuStrip = GpuBubbleStrip().apply { isVisible = false }
    private val tableModel = RequestTableModel()
    private val table = JBTable(tableModel)
    private var hiddenCreditsColumn: javax.swing.table.TableColumn? = null
    private var hiddenCreditsViewIndex: Int = TransportTableColumns.CREDITS_COLUMN
    private val emptyLabel = JBLabel(EMPTY_HINT, SwingConstants.CENTER)
    private val cardLayout = CardLayout()
    private val cards = JPanel(cardLayout)
    private var state: PanelState = PanelState.Empty(EMPTY_HINT)

    /** Root Swing component; the caller only has to add it to a container. */
    val component: JComponent

    init {
        configureTable()
        cards.add(reportBody(), CARD_REPORT)
        cards.add(JPanel(BorderLayout()).apply { add(emptyLabel, BorderLayout.CENTER) }, CARD_EMPTY)
        component = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.NORTH)
            add(cards, BorderLayout.CENTER)
            add(gpuSection(), BorderLayout.SOUTH)
        }
        refresh(state)
    }

    /** Renders [report]. Safe to call from any thread; the UI update jumps to the EDT. */
    fun showReport(report: TransportReport) {
        val view = reportView(report)
        SwingUtilities.invokeLater {
            state = PanelState.Loaded(view, state.nsysSummary)
            refresh(state)
        }
    }

    /** Shows [reason] instead of a report, e.g. before the first import. */
    fun showEmpty(reason: String) {
        SwingUtilities.invokeLater {
            state = PanelState.Empty(reason, state.nsysSummary)
            refresh(state)
        }
    }

    /**
     * Shows the GPU-bubble section derived from a real NSYS report, independently of the transport
     * report. A `null` summary (or one with no window) restores the honest note.
     */
    fun showNsysSummary(summary: NsysBubbleSummary?) {
        SwingUtilities.invokeLater {
            state = state.withNsysSummary(summary)
            refresh(state)
        }
    }

    private fun refresh(state: PanelState) {
        renderGpuBubbles(state.nsysSummary)
        when (state) {
            is PanelState.Empty -> applyEmpty(state.reason)
            is PanelState.Loaded -> applyReport(state.view)
        }
    }

    private fun renderGpuBubbles(summary: NsysBubbleSummary?) {
        val view = gpuBubbleView(summary)
        gpuNote.text = view.note
        gpuNote.toolTipText = if (view.hasWindow) {
            "Derived from GPU work events in the NSYS report."
        } else {
            "GPU bubbles need an NSYS report that contains GPU work events."
        }
        gpuDetails.removeAll()
        view.details.forEach { line ->
            gpuDetails.add(JBLabel(line).apply {
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            })
        }
        gpuStrip.showSummary(summary)
        gpuStrip.isVisible = view.hasWindow
        gpuDetails.isVisible = view.hasWindow
        gpuStrip.revalidate()
        gpuDetails.revalidate()
        gpuDetails.repaint()
    }

    private fun applyReport(view: TransportReportView) {
        header.render(view)
        header.isVisible = true
        budgetLegend.text = view.legend
        budgetBar.showSlices(view.slices)
        fillBarRows(view)
        tableModel.updateRows(view.rows)
        showCreditsColumn(view.showCredits)
        cardLayout.show(cards, CARD_REPORT)
        component.revalidate()
        component.repaint()
    }

    private fun applyEmpty(reason: String) {
        header.isVisible = false
        emptyLabel.text = reason
        tableModel.updateRows(emptyList())
        budgetBar.showSlices(emptyList())
        budgetLegend.text = ""
        barRows.removeAll()
        barsNote.isVisible = false
        cardLayout.show(cards, CARD_EMPTY)
        component.revalidate()
        component.repaint()
    }

    private fun fillBarRows(view: TransportReportView) {
        barRows.removeAll()
        view.rows.zip(view.fractions).take(MAX_BAR_ROWS).forEach { (row, fraction) ->
            barRows.add(RequestBarRow(row, fraction))
        }
        barsNote.text = barNote(view.rows.size)
        barsNote.isVisible = barsNote.text.isNotEmpty()
        barRows.revalidate()
        barRows.repaint()
    }

    private fun configureTable() {
        table.rowHeight = JBUI.scale(22)
        table.autoCreateRowSorter = true
        table.fillsViewportHeight = true
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        REQUEST_COLUMN_WIDTHS.forEachIndexed { index, width ->
            val column = table.columnModel.getColumn(index)
            column.preferredWidth = JBUI.scale(width)
            if (TransportTableColumns.isNumeric(index)) {
                column.cellRenderer = RequestValueRenderer(index)
            }
        }
    }

    /**
     * Credits are a flow-control notion, not every KV transport has them; hide the column when
     * no request of the report carries a value, so the table only shows applicable fields.
     */
    private fun showCreditsColumn(show: Boolean) {
        val modelIndex = TransportTableColumns.CREDITS_COLUMN
        if (!show) {
            if (hiddenCreditsColumn != null) return
            val viewIndex = (0 until table.columnModel.columnCount)
                .firstOrNull { table.columnModel.getColumn(it).modelIndex == modelIndex }
                ?: return
            val column = table.columnModel.getColumn(viewIndex)
            hiddenCreditsColumn = column
            hiddenCreditsViewIndex = viewIndex
            table.removeColumn(column)
        } else {
            val column = hiddenCreditsColumn ?: return
            hiddenCreditsColumn = null
            column.preferredWidth = JBUI.scale(REQUEST_COLUMN_WIDTHS[modelIndex])
            column.cellRenderer = RequestValueRenderer(modelIndex)
            table.addColumn(column)
            val last = table.columnModel.columnCount - 1
            val target = hiddenCreditsViewIndex.coerceIn(0, last)
            if (last != target) table.moveColumn(last, target)
        }
    }

    private fun reportBody(): JComponent = JPanel(BorderLayout()).apply {
        add(JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(0, 10, 8, 10)
            isOpaque = false
            add(budgetSection())
            add(Box.createVerticalStrut(JBUI.scale(10)))
            add(requestSection())
        }, BorderLayout.NORTH)
        add(JBScrollPane(table), BorderLayout.CENTER)
    }

    /** Lives outside the cards so an NSYS summary stays visible in both report and empty states. */
    private fun gpuSection(): JComponent = JPanel(BorderLayout(0, JBUI.scale(2))).apply {
        isOpaque = false
        border = JBUI.Borders.empty(0, 10, 8, 10)
        add(gpuNote, BorderLayout.NORTH)
        add(gpuDetails, BorderLayout.CENTER)
        add(gpuStrip, BorderLayout.SOUTH)
    }

    private fun budgetSection(): JComponent = JPanel(BorderLayout(0, JBUI.scale(2))).apply {
        isOpaque = false
        add(JBLabel("Phase budget"), BorderLayout.NORTH)
        add(budgetBar, BorderLayout.CENTER)
        add(budgetLegend, BorderLayout.SOUTH)
    }

    private fun requestSection(): JComponent = JPanel(BorderLayout(0, JBUI.scale(2))).apply {
        isOpaque = false
        add(JBLabel("KV transfer per request"), BorderLayout.NORTH)
        add(barRows, BorderLayout.CENTER)
        add(barsNote, BorderLayout.SOUTH)
    }
}

/** Immutable snapshot of everything the panel renders, built before the EDT hop. */
internal data class TransportReportView(
    val source: String,
    val timestamp: String,
    val requestCount: Int,
    val warnings: List<String>,
    val warningsLine: String,
    val metaLine: String,
    val legend: String,
    val slices: List<BudgetSlice>,
    val rows: List<TransportRequestRow>,
    val fractions: List<Double>,
    val showCredits: Boolean
)

/**
 * One rendered table row. Raw numeric values stay nullable behind formatted properties so missing
 * data renders as [DASH] and never as a fake zero, while the table can sort numerically.
 */
internal data class TransportRequestRow(
    val request: String,
    val kvBytesRaw: Long?,
    val chunksRaw: Int?,
    val retransmitsRaw: Int,
    val importMsRaw: Long?,
    val creditsRaw: Int?,
    val logLineRaw: Int?,
    val firstToken: String
) {
    val kvBytes: String get() = formatBytes(kvBytesRaw)
    val chunks: String get() = numberText(chunksRaw)
    val retransmits: String get() = numberText(retransmitsRaw)
    val importMs: String get() = numberText(importMsRaw)
    val credits: String get() = numberText(creditsRaw)
    val logLine: String get() = numberText(logLineRaw)

    fun cells(): List<String> = listOf(request, kvBytes, chunks, retransmits, importMs, credits, logLine)
}

/** Column order of the request table; kept as data so tests can pin it. */
internal object TransportTableColumns {
    val names: List<String> = listOf("Request", "KV bytes", "Segments", "Retx", "Transfer (ms)", "Credits", "Log line")

    const val CREDITS_COLUMN = 5
    const val MISSING_SORT_KEY = Long.MIN_VALUE

    fun isNumeric(column: Int): Boolean = column in 1 until names.size

    /**
     * Comparable value used by the table sorter. Numeric columns return [Long] (so `8 MiB` sorts
     * above `512 B`); missing or invalid bytes map to [MISSING_SORT_KEY] and therefore sort as the
     * minimum (first in ascending order), never as zero.
     */
    fun sortValue(row: TransportRequestRow, column: Int): Comparable<*> = when (column) {
        0 -> row.request
        1 -> row.kvBytesRaw?.takeIf { it >= 0L } ?: MISSING_SORT_KEY
        2 -> row.chunksRaw?.toLong() ?: MISSING_SORT_KEY
        3 -> row.retransmitsRaw.toLong()
        4 -> row.importMsRaw ?: MISSING_SORT_KEY
        5 -> row.creditsRaw?.toLong() ?: MISSING_SORT_KEY
        6 -> row.logLineRaw?.toLong() ?: MISSING_SORT_KEY
        else -> error("Unknown request column: $column")
    }
}

internal fun reportView(report: TransportReport): TransportReportView {
    val slices = TransportBudget.slices(report.phases)
    val maxImport = maxImportMs(report.requests)
    return TransportReportView(
        source = report.source?.takeIf { it.isNotBlank() } ?: SOURCE_NOT_REPORTED,
        timestamp = timestampModeLabel(report.evidence.timestamp),
        requestCount = report.requests.size,
        warnings = report.warnings,
        warningsLine = warningsSummary(report.warnings),
        metaLine = headerMetaLine(
            report.evidence.timestamp,
            report.requests.size,
            report.warnings.size,
            slices,
            report.transport?.kind
        ),
        legend = budgetLegend(slices),
        slices = slices,
        rows = report.requests.map(::rowValues),
        fractions = report.requests.map { barFraction(it.importMs, maxImport) },
        showCredits = report.requests.any { it.credits != null }
    )
}

/** Immutable text snapshot of the GPU section; [details] is empty unless a real window exists. */
internal data class GpuBubbleView(val note: String, val details: List<String>) {
    val hasWindow: Boolean get() = details.isNotEmpty()
}

/**
 * Pure formatting of the GPU-bubble section. Never draws ranges or invents values: without a real
 * NSYS window it only carries an honest note, even if the summary carries stray numbers.
 */
internal fun gpuBubbleView(summary: NsysBubbleSummary?): GpuBubbleView {
    val window = summary?.windowNs
    if (window == null || window.isEmpty()) {
        return GpuBubbleView(if (summary == null) GPU_NOTE_NO_REPORT else GPU_NOTE_NO_WORK, emptyList())
    }
    val msText: (Double) -> String = { value ->
        if (value.isFinite()) String.format(Locale.ROOT, "%.3f", value) else DASH
    }
    return GpuBubbleView(
        note = GPU_NOTE_TITLE,
        details = listOf(
            "window: ${String.format(Locale.ROOT, "%,d–%,d ns", window.first, window.last)}",
            "GPU busy: ${msText(summary.gpuBusyMs)} ms · GPU gap: ${msText(summary.gpuGapMs)} ms",
            "bubble ratio: ${percentText(summary.bubbleRatio * 100.0)}%",
            "ranges: ${summary.busyRangesNs.size} busy · ${summary.gapRangesNs.size} gap"
        )
    )
}

internal fun rowValues(request: TransportRequest): TransportRequestRow = TransportRequestRow(
    request = request.id.ifBlank { DASH },
    kvBytesRaw = request.kvBytes,
    chunksRaw = request.chunksTotal,
    retransmitsRaw = request.retransmits,
    importMsRaw = request.importMs,
    creditsRaw = request.credits,
    logLineRaw = request.logLine,
    firstToken = firstTokenText(request.firstTokenMs)
)

/** First-token latency text, e.g. `first token 42 ms`; a missing measurement stays [DASH]. */
internal fun firstTokenText(firstTokenMs: Long?): String =
    if (firstTokenMs == null) "first token $DASH" else "first token $firstTokenMs ms"

/** Human-readable byte count, e.g. `8 MiB`. Null or negative input is unknown, not zero. */
internal fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes < 0) return DASH
    if (bytes < BYTES_PER_UNIT) return "$bytes B"
    var value = bytes.toDouble()
    var unit = 0
    while (value >= BYTES_PER_UNIT && unit < BYTE_UNITS.lastIndex) {
        value /= BYTES_PER_UNIT
        unit++
    }
    val rounded = round(value * 10) / 10
    val text = if (rounded % 1.0 == 0.0) {
        rounded.toLong().toString()
    } else {
        String.format(Locale.ROOT, "%.1f", rounded)
    }
    return "$text ${BYTE_UNITS[unit]}"
}

/** Share of [value] in [max], clamped to `0.0..1.0`; unknown or non-positive input draws nothing. */
internal fun barFraction(value: Long?, max: Long?): Double {
    if (value == null || max == null) return 0.0
    if (value <= 0L || max <= 0L) return 0.0
    return (value.toDouble() / max.toDouble()).coerceIn(0.0, 1.0)
}

internal fun maxImportMs(requests: List<TransportRequest>): Long? =
    requests.mapNotNull { it.importMs }.maxOrNull()

/** Legend text, e.g. `prefill 1240 ms (98.0%) · import 26 ms (2.0%)`. */
internal fun budgetLegend(slices: List<BudgetSlice>): String =
    slices.joinToString(" · ") { slice -> "${slice.name} ${slice.ms} ms (${percentText(slice.percent)}%)" }
        .ifEmpty { NO_BUDGET }

internal fun percentText(percent: Double): String {
    val safe = if (percent.isNaN()) 0.0 else percent.coerceIn(0.0, 100.0)
    return String.format(Locale.ROOT, "%.1f", safe)
}

internal fun warningsSummary(warnings: List<String>): String =
    if (warnings.isEmpty()) "Warnings: none"
    else "Warnings (${warnings.size}): ${warnings.joinToString(" · ")}"

/** Compact header meta line; adds the dominant budget phase only when a budget exists. */
internal fun headerMetaLine(
    timestampMode: TimestampMode,
    requestCount: Int,
    warningCount: Int,
    slices: List<BudgetSlice>,
    transportKind: String? = null
): String {
    val kind = transportKind?.trim()?.takeIf { it.isNotEmpty() }
    val prefix = if (kind == null) "" else "transport: $kind · "
    val base = "${prefix}timestamps: ${timestampModeLabel(timestampMode)} · requests: $requestCount · warnings: $warningCount"
    val dominant = slices.maxByOrNull { it.percent } ?: return base
    return "$base · dominant: ${dominant.name} ${dominant.ms} ms (${percentText(dominant.percent)}%)"
}

/** Inline note under the per-request bars: empty-report hint or overflow counter. */
internal fun barNote(total: Int): String = when {
    total == 0 -> EMPTY_REPORT_NOTE
    total > MAX_BAR_ROWS -> "+${total - MAX_BAR_ROWS} more request(s) listed in the table below"
    else -> ""
}

internal fun timestampModeLabel(mode: TimestampMode): String = when (mode) {
    TimestampMode.NONE -> "none"
    TimestampMode.ISO -> "ISO 8601"
    TimestampMode.MONOTONIC -> "monotonic"
    TimestampMode.EPOCH_MS -> "epoch ms"
}

internal fun numberText(value: Number?): String = value?.toString() ?: DASH

/** Colours and geometry for the two bar widgets; touches the IDE colour layer only when a bar exists. */
private object BarStyle {
    val TRACK: Color = JBColor(0xE3E3E3, 0x3A3D3F)
    val FILL: Color = JBColor(0x4C78A8, 0x6A9BD1)
    const val RADIUS = 4
}

private sealed interface PanelState {
    /** Last NSYS-derived GPU summary; independent of which transport card is showing. */
    val nsysSummary: NsysBubbleSummary?

    data class Empty(val reason: String, override val nsysSummary: NsysBubbleSummary? = null) : PanelState
    data class Loaded(val view: TransportReportView, override val nsysSummary: NsysBubbleSummary? = null) : PanelState

    fun withNsysSummary(summary: NsysBubbleSummary?): PanelState = when (this) {
        is Empty -> copy(nsysSummary = summary)
        is Loaded -> copy(nsysSummary = summary)
    }
}

private class HeaderPanel : JPanel(BorderLayout()) {
    private val title = JBLabel().apply { font = font.deriveFont(Font.BOLD) }
    private val meta = JBLabel().apply { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
    private val warnings = JBLabel().apply { foreground = WARNING_COLOR }

    init {
        border = JBUI.Borders.empty(8, 10, 4, 10)
        val lines = JPanel(GridLayout(0, 1, 0, JBUI.scale(2))).apply {
            isOpaque = false
            add(title)
            add(meta)
            add(warnings)
        }
        add(lines, BorderLayout.CENTER)
    }

    fun render(view: TransportReportView) {
        title.text = "Transport · ${view.source}"
        title.toolTipText = view.source
        meta.text = view.metaLine
        warnings.text = view.warningsLine
        warnings.foreground = if (view.warnings.isEmpty()) {
            JBUI.CurrentTheme.ContextHelp.FOREGROUND
        } else {
            WARNING_COLOR
        }
        warnings.toolTipText = view.warnings.joinToString("\n").ifBlank { null }
    }

    private companion object {
        val WARNING_COLOR = JBColor(0xA05A00, 0xE0A458)
    }
}

/** Stacked horizontal bar of the phase budget; widths follow [BudgetSlice.percent]. */
private class StackedBar : JComponent() {
    private var slices: List<BudgetSlice> = emptyList()

    init {
        preferredSize = Dimension(JBUI.scale(360), JBUI.scale(18))
    }

    fun showSlices(slices: List<BudgetSlice>) {
        this.slices = slices
        isVisible = slices.isNotEmpty()
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = BarStyle.TRACK
            g2.fillRoundRect(0, 0, width, height, BarStyle.RADIUS, BarStyle.RADIUS)
            if (slices.isEmpty()) return
            var x = 0
            slices.forEachIndexed { index, slice ->
                val nextX = if (index == slices.lastIndex) width else x + (width * slice.percent / 100.0).toInt()
                g2.color = SLICE_COLORS[index % SLICE_COLORS.size]
                g2.fillRoundRect(x, 0, (nextX - x).coerceAtLeast(0), height, BarStyle.RADIUS, BarStyle.RADIUS)
                x = nextX
            }
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        val SLICE_COLORS: List<Color> = listOf(
            JBColor(0x4C78A8, 0x6A9BD1),
            JBColor(0xF2A03D, 0xE9B96E),
            JBColor(0x54A24B, 0x7FC47A),
            JBColor(0xE45756, 0xE8837F),
            JBColor(0x72B7B2, 0x8FD3CE),
            JBColor(0xB279A2, 0xC79BB8)
        )
    }
}

/** Single proportional fill; [fraction] is pre-clamped to `0.0..1.0`. */
private class FractionBar(fraction: Double) : JComponent() {
    private val fraction = fraction.coerceIn(0.0, 1.0)

    init {
        preferredSize = Dimension(JBUI.scale(160), JBUI.scale(12))
        minimumSize = Dimension(JBUI.scale(40), JBUI.scale(12))
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = BarStyle.TRACK
            g2.fillRoundRect(0, 0, width, height, BarStyle.RADIUS, BarStyle.RADIUS)
            val filled = (width * fraction).toInt()
            if (filled <= 0) return
            g2.color = BarStyle.FILL
            g2.fillRoundRect(0, 0, filled, height, BarStyle.RADIUS, BarStyle.RADIUS)
        } finally {
            g2.dispose()
        }
    }
}

private class RequestBarRow(row: TransportRequestRow, fraction: Double) : JPanel(BorderLayout(JBUI.scale(8), 0)) {
    init {
        isOpaque = false
        add(JBLabel(barRowLabel(row)).apply {
            preferredSize = Dimension(JBUI.scale(300), JBUI.scale(18))
            toolTipText = barRowLabel(row)
        }, BorderLayout.WEST)
        add(FractionBar(fraction), BorderLayout.CENTER)
        add(JBLabel(barRowValue(row)).apply {
            horizontalAlignment = SwingConstants.RIGHT
            preferredSize = Dimension(JBUI.scale(190), JBUI.scale(18))
            toolTipText = if (row.firstToken == firstTokenText(null)) FIRST_TOKEN_NOT_CARRIED else null
        }, BorderLayout.EAST)
    }

    private companion object {
        fun barRowLabel(row: TransportRequestRow): String =
            "#${row.request} · kv ${row.kvBytes} · segments ${row.chunks} · retx ${row.retransmits}"

        fun barRowValue(row: TransportRequestRow): String {
            val transfer = if (row.importMs == DASH) "transfer $DASH" else "transfer ${row.importMs} ms"
            return "$transfer · ${row.firstToken}"
        }
    }
}

/** Formats raw sort keys back to the exact table text, including [DASH] for missing values. */
private class RequestValueRenderer(private val column: Int) : DefaultTableCellRenderer() {
    override fun getTableCellRendererComponent(
        table: JTable?,
        value: Any?,
        isSelected: Boolean,
        hasFocus: Boolean,
        row: Int,
        column: Int
    ): Component {
        val numeric = value as? Long
        val text = when {
            numeric == null || numeric == TransportTableColumns.MISSING_SORT_KEY -> DASH
            this.column == 1 -> formatBytes(numeric)
            else -> numeric.toString()
        }
        return super.getTableCellRendererComponent(table, text, isSelected, hasFocus, row, column)
    }
}

private class RequestTableModel : AbstractTableModel() {
    private var rows: List<TransportRequestRow> = emptyList()

    fun updateRows(rows: List<TransportRequestRow>) {
        this.rows = rows
        fireTableDataChanged()
    }

    override fun getRowCount(): Int = rows.size

    override fun getColumnCount(): Int = TransportTableColumns.names.size

    override fun getColumnName(column: Int): String = TransportTableColumns.names[column]

    override fun getColumnClass(columnIndex: Int): Class<*> =
        if (TransportTableColumns.isNumeric(columnIndex)) Long::class.java else String::class.java

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any =
        TransportTableColumns.sortValue(rows[rowIndex], columnIndex)

    override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = false
}
