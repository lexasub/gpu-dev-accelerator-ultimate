/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * Project-level cache of real register/shared-memory usage measured by `ptxas`.
 *
 * Producers (`CompileCudaAction` after an `nvcc -Xptxas=-v` compile) store the parsed facts with
 * the source snapshot and `-arch` they were built from; consumers (occupancy inlay, shared-memory
 * and launch-bounds inspections) look them up with the current snapshot and the active profile's
 * arch. A capture for `sm_86` is never returned for a lookup targeting `sm_120`. Nothing here
 * executes a tool — the cache only holds output that already exists, so the inlay stays a cheap
 * EDT operation.
 */
@Service(Service.Level.PROJECT)
class PtxasUsageCache {

    private val store = PtxasUsageStore()

    fun store(
        sourcePath: String,
        arch: String?,
        snapshot: PtxasUsageStore.Snapshot,
        usages: Collection<PtxasResourceUsage.KernelUsage>
    ) {
        store.store(sourcePath, arch, snapshot, usages)
    }

    fun lookup(
        sourcePath: String,
        arch: String?,
        snapshot: PtxasUsageStore.Snapshot
    ): Map<String, PtxasResourceUsage.KernelUsage> = store.lookup(sourcePath, arch, snapshot)

    fun clear() {
        store.clear()
    }

    fun size(): Int = store.size()

    companion object {
        fun getInstance(project: Project): PtxasUsageCache = project.getService(PtxasUsageCache::class.java)

        /**
         * Current-file lookup for editor/inspection consumers, for the architecture of the active
         * toolchain profile. Missing or non-physical files and any cache failure degrade to
         * "nothing measured", never to a failed inspection. A blank `-arch` only matches captures
         * that were made with a blank `-arch`; it never acts as a wildcard.
         */
        fun lookupFor(
            project: Project,
            file: VirtualFile,
            arch: String?
        ): Map<String, PtxasResourceUsage.KernelUsage> =
            runCatching {
                getInstance(project).lookup(
                    file.path,
                    arch,
                    PtxasUsageStore.Snapshot(file.timeStamp, file.length)
                )
            }.getOrDefault(emptyMap())
    }
}
