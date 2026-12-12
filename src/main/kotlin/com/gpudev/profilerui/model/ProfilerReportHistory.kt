package com.jakubjirak.gpudev.profilerui.model

import com.gpudev.accelerator.profiling.ProfilerReportKind

/**
 * One remembered profiler import: what was imported, when, and a short summary to recognise it.
 *
 * The properties are mutable with defaults so the IntelliJ state serializer can restore the
 * entry from project XML without a custom converter (same pattern as `ToolchainProfile`).
 */
data class ProfilerReportHistoryEntry(
    var path: String = "",
    var kind: ProfilerReportKind = ProfilerReportKind.NCU,
    var importedAtEpochMs: Long = 0L,
    var summary: String = ""
)

/** What the UI should do when the user picks a remembered report. */
sealed interface ProfilerReportReopenDecision {
    /** The file is readable now; import it through the normal import service. */
    data class Reopen(val entry: ProfilerReportHistoryEntry) : ProfilerReportReopenDecision

    /** The file is gone; show [message] and drop the dead entry instead of linking to nothing. */
    data class Missing(
        val entry: ProfilerReportHistoryEntry,
        val message: String
    ) : ProfilerReportReopenDecision
}

/**
 * Pure recent-imports list logic; no IDE types, so it is unit-testable.
 *
 * The history is newest-first and deduplicated by path: importing the same report again moves it
 * to the top and refreshes its timestamp/summary instead of adding a duplicate row.
 */
object ProfilerReportHistory {
    /** Number of remembered reports; small enough to stay a quick-access list, not an archive. */
    const val DEFAULT_LIMIT: Int = 10

    /**
     * Puts [entry] at the front, replacing any earlier entry with the same trimmed [path], then
     * trims the list to [limit] entries.
     *
     * A blank path is ignored (nothing to re-open) and returns [existing] unchanged. A non-positive
     * [limit] keeps nothing.
     */
    fun add(
        existing: List<ProfilerReportHistoryEntry>,
        entry: ProfilerReportHistoryEntry,
        limit: Int = DEFAULT_LIMIT
    ): List<ProfilerReportHistoryEntry> {
        val path = entry.path.trim()
        if (path.isBlank()) return existing
        val newest = entry.copy(path = path)
        val deduplicated = existing.filter { it.path.trim() != path }
        return (listOf(newest) + deduplicated).take(limit.coerceAtLeast(0))
    }

    /** Drops the entry with [path] without touching the order of the rest. */
    fun remove(
        existing: List<ProfilerReportHistoryEntry>,
        path: String
    ): List<ProfilerReportHistoryEntry> {
        val target = path.trim()
        return existing.filter { it.path.trim() != target }
    }

    /** Entries of one report kind, preserving newest-first order. */
    fun forKind(
        entries: List<ProfilerReportHistoryEntry>,
        kind: ProfilerReportKind
    ): List<ProfilerReportHistoryEntry> = entries.filter { it.kind == kind }

    /**
     * Missing files are never silently treated as re-openable: the entry is reported as
     * [ProfilerReportReopenDecision.Missing] so the caller can show a message and remove it.
     * A blank path counts as missing.
     */
    fun reopenDecision(
        entry: ProfilerReportHistoryEntry,
        exists: (String) -> Boolean
    ): ProfilerReportReopenDecision {
        val path = entry.path.trim()
        return if (path.isNotEmpty() && exists(path)) {
            ProfilerReportReopenDecision.Reopen(entry)
        } else {
            ProfilerReportReopenDecision.Missing(
                entry,
                "Report file no longer exists: ${entry.path}"
            )
        }
    }
}
