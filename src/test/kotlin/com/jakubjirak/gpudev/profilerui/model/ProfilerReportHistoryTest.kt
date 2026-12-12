package com.jakubjirak.gpudev.profilerui.model

import com.gpudev.accelerator.profiling.ProfilerReportKind
import com.intellij.util.xmlb.XmlSerializer
import com.jakubjirak.gpudev.profilerui.ProfilerReportHistoryService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerReportHistoryTest {

    @Test
    fun `add puts the newest import first`() {
        val older = entry("/reports/a.ncu-rep", importedAt = 1_000)
        val newer = entry("/reports/b.ncu-rep", importedAt = 2_000)

        val history = ProfilerReportHistory.add(
            ProfilerReportHistory.add(emptyList(), older),
            newer
        )

        assertEquals(listOf(newer, older), history)
    }

    @Test
    fun `re-importing the same path deduplicates and refreshes the entry`() {
        val first = entry("/reports/run.ncu-rep", importedAt = 1_000, summary = "3 metrics")
        val refreshed = entry("/reports/run.ncu-rep", importedAt = 2_000, summary = "5 metrics")

        val history = ProfilerReportHistory.add(listOf(first), refreshed)

        assertEquals(listOf(refreshed), history)
        assertEquals("5 metrics", history.single().summary)
        assertEquals(2_000, history.single().importedAtEpochMs)
    }

    @Test
    fun `add trims the list to the limit and keeps the newest entries`() {
        val entries = (4 downTo 1).map { index -> entry("/reports/$index.ncu-rep", importedAt = index.toLong()) }
        val newest = entry("/reports/5.ncu-rep", importedAt = 5)

        val history = ProfilerReportHistory.add(entries, newest, limit = 3)

        assertEquals(listOf(newest, entries[0], entries[1]), history)
    }

    @Test
    fun `blank path and non-positive limit cannot grow the history`() {
        val existing = listOf(entry("/reports/a.ncu-rep"))

        assertEquals(existing, ProfilerReportHistory.add(existing, entry("  ")))
        assertEquals(emptyList<ProfilerReportHistoryEntry>(), ProfilerReportHistory.add(existing, entry("/x"), limit = 0))
    }

    @Test
    fun `remove drops exactly one path`() {
        val keep = entry("/reports/keep.ncu-rep")
        val drop = entry("/reports/drop.ncu-rep")

        assertEquals(listOf(keep), ProfilerReportHistory.remove(listOf(keep, drop), drop.path))
        assertEquals(listOf(keep, drop), ProfilerReportHistory.remove(listOf(keep, drop), "/reports/other.ncu-rep"))
    }

    @Test
    fun `forKind keeps only the requested report kind`() {
        val ncu = entry("/reports/a.ncu-rep", kind = ProfilerReportKind.NCU)
        val nsys = entry("/reports/a.nsys-rep", kind = ProfilerReportKind.NSYS)

        assertEquals(listOf(nsys), ProfilerReportHistory.forKind(listOf(ncu, nsys), ProfilerReportKind.NSYS))
    }

    @Test
    fun `an existing file reopens and a missing file is reported`() {
        val entry = entry("/reports/run.ncu-rep")

        val reopened = ProfilerReportHistory.reopenDecision(entry) { it == "/reports/run.ncu-rep" }
        val missing = ProfilerReportHistory.reopenDecision(entry) { false }

        assertTrue(reopened is ProfilerReportReopenDecision.Reopen)
        assertEquals(entry, (reopened as ProfilerReportReopenDecision.Reopen).entry)
        assertTrue(missing is ProfilerReportReopenDecision.Missing)
        assertTrue((missing as ProfilerReportReopenDecision.Missing).message.contains("/reports/run.ncu-rep"))
    }

    @Test
    fun `service persists the list through the IntelliJ state serializer`() {
        val service = ProfilerReportHistoryService()
        service.record("/reports/first.ncu-rep", ProfilerReportKind.NCU, "3 kernel metric(s)", now = 1_000)
        service.record("/reports/run.nsys-rep", ProfilerReportKind.NSYS, "9 event(s)", now = 2_000)

        val restored = XmlSerializer.deserialize(
            XmlSerializer.serialize(service.state),
            ProfilerReportHistoryService.State::class.java
        )

        assertEquals(service.state.entries, restored.entries)
        assertEquals(listOf("/reports/run.nsys-rep", "/reports/first.ncu-rep"), restored.entries.map { it.path })
        assertEquals(ProfilerReportKind.NSYS, restored.entries.first().kind)
    }

    private fun entry(
        path: String,
        kind: ProfilerReportKind = ProfilerReportKind.NCU,
        importedAt: Long = 0L,
        summary: String = ""
    ) = ProfilerReportHistoryEntry(path, kind, importedAt, summary)
}
