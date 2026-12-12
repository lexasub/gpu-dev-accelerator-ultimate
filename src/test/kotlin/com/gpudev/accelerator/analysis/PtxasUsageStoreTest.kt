/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PtxasUsageStoreTest {

    private val kernel = PtxasResourceUsage.KernelUsage("_Z6kernelPf", "kernel", 32, 384)
    private val other = PtxasResourceUsage.KernelUsage("_Z5otherPf", "other", 24, 0)
    private val arch = "sm_86"

    @Test
    fun `lookup returns facts for an unchanged source`() {
        val store = PtxasUsageStore()
        val snapshot = PtxasUsageStore.Snapshot(lastModified = 1000, length = 42)

        store.store("/repo/kernel.cu", arch, snapshot, listOf(kernel, other))

        assertEquals(2, store.lookup("/repo/kernel.cu", arch, snapshot).size)
        assertEquals(32, store.lookup("/repo/kernel.cu", arch, snapshot)["kernel"]?.registersPerThread)
    }

    @Test
    fun `editing the source invalidates the entry on the next lookup`() {
        val store = PtxasUsageStore()
        store.store("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1000, 42), listOf(kernel))

        assertTrue(store.lookup("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1001, 42)).isEmpty())
        assertEquals(0, store.size())

        store.store("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1001, 43), listOf(other))
        assertEquals(
            24,
            store.lookup("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1001, 43))["other"]?.registersPerThread
        )
    }

    @Test
    fun `a same-length edit with a new timestamp is stale too`() {
        val store = PtxasUsageStore()
        store.store("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1000, 42), listOf(kernel))

        assertTrue(store.lookup("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(2000, 42)).isEmpty())
    }

    @Test
    fun `switching the arch never reuses another arch's measurement`() {
        val store = PtxasUsageStore()
        val snapshot = PtxasUsageStore.Snapshot(1000, 42)
        store.store("/repo/kernel.cu", "sm_86", snapshot, listOf(kernel))

        assertTrue(store.lookup("/repo/kernel.cu", "sm_120", snapshot).isEmpty())

        // The original capture is still available for the arch it was measured on.
        assertEquals(32, store.lookup("/repo/kernel.cu", "sm_86", snapshot)["kernel"]?.registersPerThread)
    }

    @Test
    fun `equivalent arch spellings hit the same entry`() {
        val store = PtxasUsageStore()
        val snapshot = PtxasUsageStore.Snapshot(1000, 42)
        store.store("/repo/kernel.cu", "sm_86", snapshot, listOf(kernel))

        assertEquals(1, store.lookup("/repo/kernel.cu", "compute_86a", snapshot).size)
        assertEquals(1, store.lookup("/repo/kernel.cu", "8.6", snapshot).size)
        assertEquals(1, store.lookup("/repo/kernel.cu", " -arch=sm_86 ", snapshot).size)
    }

    @Test
    fun `a blank arch is its own bucket, not a wildcard`() {
        val store = PtxasUsageStore()
        val snapshot = PtxasUsageStore.Snapshot(1000, 42)
        store.store("/repo/kernel.cu", "", snapshot, listOf(kernel))

        assertEquals(1, store.lookup("/repo/kernel.cu", null, snapshot).size)
        assertEquals(1, store.lookup("/repo/kernel.cu", "   ", snapshot).size)
        assertTrue(store.lookup("/repo/kernel.cu", "sm_86", snapshot).isEmpty())

        val otherArch = PtxasUsageStore()
        otherArch.store("/repo/kernel.cu", "sm_86", snapshot, listOf(kernel))
        assertTrue(otherArch.lookup("/repo/kernel.cu", "", snapshot).isEmpty())
    }

    @Test
    fun `the store is bounded and evicts the coldest source`() {
        val store = PtxasUsageStore(maxEntries = 3)
        repeat(5) { index ->
            store.store(
                "/repo/kernel$index.cu",
                arch,
                PtxasUsageStore.Snapshot(index.toLong(), 10),
                listOf(kernel)
            )
        }

        assertEquals(3, store.size())
        assertTrue(store.lookup("/repo/kernel0.cu", arch, PtxasUsageStore.Snapshot(0, 10)).isEmpty())
        assertTrue(store.lookup("/repo/kernel1.cu", arch, PtxasUsageStore.Snapshot(1, 10)).isEmpty())
        assertEquals(1, store.lookup("/repo/kernel4.cu", arch, PtxasUsageStore.Snapshot(4, 10)).size)
    }

    @Test
    fun `reading a source keeps it hot for eviction`() {
        val store = PtxasUsageStore(maxEntries = 2)
        store.store("/repo/a.cu", arch, PtxasUsageStore.Snapshot(1, 1), listOf(kernel))
        store.store("/repo/b.cu", arch, PtxasUsageStore.Snapshot(2, 2), listOf(kernel))
        // Touch a so b becomes the coldest entry.
        store.lookup("/repo/a.cu", arch, PtxasUsageStore.Snapshot(1, 1))
        store.store("/repo/c.cu", arch, PtxasUsageStore.Snapshot(3, 3), listOf(kernel))

        assertEquals(1, store.lookup("/repo/a.cu", arch, PtxasUsageStore.Snapshot(1, 1)).size)
        assertTrue(store.lookup("/repo/b.cu", arch, PtxasUsageStore.Snapshot(2, 2)).isEmpty())
    }

    @Test
    fun `an empty capture is ignored and clear empties the store`() {
        val store = PtxasUsageStore()
        store.store("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1, 1), emptyList())
        assertEquals(0, store.size())

        store.store("/repo/kernel.cu", arch, PtxasUsageStore.Snapshot(1, 1), listOf(kernel))
        assertEquals(1, store.size())
        store.clear()
        assertEquals(0, store.size())
    }

    @Test
    fun `relative and canonical paths resolve to the same key`() {
        val store = PtxasUsageStore()
        store.store("build/../kernel.cu", arch, PtxasUsageStore.Snapshot(1, 1), listOf(kernel))

        val canonical = PtxasUsageStore.canonicalKey("kernel.cu")
        assertEquals(1, store.lookup(canonical, arch, PtxasUsageStore.Snapshot(1, 1)).size)
    }
}
