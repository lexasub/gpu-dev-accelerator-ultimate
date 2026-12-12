package com.jakubjirak.gpudev.profilerui

import com.jakubjirak.gpudev.profilerui.model.NsysEvent
import com.jakubjirak.gpudev.profilerui.model.NsysEventKind
import com.jakubjirak.gpudev.profilerui.model.NsysReportModel
import com.intellij.ui.JBColor
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.event.MouseWheelEvent
import java.util.Locale
import javax.swing.JPanel

internal class TimelineCanvas(private val onKernelSelected: (NsysEvent) -> Unit) : JPanel() {
    private var report: NsysReportModel? = null
    var zoom = 1.0
    private var selectedEvent: NsysEvent? = null
    private var horizontalOffset = 0.0
    private var dragStart: Point? = null

    /** Notified when a shift-drag time range finishes; the range is normalised and non-empty. */
    var onRangeSelected: ((fromNs: Long, toNs: Long) -> Unit)? = null
    private var rangeAnchor: Double? = null
    private var rangeSelection: LongRange? = null
    private var suppressClick = false

    init {
        background = JBColor(0xFFFFFF, 0x202124)
        preferredSize = Dimension(1100, 300)
        toolTipText = "Timeline event · shift-drag to select a time range"
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (event.isShiftDown) {
                    rangeAnchor = timeAtX(event.x)
                    return
                }
                dragStart = event.point
            }

            override fun mouseReleased(event: MouseEvent) {
                val anchor = rangeAnchor
                if (anchor != null) {
                    finishRange(anchor, event.x)
                    return
                }
                val start = dragStart ?: return
                horizontalOffset = (horizontalOffset - (event.x - start.x) / width.toDouble()).coerceIn(0.0, 1.0)
                dragStart = null
                repaint()
            }

            override fun mouseClicked(event: MouseEvent) {
                if (suppressClick) {
                    suppressClick = false
                    return
                }
                eventAt(event.point)?.let { selectedEvent = it; repaint() }
            }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(event: MouseEvent) {
                val anchor = rangeAnchor ?: return
                val current = timeAtX(event.x) ?: return
                rangeSelection = spanOf(anchor, current)
                repaint()
            }
        })
        addMouseWheelListener { event: MouseWheelEvent ->
            zoom = (zoom * if (event.wheelRotation < 0) 1.2 else 1 / 1.2).coerceIn(0.1, 100.0)
            repaint()
        }
    }

    fun setReport(value: NsysReportModel?) {
        report = value
        selectedEvent = null
        horizontalOffset = 0.0
        rangeAnchor = null
        rangeSelection = null
        revalidate()
        repaint()
    }

    /** Drops the range selection without touching event selection. */
    fun clearRangeSelection() {
        rangeAnchor = null
        rangeSelection = null
        repaint()
    }

    private fun finishRange(anchor: Double, x: Int) {
        rangeAnchor = null
        suppressClick = true
        val current = timeAtX(x)
        val range = current?.let { spanOf(anchor, it) }?.takeIf { it.last > it.first }
        rangeSelection = range
        repaint()
        if (range != null) onRangeSelected?.invoke(range.first, range.last)
    }

    private fun spanOf(first: Double, second: Double): LongRange {
        val low = minOf(first, second).toLong()
        val high = maxOf(first, second).toLong()
        return low..high
    }

    /** Time in ns at an x coordinate inside the plot area, or null outside it. */
    private fun timeAtX(x: Int): Double? {
        val data = report ?: return null
        if (x !in AXIS_LEFT until width - 20) return null
        val range = visibleRange(data.durationNs)
        return range.first + (x - AXIS_LEFT).toDouble() / (width - 20 - AXIS_LEFT) * range.second
    }

    override fun getToolTipText(event: MouseEvent): String? = eventAt(event.point)?.let { item ->
        "${item.name} · ${item.durationNs} ns · ${item.lane}"
    }

    override fun paintComponent(graphics: Graphics) {
        super.paintComponent(graphics)
        val data = report ?: return
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val lanes = data.tracks.map { it.name }
        val left = AXIS_LEFT
        val right = width - 20
        val top = AXIS_TOP
        val laneByName = lanes.withIndex().associate { it.value to it.index }
        val visibleRange = visibleRange(data.durationNs)
        paintAxis(g, left, right, top - 12, visibleRange.first, visibleRange.second)
        lanes.forEachIndexed { index, name ->
            val y = top + index * LANE_HEIGHT
            g.color = if (index % 2 == 0) JBColor(0xF5F6F8, 0x282A2E) else background
            g.fillRect(0, y, width, LANE_HEIGHT)
            g.color = INK_MUTED
            g.font = font.deriveFont(Font.PLAIN, 11f)
            g.drawString(name.take(30), 8, y + 18)
        }
        rangeSelection?.let { range ->
            val lanesHeight = lanes.size * LANE_HEIGHT
            val x1 = timeToX(range.first.toDouble(), left, right, visibleRange).coerceIn(left, right)
            val x2 = timeToX(range.last.toDouble(), left, right, visibleRange).coerceIn(left, right)
            if (x2 > x1) {
                g.color = RANGE_COLOR
                g.fillRect(x1, top, x2 - x1, lanesHeight)
                g.color = INK_MUTED
                g.stroke = BasicStroke(
                    1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(4f, 4f), 0f
                )
                g.drawLine(x1, top, x1, top + lanesHeight)
                g.drawLine(x2, top, x2, top + lanesHeight)
                g.stroke = BasicStroke(1f)
            }
        }
        data.events.forEach { item ->
            val lane = laneByName[item.lane] ?: return@forEach
            val x1 = timeToX(item.startNs.toDouble(), left, right, visibleRange)
            val x2 = timeToX(item.endNs.toDouble(), left, right, visibleRange)
            if (x2 < left || x1 > right) return@forEach
            val y = top + lane * LANE_HEIGHT + 6
            g.color = eventColor(item.kind)
            val rect = java.awt.Rectangle(x1.coerceAtLeast(left), y, (x2 - x1).coerceAtLeast(3), 16)
            g.fillRoundRect(rect.x, rect.y, rect.width, rect.height, 4, 4)
            if (item == selectedEvent) {
                g.color = INK_PRIMARY
                g.stroke = BasicStroke(2f)
                g.drawRoundRect(rect.x, rect.y, rect.width, rect.height, 4, 4)
            }
            if (rect.width > 70) {
                g.color = INK_PRIMARY
                g.font = font.deriveFont(10f)
                g.drawString(item.name.take(18), rect.x + 5, y + 12)
            }
        }
        paintLegend(g, data)
        g.dispose()
    }

    /** Legend labels come from the kinds present in the report, not from a hardcoded API name. */
    private fun paintLegend(g: Graphics2D, data: NsysReportModel) {
        val kinds = data.events.map(NsysEvent::kind).distinct().sortedBy(NsysEventKind::ordinal)
        if (kinds.isEmpty()) return
        val baseline = height - 5
        g.font = font.deriveFont(Font.PLAIN, 10f)
        var x = 8
        kinds.forEach { kind ->
            g.color = eventColor(kind)
            g.fillRoundRect(x, baseline - 8, 10, 9, 2, 2)
            g.color = INK_MUTED
            g.drawString(kind.displayName, x + 14, baseline)
            x += 14 + g.fontMetrics.stringWidth(kind.displayName) + 14
        }
    }

    private fun paintAxis(g: Graphics2D, left: Int, right: Int, y: Int, start: Double, span: Double) {
        g.color = INK_MUTED
        g.stroke = BasicStroke(1f)
        g.drawLine(left, y, right, y)
        repeat(TICK_COUNT + 1) { tick ->
            val x = left + (right - left) * tick / TICK_COUNT
            val time = (start + span * tick / TICK_COUNT) / NS_PER_SECOND
            g.drawLine(x, y - 3, x, y + 4)
            g.font = font.deriveFont(10f)
            g.drawString(String.format(Locale.ROOT, "%.3f s", time), x - 20, y - 5)
        }
    }

    private fun eventAt(point: Point): NsysEvent? {
        val data = report ?: return null
        val laneIndex = ((point.y - AXIS_TOP) / LANE_HEIGHT).takeIf { it >= 0 } ?: return null
        val lane = data.tracks.getOrNull(laneIndex)?.name ?: return null
        if (point.x !in AXIS_LEFT until width - 20) return null
        val range = visibleRange(data.durationNs)
        val time = range.first + (point.x - AXIS_LEFT).toDouble() / (width - 20 - AXIS_LEFT) * range.second
        return data.events.firstOrNull { it.lane == lane && time >= it.startNs && time <= it.endNs }
    }

    private fun visibleRange(duration: Long): Pair<Double, Double> {
        val span = (duration / zoom).coerceAtLeast(1.0)
        return (duration - span) * horizontalOffset to span
    }

    private fun timeToX(time: Double, left: Int, right: Int, range: Pair<Double, Double>): Int =
        left + ((time - range.first) / range.second * (right - left)).toInt()

    private fun eventColor(kind: NsysEventKind): Color = when (kind) {
        NsysEventKind.KERNEL -> KERNEL_COLOR
        NsysEventKind.MEMCPY -> COPY_COLOR
        NsysEventKind.CUDA_API -> API_COLOR
        NsysEventKind.API -> API_COLOR
        NsysEventKind.GPU_WORK -> GPU_WORK_COLOR
    }

    private fun selectEvent(event: NsysEvent?) {
        selectedEvent = event
        event?.takeIf { it.kind == NsysEventKind.KERNEL }?.let(onKernelSelected)
        repaint()
    }

    fun selectFromTable(event: NsysEvent?) = selectEvent(event)

    companion object {
        private const val AXIS_LEFT = 210
        private const val AXIS_TOP = 34
        private const val LANE_HEIGHT = 28
        private const val TICK_COUNT = 6
        private const val NS_PER_SECOND = 1e9
        private val INK_PRIMARY = JBColor(0x252525, 0xFFFFFF)
        private val INK_MUTED = JBColor(0x686868, 0xC3C2B7)
        private val KERNEL_COLOR = JBColor(0x2A78D6, 0x3987E5)
        private val COPY_COLOR = JBColor(0xEB6834, 0xD95926)
        private val API_COLOR = JBColor(0x1BAF7A, 0x199E70)
        private val GPU_WORK_COLOR = JBColor(0x8B5CF6, 0xA78BFA)
        private val RANGE_COLOR = JBColor(Color(0x2A, 0x78, 0xD6, 0x30), Color(0x39, 0x87, 0xE5, 0x50))
    }
}
