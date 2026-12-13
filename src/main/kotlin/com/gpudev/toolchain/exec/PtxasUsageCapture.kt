/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.gpu.analysis.PtxasResourceUsage
import com.gpudev.gpu.analysis.PtxasUsageCache
import com.gpudev.gpu.analysis.PtxasUsageStore
import com.intellij.openapi.project.Project
import java.io.File
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.hostkit.remote.ToolStepOutput

/**
 * Collects `ptxas` resource-usage facts from whichever command of an invocation printed them.
 *
 * `nvcc -cubin -Xptxas=-v` prints the report and then the SASS flow runs `nvdisasm`, so the
 * report is not in the invocation's last-step output. [ToolResult.steps] keeps it: every
 * successful command whose argv asked `ptxas` for a report is parsed, and the facts are stored
 * under the source file *and* the architecture that produced them (the key is
 * [PtxasUsageStore]'s, never a second scheme).
 *
 * Steps that failed contribute nothing: a report printed by a command that then failed is not a
 * successful measurement. A result built by hand (no [ToolResult.steps]) falls back to parsing
 * its combined output while it succeeded, so single-command call sites keep their behaviour.
 */
internal object PtxasUsageCapture {

    /** True when [step]'s argv could have made `ptxas` print a resource-usage report. */
    fun carriesPtxasReport(step: ToolStepOutput): Boolean {
        val command = step.command
        if (command.isEmpty()) return false
        if (command.any { it.startsWith(PTXAS_OPTIONS) || it == RESOURCE_USAGE }) return true
        val program = command.first().substringAfterLast('/').substringAfterLast('\\')
        return program.contains(NVCC) && command.any { it == CUBIN }
    }

    /**
     * Facts from every successful `ptxas`-report step, keyed by demangled kernel name. Later
     * steps win when the same kernel is reported twice; the output order is the order the
     * kernels were first reported, so printing stays stable.
     */
    fun usages(result: ToolResult): List<PtxasResourceUsage.KernelUsage> {
        if (result.steps.isEmpty()) {
            return if (result.success) PtxasResourceUsage.parse(result.combined) else emptyList()
        }
        val byKernel = LinkedHashMap<String, PtxasResourceUsage.KernelUsage>()
        result.steps
            .filter { it.success && carriesPtxasReport(it) }
            .forEach { step ->
                PtxasResourceUsage.parse(step.combined).forEach { usage -> byKernel[usage.kernelName] = usage }
            }
        return byKernel.values.toList()
    }

    /** Stores [result]'s facts for [sourcePath] on [arch]; returns exactly what was stored. */
    fun record(
        cache: PtxasUsageCache,
        sourcePath: String,
        arch: String?,
        snapshot: PtxasUsageStore.Snapshot,
        result: ToolResult
    ): List<PtxasResourceUsage.KernelUsage> {
        val usages = usages(result)
        if (usages.isEmpty()) return emptyList()
        cache.store(sourcePath, arch, snapshot, usages)
        return usages
    }

    /** [record] for the project cache, using the source file's current snapshot. */
    fun record(
        project: Project,
        sourcePath: String,
        arch: String?,
        result: ToolResult
    ): List<PtxasResourceUsage.KernelUsage> = record(
        PtxasUsageCache.getInstance(project),
        sourcePath,
        arch,
        PtxasUsageStore.Snapshot.of(File(sourcePath)),
        result
    )

    private const val PTXAS_OPTIONS = "-Xptxas"
    private const val RESOURCE_USAGE = "--resource-usage"
    private const val NVCC = "nvcc"
    private const val CUBIN = "-cubin"
}
