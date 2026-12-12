package com.gpudev.profiler.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NsysAggregationTest {
    @Test
    fun `aggregates by name with count total average min and max sorted by total`() {
        val events = listOf(
            event("kernel_a", NsysEventKind.KERNEL, 0, 100),
            event("kernel_a", NsysEventKind.KERNEL, 200, 500),
            event("kernel_b", NsysEventKind.KERNEL, 600, 700)
        )

        val rows = NsysAggregates.byName(events)

        assertEquals(listOf("kernel_a", "kernel_b"), rows.map { it.name })
        val first = rows.first()
        assertEquals(2, first.count)
        assertEquals(400L, first.totalNs)
        assertEquals(200.0, first.averageNs, EPSILON)
        assertEquals(100L, first.minNs)
        assertEquals(300L, first.maxNs)
        assertEquals(listOf(NsysEventKind.KERNEL), first.kinds)
    }

    @Test
    fun `default kind filter keeps only kernel and GPU work events`() {
        val events = listOf(
            event("kernel_a", NsysEventKind.KERNEL, 0, 10),
            event("queue_work", NsysEventKind.GPU_WORK, 10, 30),
            event("cudaMalloc", NsysEventKind.CUDA_API, 30, 40),
            event("vkQueueSubmit", NsysEventKind.API, 40, 50),
            event("memcpy", NsysEventKind.MEMCPY, 50, 60)
        )

        assertEquals(
            setOf("kernel_a", "queue_work"),
            NsysAggregates.byName(events).map { it.name }.toSet()
        )
        assertEquals(
            setOf("kernel_a", "queue_work", "cudaMalloc", "vkQueueSubmit", "memcpy"),
            NsysAggregates.byName(events, NsysEventKind.values().toSet()).map { it.name }.toSet()
        )
    }

    @Test
    fun `empty report aggregates to an empty table`() {
        assertTrue(NsysAggregates.byName(emptyList()).isEmpty())
        assertTrue(NsysAggregates.byName(emptyList(), NsysEventKind.values().toSet()).isEmpty())
    }

    @Test
    fun `one-event report yields a single row whose stats all equal its duration`() {
        val rows = NsysAggregates.byName(listOf(event("only", NsysEventKind.KERNEL, 100, 250)))

        val row = rows.single()
        assertEquals("only", row.name)
        assertEquals(1, row.count)
        assertEquals(150L, row.totalNs)
        assertEquals(150.0, row.averageNs, EPSILON)
        assertEquals(150L, row.minNs)
        assertEquals(150L, row.maxNs)
    }

    @Test
    fun `one name spanning several kinds lists every contributing kind`() {
        val rows = NsysAggregates.byName(
            listOf(
                event("shared_name", NsysEventKind.KERNEL, 0, 20),
                event("shared_name", NsysEventKind.GPU_WORK, 20, 50)
            )
        )

        val row = rows.single()
        assertEquals(listOf(NsysEventKind.KERNEL, NsysEventKind.GPU_WORK), row.kinds)
        assertEquals(2, row.count)
        assertEquals(50L, row.totalNs)
    }

    @Test
    fun `selection stats include events whose start lies in the half-open range`() {
        val events = listOf(
            event("before", NsysEventKind.KERNEL, 0, 100),
            event("starts_on_lower_bound", NsysEventKind.KERNEL, 100, 200),
            event("inside", NsysEventKind.KERNEL, 150, 250),
            event("starts_on_upper_bound", NsysEventKind.KERNEL, 200, 300)
        )

        val stats = NsysAggregates.selectionStats(events, 100, 200)

        assertEquals(2, stats.eventCount)
        assertEquals(100L + 100L, stats.totalNs)
        assertEquals(100.0, stats.averageNs, EPSILON)
        assertEquals(100L, stats.minNs)
        assertEquals(100L, stats.maxNs)
        assertFalse(stats.isEmpty)
    }

    @Test
    fun `selection bounds are normalised and a zero-width range selects nothing`() {
        val events = listOf(event("k", NsysEventKind.KERNEL, 0, 100))

        val reversed = NsysAggregates.selectionStats(events, 100, 0)
        assertEquals(0L, reversed.fromNs)
        assertEquals(100L, reversed.toNs)
        assertEquals(1, reversed.eventCount)

        val empty = NsysAggregates.selectionStats(events, 50, 50)
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.eventCount)
        assertNull(empty.minNs)
        assertNull(empty.maxNs)
    }

    @Test
    fun `selection stats on an empty report are empty and safe`() {
        val stats = NsysAggregates.selectionStats(emptyList(), 0, 1_000)

        assertTrue(stats.isEmpty)
        assertEquals(0, stats.eventCount)
        assertEquals(0L, stats.totalNs)
        assertEquals(0.0, stats.averageNs, EPSILON)
        assertNull(stats.minNs)
        assertNull(stats.maxNs)
    }

    @Test
    fun `selection stats respect the active kind filter`() {
        val events = listOf(
            event("kernel_a", NsysEventKind.KERNEL, 10, 60),
            event("queue_work", NsysEventKind.GPU_WORK, 20, 30),
            event("cudaMalloc", NsysEventKind.CUDA_API, 30, 40),
            event("memcpy", NsysEventKind.MEMCPY, 50, 60)
        )

        val gpuWork = NsysAggregates.selectionStats(events, 0, 1_000, NsysAggregates.defaultKinds)
        assertEquals(2, gpuWork.eventCount)
        assertEquals(50L + 10L, gpuWork.totalNs)

        val all = NsysAggregates.selectionStats(events, 0, 1_000, NsysAggregates.allKinds)
        assertEquals(4, all.eventCount)

        val apiOnly = NsysAggregates.selectionStats(events, 0, 1_000, setOf(NsysEventKind.CUDA_API))
        assertEquals(1, apiOnly.eventCount)
        assertEquals(10L, apiOnly.totalNs)

        val none = NsysAggregates.selectionStats(events, 0, 1_000, emptySet())
        assertTrue(none.isEmpty)
    }

    @Test
    fun `empty range with a kind filter stays empty and keeps normalised bounds`() {
        val events = listOf(event("kernel", NsysEventKind.KERNEL, 100, 200))

        val stats = NsysAggregates.selectionStats(events, 500, 500, NsysAggregates.defaultKinds)

        assertTrue(stats.isEmpty)
        assertEquals(500L, stats.fromNs)
        assertEquals(500L, stats.toNs)
        assertEquals(0, stats.eventCount)
    }

    @Test
    fun `kind filter combination counts only events that start in the range`() {
        val events = listOf(
            event("overlaps_but_starts_earlier", NsysEventKind.KERNEL, 0, 500),
            event("starts_inside", NsysEventKind.KERNEL, 150, 200),
            event("starts_on_upper_bound", NsysEventKind.KERNEL, 300, 400),
            event("non_kernel_inside", NsysEventKind.MEMCPY, 160, 180)
        )

        val stats = NsysAggregates.selectionStats(events, 100, 300, NsysAggregates.defaultKinds)

        assertEquals(1, stats.eventCount)
        assertEquals(50L, stats.totalNs)
    }

    @Test
    fun `scope labels describe the aggregate and selection scope`() {
        assertEquals("all event kinds", NsysAggregates.scopeLabel(NsysAggregates.allKinds))
        assertEquals("kernel/GPU-work events only", NsysAggregates.scopeLabel(NsysAggregates.defaultKinds))
        assertEquals("memcpy events only", NsysAggregates.scopeLabel(setOf(NsysEventKind.MEMCPY)))
        assertEquals(
            "memcpy, api events only",
            NsysAggregates.scopeLabel(setOf(NsysEventKind.MEMCPY, NsysEventKind.API))
        )
        assertEquals(
            "kernel/GPU-work events only",
            NsysAggregates.scopeLabel(setOf(NsysEventKind.GPU_WORK, NsysEventKind.KERNEL))
        )
        assertEquals("no event kinds", NsysAggregates.scopeLabel(emptySet()))
    }

    @Test
    fun `aggregate table projection exposes the documented columns`() {
        val row = NsysKernelAggregate(
            name = "kernel_a",
            kinds = listOf(NsysEventKind.KERNEL, NsysEventKind.GPU_WORK),
            count = 3,
            totalNs = 300,
            averageNs = 100.0,
            minNs = 50,
            maxNs = 150
        )

        assertEquals(7, NsysAggregateTableProjection.columnCount)
        assertEquals(
            listOf("Name", "Kind", "Count", "Total (ns)", "Avg (ns)", "Min (ns)", "Max (ns)"),
            (0 until 7).map(NsysAggregateTableProjection::columnName)
        )
        assertEquals("kernel_a", NsysAggregateTableProjection.valueAt(row, 0))
        assertEquals("Kernel, GPU work", NsysAggregateTableProjection.valueAt(row, 1))
        assertEquals(3, NsysAggregateTableProjection.valueAt(row, 2))
        assertEquals(300L, NsysAggregateTableProjection.valueAt(row, 3))
        assertEquals(100.0, NsysAggregateTableProjection.valueAt(row, 4))
        assertFalse(NsysAggregateTableProjection.isNumeric(1))
        assertTrue(NsysAggregateTableProjection.isNumeric(2))
    }

    @Test
    fun `duration formatting switches units at noon-ambiguous boundaries`() {
        assertEquals("999 ns", NsysDurationFormat.humanNs(999))
        assertEquals("1.500 μs", NsysDurationFormat.humanNs(1_500))
        assertEquals("2.000 ms", NsysDurationFormat.humanNs(2_000_000))
        assertEquals("1.250 s", NsysDurationFormat.humanNs(1_250_000_000))
    }

    private companion object {
        const val EPSILON = 1e-9

        fun event(name: String, kind: NsysEventKind, startNs: Long, endNs: Long): NsysEvent =
            NsysEvent(name, kind, startNs, endNs, "lane", emptyMap())
    }
}
