package com.gpudev.profiler.nsys

import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.model.NsysReportModel
import com.intellij.ui.JBColor
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.event.MouseWheelEvent
import java.util.Locale
import javax.swing.JPanel
import kotlin.text.get

// A timeline component keeps painting, zoom and mouse-interaction helpers together on purpose:
// they all share the same plot geometry state, so splitting it would only spread that state around.
@Suppress("TooManyFunctions")
internal class TimelineCanvas(private val onKernelSelected: (NsysEvent) -> Unit) : JPanel() {
    private var report: NsysReportModel? = null

    /**
     * Global zoom factor driven by the toolbar slider (1.0 = whole report). Assigning it drops a
     * range zoom, so the slider always acts as the coarse zoom-out control.
     */
    var zoom = 1.0
        set(value) {
            field = value.coerceIn(MIN_ZOOM, MAX_ZOOM)
            zoomWindow = null
            repaint()
        }

    /** Explicit window set by "Zoom to range"; `null` means the [zoom]/offset model is active. */
    private var zoomWindow: NsysTimeWindow? = null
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
                dragStart = null
                val data = report
                val window = zoomWindow
                if (data != null && window != null) {
                    val plotWidth = (width - 20 - AXIS_LEFT).coerceAtLeast(1)
                    zoomWindow = NsysZoom.pan(data.durationNs, window, -(event.x - start.x) / plotWidth.toDouble())
                } else {
                    horizontalOffset = (horizontalOffset - (event.x - start.x) / width.toDouble()).coerceIn(0.0, 1.0)
                }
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
            val factor = if (event.wheelRotation < 0) 1.2 else 1 / 1.2
            val window = zoomWindow
            val data = report
            if (window != null && data != null) {
                val plotWidth = (width - 20 - AXIS_LEFT).coerceAtLeast(1)
                val anchor = ((event.x - AXIS_LEFT).toDouble() / plotWidth).coerceIn(0.0, 1.0)
                zoomWindow = NsysZoom.zoomAround(data.durationNs, window, factor, anchor)
                repaint()
            } else {
                zoom = zoom * factor
            }
        }
    }

    fun setReport(value: NsysReportModel?) {
        report = value
        selectedEvent = null
        horizontalOffset = 0.0
        rangeAnchor = null
        rangeSelection = null
        zoomWindow = null
        revalidate()
        repaint()
    }

    /** Drops the range selection without touching event selection or zoom. */
    fun clearRangeSelection() {
        rangeAnchor = null
        rangeSelection = null
        repaint()
    }

    /** True when the timeline shows a zoomed-to-range window rather than the whole report. */
    val isRangeZoomed: Boolean get() = zoomWindow != null

    /** The shift-drag selection, if one exists; used to enable "Zoom to range". */
    val selectedRange: LongRange? get() = rangeSelection

    /**
     * Zooms the visible window to the shift-drag selection and keeps that selection highlighted.
     * Returns `false` when there is no non-empty range to zoom to yet.
     */
    fun zoomToRange(): Boolean {
        val data = report ?: return false
        val range = rangeSelection ?: return false
        val window = NsysZoom.zoomTo(data.durationNs, range.first, range.last) ?: return false
        zoomWindow = window
        repaint()
        return true
    }

    /** Restores the whole report; the range selection, if any, stays for re-zooming. */
    fun resetZoom() {
        if (zoomWindow == null) return
        zoomWindow = null
        horizontalOffset = 0.0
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
        val frame = PlotFrame(left, right, visibleRange.first, visibleRange.second)
        paintAxis(g, frame, top - 12)
        lanes.forEachIndexed { index, name ->
            val y = top + index * LANE_HEIGHT
            g.color = if (index % 2 == 0) JBColor(0xF5F6F8, 0x282A2E) else background
            g.fillRect(0, y, width, LANE_HEIGHT)
            g.color = INK_MUTED
            g.font = font.deriveFont(Font.PLAIN, 11f)
            g.drawString(name.take(30), 8, y + 18)
        }
        paintSelection(g, frame, top, lanes.size * LANE_HEIGHT)
        data.events.forEach { item ->
            val lane = laneByName[item.lane] ?: return@forEach
            val x1 = timeToX(item.startNs.toDouble(), frame)
            val x2 = timeToX(item.endNs.toDouble(), frame)
            if (x2 < left || x1 > right) return@forEach
            val y = top + lane * LANE_HEIGHT + 6
            g.color = eventColor(item.kind)
            // Clip to the plot before computing width: a zoomed window can push times far outside
            // the int range, and `x2 - x1` would overflow.
            val rectX1 = x1.coerceIn(left, right)
            val rectX2 = x2.coerceIn(left, right)
            val rect = Rectangle(rectX1, y, (rectX2 - rectX1).coerceAtLeast(3), 16)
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

    /** Paints the shift-drag selection band and its dashed edges. */
    private fun paintSelection(g: Graphics2D, frame: PlotFrame, top: Int, lanesHeight: Int) {
        val range = rangeSelection ?: return
        val x1 = timeToX(range.first.toDouble(), frame).coerceIn(frame.left, frame.right)
        val x2 = timeToX(range.last.toDouble(), frame).coerceIn(frame.left, frame.right)
        if (x2 <= x1) return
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

    private fun paintAxis(g: Graphics2D, frame: PlotFrame, y: Int) {
        g.color = INK_MUTED
        g.stroke = BasicStroke(1f)
        g.drawLine(frame.left, y, frame.right, y)
        repeat(TICK_COUNT + 1) { tick ->
            val x = frame.left + (frame.right - frame.left) * tick / TICK_COUNT
            val time = (frame.start + frame.span * tick / TICK_COUNT) / NS_PER_SECOND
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
        zoomWindow?.let { return it.fromNs.toDouble() to it.spanNs.toDouble() }
        val span = (duration / zoom).coerceAtLeast(1.0)
        return (duration - span) * horizontalOffset to span
    }

    private fun timeToX(time: Double, frame: PlotFrame): Int =
        frame.left + ((time - frame.start) / frame.span * (frame.right - frame.left)).toInt()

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
        private const val MIN_ZOOM = 0.1
        private const val MAX_ZOOM = 100.0
        private val INK_PRIMARY = JBColor(0x252525, 0xFFFFFF)
        private val INK_MUTED = JBColor(0x686868, 0xC3C2B7)
        private val KERNEL_COLOR = JBColor(0x2A78D6, 0x3987E5)
        private val COPY_COLOR = JBColor(0xEB6834, 0xD95926)
        private val API_COLOR = JBColor(0x1BAF7A, 0x199E70)
        private val GPU_WORK_COLOR = JBColor(0x8B5CF6, 0xA78BFA)
        private val RANGE_COLOR = JBColor(Color(0x2A, 0x78, 0xD6, 0x30), Color(0x39, 0x87, 0xE5, 0x50))
    }
}

/** Horizontal plot geometry plus the visible time span, shared by the axis, selection and events. */
private class PlotFrame(val left: Int, val right: Int, val start: Double, val span: Double)
