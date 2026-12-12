/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import java.io.File

/**
 * Bounded, thread-safe store of measured per-kernel resource usage.
 *
 * Entries are keyed by canonical source path **and architecture identity**, and validated by a
 * [Snapshot] of the file (last-modified time + size). Register and shared-memory counts are
 * produced by `ptxas` for one `-arch`, so a measurement captured for `sm_86` must never answer a
 * lookup for `sm_120`: the architecture is part of the key, not the snapshot. A lookup with a
 * different snapshot drops the entry, so editing a source file never leaves a hint quoting stale
 * numbers. A blank `-arch` gets its own [UNKNOWN_ARCH] bucket instead of acting as a wildcard;
 * an unrecognized non-blank value is keyed by its lowercased spelling.
 *
 * The store is a plain class so the staleness and eviction rules unit-test without an IntelliJ
 * fixture; the project service ([PtxasUsageCache]) only adds lifecycle.
 */
class PtxasUsageStore(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    /** Cheap fingerprint of the source file a capture was made from. */
    data class Snapshot(val lastModified: Long, val length: Long) {
        fun matches(other: Snapshot): Boolean = lastModified == other.lastModified && length == other.length

        companion object {
            fun of(file: File): Snapshot = Snapshot(file.lastModified(), file.length())
        }
    }

    private data class Entry(val snapshot: Snapshot, val usages: Map<String, PtxasResourceUsage.KernelUsage>)

    /** One measurement belongs to exactly one source *and* one architecture. */
    private data class Key(val source: String, val arch: String)

    /** Access-ordered so re-reading a file keeps it hot while eviction drops the coldest entry. */
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)

    @Synchronized
    fun store(
        sourcePath: String,
        arch: String?,
        snapshot: Snapshot,
        usages: Collection<PtxasResourceUsage.KernelUsage>
    ) {
        if (usages.isEmpty()) return
        val key = Key(canonicalKey(sourcePath), archKey(arch))
        entries[key] = Entry(snapshot, usages.associateBy { it.kernelName })
        trim()
    }

    /**
     * Usage of one source file on [arch], or an empty map when that (file, arch) pair is unknown
     * or the file changed. A capture for a different architecture is never returned.
     */
    @Synchronized
    fun lookup(sourcePath: String, arch: String?, snapshot: Snapshot): Map<String, PtxasResourceUsage.KernelUsage> {
        val key = Key(canonicalKey(sourcePath), archKey(arch))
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
        while (entries.size > maxEntries) {
            val iterator = entries.keys.iterator()
            if (!iterator.hasNext()) return
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        /** Enough for a normal CUDA translation unit set without ever growing unbounded. */
        const val DEFAULT_MAX_ENTRIES = 32

        /** Bucket for a blank or missing `-arch`; deliberately distinct from every real one. */
        const val UNKNOWN_ARCH = "<unknown>"

        /** Absolute, symlink-resolved path when possible; capture and lookup must agree. */
        fun canonicalKey(path: String): String {
            val file = File(path)
            return runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        }

        /**
         * Architecture identity used in the cache key. Recognized `-arch` spellings collapse to
         * the compute capability (`sm_86`, `compute_86a`, `8.6` -> `8.6`), so store and lookup
         * agree regardless of how each caller phrased it. Blank values get [UNKNOWN_ARCH];
         * unrecognized non-blank values are kept (lowercased) in their own bucket.
         */
        fun archKey(arch: String?): String {
            val raw = arch?.trim().orEmpty()
            if (raw.isEmpty()) return UNKNOWN_ARCH
            return OccupancyCalculator.computeCapabilityOf(raw) ?: raw.lowercase()
        }
    }
}
