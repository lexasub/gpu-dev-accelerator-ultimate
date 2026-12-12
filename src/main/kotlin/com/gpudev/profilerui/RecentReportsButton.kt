package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.ProfilerReportKind
import com.jakubjirak.gpudev.profilerui.model.ProfilerReportHistory
import com.jakubjirak.gpudev.profilerui.model.ProfilerReportHistoryEntry
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.JButton
import javax.swing.JMenuItem
import javax.swing.JPopupMenu

/**
 * "Recent…" button that lists this panel's kind of remembered imports in a popup.
 *
 * The list is read when the popup opens, so a fresh import shows up without extra wiring.
 * Missing files are not filtered out here: picking one reports it and removes the dead entry
 * through [onSelected]'s handler.
 */
internal class RecentReportsButton(
    private val kind: ProfilerReportKind,
    private val reports: () -> List<ProfilerReportHistoryEntry>,
    private val onSelected: (ProfilerReportHistoryEntry) -> Unit
) : JButton("Recent…") {

    init {
        toolTipText = "Re-open a recently imported ${kind.title} report. " +
            "Entries whose file is gone are reported and removed."
        addActionListener { showMenu() }
    }

    private fun showMenu() {
        val entries = ProfilerReportHistory.forKind(reports(), kind)
        val popup = JPopupMenu()
        if (entries.isEmpty()) {
            popup.add(JMenuItem("No recent ${kind.title} reports").apply { isEnabled = false })
        } else {
            entries.forEach { entry ->
                popup.add(JMenuItem(recentReportLabel(entry)).apply {
                    toolTipText = buildString {
                        append(entry.path)
                        if (entry.summary.isNotBlank()) append('\n').append(entry.summary)
                    }
                    addActionListener { onSelected(entry) }
                })
            }
        }
        popup.show(this, 0, height)
    }
}

/** `name · timestamp — summary`, so a popup row identifies the report without opening it. */
internal fun recentReportLabel(entry: ProfilerReportHistoryEntry): String = buildString {
    append(File(entry.path).name.ifBlank { entry.path })
    append(" · ")
    append(recentImportTime(entry.importedAtEpochMs))
    if (entry.summary.isNotBlank()) {
        append(" — ")
        append(entry.summary)
    }
}

/** Local, minute-resolution timestamp; `0` means the entry predates timestamp recording. */
internal fun recentImportTime(epochMs: Long): String =
    if (epochMs <= 0L) {
        "unknown time"
    } else {
        Instant.ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(RECENT_TIME_FORMAT)
    }

private val RECENT_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
