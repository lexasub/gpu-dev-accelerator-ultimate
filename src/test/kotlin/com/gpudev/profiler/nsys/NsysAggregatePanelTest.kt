/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.nsys

import com.gpudev.profiler.model.NsysAggregateTableProjection
import com.gpudev.profiler.model.NsysAggregates
import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.model.NsysKernelAggregate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Contract tests for the pure table projection behind [NsysAggregatePanel].
 *
 * The panel's nested table model is private and cannot be constructed without instantiating
 * Swing widgets, but it does no work of its own: rows come from [NsysAggregates.byName] and
 * every cell comes from [NsysAggregateTableProjection]. These tests pin exactly that surface —
 * row order, duplicate-name folding, column layout and cell types — so the panel cannot drift
 * from the projection it renders.
 */
class NsysAggregatePanelTest {
    @Test
    fun `empty input projects to an empty table with headers ready`() {
        val rows = NsysAggregates.byName(emptyList())

        assertTrue(rows.isEmpty())
        assertEquals(7, NsysAggregateTableProjection.columnCount)
        assertEquals("Name", NsysAggregateTableProjection.columnName(0))
        assertEquals("Max (ns)", NsysAggregateTableProjection.columnName(6))
    }

    @Test
    fun `rows sort by total GPU time descending and ties break by name`() {
        val events = listOf(
            event("beta", NsysEventKind.KERNEL, 0, 100),
            event("alpha", NsysEventKind.KERNEL, 0, 100),
            event("gamma", NsysEventKind.KERNEL, 0, 500),
            event("delta", NsysEventKind.KERNEL, 100, 160)
        )

        val rows = NsysAggregates.byName(events)

        assertEquals(listOf("gamma", "alpha", "beta", "delta"), rows.map { it.name })
        assertEquals(listOf(500L, 100L, 100L, 60L), rows.map { it.totalNs })
    }

    @Test
    fun `repeated aggregation yields the same row order`() {
        val events = listOf(
            event("b", NsysEventKind.KERNEL, 0, 10),
            event("a", NsysEventKind.GPU_WORK, 0, 10),
            event("c", NsysEventKind.KERNEL, 0, 30)
        )

        assertEquals(
            NsysAggregates.byName(events).map { it.name },
            NsysAggregates.byName(events).map { it.name }
        )
    }

    @Test
    fun `duplicate event names collapse into one row with full stats`() {
        val events = listOf(
            event("kernel_a", NsysEventKind.KERNEL, 0, 100),
            event("kernel_a", NsysEventKind.KERNEL, 200, 500),
            event("kernel_a", NsysEventKind.KERNEL, 600, 700)
        )

        val row = NsysAggregates.byName(events).single()

        assertEquals("kernel_a", row.name)
        assertEquals(1, NsysAggregates.byName(events).size)
        assertEquals(3, row.count)
        assertEquals(500L, row.totalNs)
        assertEquals(500.0 / 3.0, row.averageNs, EPSILON)
        assertEquals(100L, row.minNs)
        assertEquals(300L, row.maxNs)
    }

    @Test
    fun `one name across kinds keeps every kind in enum order for the kind cell`() {
        val events = listOf(
            event("shared", NsysEventKind.GPU_WORK, 0, 40),
            event("shared", NsysEventKind.KERNEL, 0, 20),
            event("shared", NsysEventKind.GPU_WORK, 50, 60)
        )

        val row = NsysAggregates.byName(events).single()

        assertEquals(listOf(NsysEventKind.KERNEL, NsysEventKind.GPU_WORK), row.kinds)
        assertEquals("Kernel, GPU work", NsysAggregateTableProjection.valueAt(row, 1))
    }

    @Test
    fun `default scope hides API and memcpy events from the table`() {
        val events = listOf(
            event("kernel_a", NsysEventKind.KERNEL, 0, 10),
            event("queue_work", NsysEventKind.GPU_WORK, 10, 30),
            event("cudaMalloc", NsysEventKind.CUDA_API, 30, 40),
            event("vkQueueSubmit", NsysEventKind.API, 40, 50),
            event("memcpy", NsysEventKind.MEMCPY, 50, 60)
        )

        assertEquals(
            listOf("queue_work", "kernel_a"),
            NsysAggregates.byName(events).map { it.name }
        )
    }

    @Test
    fun `cells follow the panel column order`() {
        val row = NsysKernelAggregate(
            name = "kernel_a",
            kinds = listOf(NsysEventKind.KERNEL, NsysEventKind.GPU_WORK),
            count = 3,
            totalNs = 300,
            averageNs = 100.0,
            minNs = 50,
            maxNs = 150
        )

        assertEquals(
            listOf("Name", "Kind", "Count", "Total (ns)", "Avg (ns)", "Min (ns)", "Max (ns)"),
            (0 until NsysAggregateTableProjection.columnCount).map(NsysAggregateTableProjection::columnName)
        )
        assertEquals(
            listOf("kernel_a", "Kernel, GPU work", 3, 300L, 100.0, 50L, 150L),
            cells(row)
        )
    }

    @Test
    fun `numeric flag agrees with the value types the table receives`() {
        val row = NsysAggregates.byName(listOf(event("kernel", NsysEventKind.KERNEL, 0, 100))).single()

        assertEquals(
            listOf(false, false, true, true, true, true, true),
            (0 until NsysAggregateTableProjection.columnCount).map(NsysAggregateTableProjection::isNumeric)
        )
        assertEquals(
            listOf(
                String::class.java,
                String::class.java,
                Integer::class.java,
                java.lang.Long::class.java,
                java.lang.Double::class.java,
                java.lang.Long::class.java,
                java.lang.Long::class.java
            ),
            cells(row).map { it.javaClass }
        )
    }

    @Test
    fun `unknown columns are rejected instead of returning a silent default`() {
        val row = NsysAggregates.byName(listOf(event("kernel", NsysEventKind.KERNEL, 0, 100))).single()

        assertThrows(IndexOutOfBoundsException::class.java) {
            NsysAggregateTableProjection.valueAt(row, NsysAggregateTableProjection.columnCount)
        }
        assertThrows(IndexOutOfBoundsException::class.java) {
            NsysAggregateTableProjection.valueAt(row, -1)
        }
        assertThrows(IndexOutOfBoundsException::class.java) {
            NsysAggregateTableProjection.columnName(-1)
        }
    }

    @Test
    fun `name and kind columns stay text so the sorter compares them as strings`() {
        val rows = NsysAggregates.byName(
            listOf(
                event("zeta", NsysEventKind.KERNEL, 0, 10),
                event("alpha", NsysEventKind.KERNEL, 0, 10)
            )
        )

        for (row in rows) {
            assertFalse(NsysAggregateTableProjection.isNumeric(0))
            assertFalse(NsysAggregateTableProjection.isNumeric(1))
            assertTrue(NsysAggregateTableProjection.isNumeric(NsysAggregateTableProjection.columnCount - 1))
            assertTrue(NsysAggregateTableProjection.valueAt(row, 0) is String)
        }
    }

    private companion object {
        const val EPSILON = 1e-9

        fun event(name: String, kind: NsysEventKind, startNs: Long, endNs: Long): NsysEvent =
            NsysEvent(name, kind, startNs, endNs, "GPU 0 · queue 2", emptyMap())

        fun cells(row: NsysKernelAggregate): List<Any> =
            (0 until NsysAggregateTableProjection.columnCount)
                .map { NsysAggregateTableProjection.valueAt(row, it) }
    }
}
