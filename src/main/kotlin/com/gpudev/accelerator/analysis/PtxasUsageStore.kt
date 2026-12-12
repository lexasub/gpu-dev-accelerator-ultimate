/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import java.io.File

/**
 * Bounded, thread-safe store of measured per-kernel resource usage.
 *
 * Entries are keyed by canonical source path and validated by a [Snapshot] of the file
 * (last-modified time + size). A lookup with a different snapshot drops the entry, so editing a
 * source file never leaves a hint quoting stale register/smem numbers. The store is a plain class
 * so the staleness and eviction rules unit-test without an IntelliJ fixture; the project service
 * ([PtxasUsageCache]) only adds lifecycle.
 */
class PtxasUsageStore(private val maxSources: Int = DEFAULT_MAX_SOURCES) {

    init {
        require(maxSources > 0) { "maxSources must be positive" }
    }

    /** Cheap fingerprint of the source file a capture was made from. */
    data class Snapshot(val lastModified: Long, val length: Long) {
        fun matches(other: Snapshot): Boolean = lastModified == other.lastModified && length == other.length

        companion object {
            fun of(file: File): Snapshot = Snapshot(file.lastModified(), file.length())
        }
    }

    private data class Entry(val snapshot: Snapshot, val usages: Map<String, PtxasResourceUsage.KernelUsage>)

    /** Access-ordered so re-reading a file keeps it hot while eviction drops the coldest source. */
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    @Synchronized
    fun store(sourcePath: String, snapshot: Snapshot, usages: Collection<PtxasResourceUsage.KernelUsage>) {
        if (usages.isEmpty()) return
        entries[canonicalKey(sourcePath)] = Entry(snapshot, usages.associateBy { it.kernelName })
        trim()
    }

    /** Usage of one source file, or an empty map when the file is unknown or changed. */
    @Synchronized
    fun lookup(sourcePath: String, snapshot: Snapshot): Map<String, PtxasResourceUsage.KernelUsage> {
        val key = canonicalKey(sourcePath)
        val entry = entries[key] ?: return emptyMap()
        if (!entry.snapshot.matches(snapshot)) {
            entries.remove(key)
            return emptyMap()
        }
        return entry.usages
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    private fun trim() {
        while (entries.size > maxSources) {
            val iterator = entries.keys.iterator()
            if (!iterator.hasNext()) return
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        /** Enough for a normal CUDA translation unit set without ever growing unbounded. */
        const val DEFAULT_MAX_SOURCES = 32

        /** Absolute, symlink-resolved path when possible; capture and lookup must agree. */
        fun canonicalKey(path: String): String {
            val file = File(path)
            return runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        }
    }
}
