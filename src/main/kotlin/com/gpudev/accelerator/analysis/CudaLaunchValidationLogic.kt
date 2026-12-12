/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

/**
 * Pure decision logic behind the launch-configuration inspections. PSI-free so it unit-tests
 * without a platform fixture; the inspection classes only map findings to `ProblemsHolder`.
 *
 * Nothing is reported unless the value is constant-evaluable by [CudaLaunchFacts], so a launch
 * with `<<<grid, threads>>>` where `threads` is a runtime variable stays silent.
 */
object CudaLaunchValidationLogic {

    enum class Severity { WARNING, WEAK_WARNING }

    data class Finding(
        val startOffset: Int,
        val endOffset: Int,
        val message: String,
        val severity: Severity
    )

    /** Static shared memory per block above this is impossible without dynamic shared memory. */
    const val STATIC_SHARED_MEMORY_LIMIT_BYTES = 48L * 1024

    /**
     * Block-size findings:
     *  - 0 threads (launches nothing),
     *  - more threads than the device allows per block,
     *  - a block size that is not a multiple of the warp size (partially idle last warp).
     */
    @Suppress("LoopWithTooManyJumpStatements")
    fun blockSizeFindings(
        parsed: CudaLaunchFacts.Parsed,
        device: OccupancyCalculator.DeviceSpec,
        archLabel: String?
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (launch in parsed.launches) {
            val threads = launch.blockThreads ?: continue
            val range = launch.blockExprRange ?: continue
            val message = when {
                threads == 0 -> "Block size 0 launches no threads"
                threads > device.maxThreadsPerBlock ->
                    "$threads threads/block exceeds ${archTarget(archLabel)} limit (${device.maxThreadsPerBlock})"
                threads % device.warpSize != 0 ->
                    "Block size $threads is not a multiple of the warp size (${device.warpSize})"
                else -> null
            } ?: continue
            findings.add(
                Finding(
                    startOffset = range.first,
                    endOffset = range.last + 1,
                    message = message,
                    severity = if (threads == 0 || threads > device.maxThreadsPerBlock) {
                        Severity.WARNING
                    } else {
                        Severity.WEAK_WARNING
                    }
                )
            )
        }
        return findings
    }

    /**
     * Shared memory per block above the architecture limit.
     *
     * When [usages] (measured by `ptxas`) knows the kernel, its static footprint is authoritative
     * and the constant dynamic launch argument is added for the per-block device check, so a value
     * the compiler actually allocated wins over the declaration-level estimate. Otherwise the
     * static `__shared__` declarations are checked exactly as before.
     */
    @Suppress("LoopWithTooManyJumpStatements")
    fun sharedMemoryFindings(
        parsed: CudaLaunchFacts.Parsed,
        device: OccupancyCalculator.DeviceSpec,
        archLabel: String?,
        usages: Map<String, PtxasResourceUsage.KernelUsage> = emptyMap()
    ): List<Finding> {
        val limit = minOf(STATIC_SHARED_MEMORY_LIMIT_BYTES, device.maxSharedMemPerBlockBytes.toLong())
        val findings = mutableListOf<Finding>()
        for (kernel in parsed.kernels) {
            val measured = usages[kernel.name]
            if (measured != null) {
                findings.addAll(measuredSharedMemoryFindings(parsed, kernel, measured, device, archLabel))
                continue
            }
            val usage = parsed.sharedMemory(kernel)
            if (!usage.complete || usage.bytes == 0L) continue
            val offset = usage.firstDeclarationOffset ?: continue
            if (usage.bytes <= limit) continue
            findings.add(
                Finding(
                    startOffset = offset,
                    endOffset = offset + "__shared__".length,
                    message = "Kernel '${kernel.name}' declares ${usage.bytes} B of static shared memory, " +
                        "over the ${limitName(limit)}${archSuffix(archLabel)}",
                    severity = Severity.WARNING
                )
            )
        }
        return findings
    }

    /**
     * Findings against a kernel's own `__launch_bounds__`:
     *  - a launch whose block is larger than the declared `maxThreadsPerBlock` would be rejected
     *    at launch time (WARNING), at the block-dimension expression;
     *  - with a `ptxas` capture, a register count above the budget implied by
     *    `__launch_bounds__(maxThreadsPerBlock, minBlocksPerSm)` means the declared blocks per SM
     *    cannot fit (WEAK_WARNING), at the declaration.
     *
     * Silent whenever the launch dimensions, the bounds, or the register count are not known;
     * no number is inferred. A declaration so large that the implied budget is below one
     * register (`maxThreads * minBlocks > registersPerSm`) is not reported here — the budget
     * formula has no meaningful per-thread value at that point.
     */
    fun launchBoundsFindings(
        parsed: CudaLaunchFacts.Parsed,
        device: OccupancyCalculator.DeviceSpec,
        archLabel: String?,
        usages: Map<String, PtxasResourceUsage.KernelUsage> = emptyMap()
    ): List<Finding> = launchSizeFindings(parsed) + registerBudgetFindings(parsed, device, archLabel, usages)

    @Suppress("LoopWithTooManyJumpStatements")
    private fun launchSizeFindings(parsed: CudaLaunchFacts.Parsed): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (launch in parsed.launches) {
            val threads = launch.blockThreads ?: continue
            val range = launch.blockExprRange ?: continue
            val kernelName = launch.kernelName ?: continue
            val bounds = parsed.launchBounds(kernelName) ?: continue
            if (threads <= bounds.maxThreadsPerBlock) continue
            findings.add(
                Finding(
                    startOffset = range.first,
                    endOffset = range.last + 1,
                    message = "$threads threads/block exceeds __launch_bounds__(" +
                        "${bounds.maxThreadsPerBlock}) of kernel '$kernelName'; the launch would fail",
                    severity = Severity.WARNING
                )
            )
        }
        return findings
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun registerBudgetFindings(
        parsed: CudaLaunchFacts.Parsed,
        device: OccupancyCalculator.DeviceSpec,
        archLabel: String?,
        usages: Map<String, PtxasResourceUsage.KernelUsage>
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (kernel in parsed.kernels) {
            val bounds = parsed.launchBounds(kernel.name) ?: continue
            val minBlocks = bounds.minBlocksPerSm ?: continue
            val registers = usages[kernel.name]?.registersPerThread?.takeIf { it > 0 } ?: continue
            val budget = device.registersPerSm / (bounds.maxThreadsPerBlock * minBlocks)
            if (budget !in 1 until registers) continue
            findings.add(
                Finding(
                    startOffset = bounds.range.first,
                    endOffset = bounds.range.last + 1,
                    message = "Kernel '${kernel.name}' uses $registers regs/thread (ptxas), over the " +
                        "$budget implied by __launch_bounds__(${bounds.maxThreadsPerBlock}, $minBlocks) " +
                        "(${device.registersPerSm} regs/SM${archSuffix(archLabel)})",
                    severity = Severity.WEAK_WARNING
                )
            )
        }
        return findings
    }

    private fun measuredSharedMemoryFindings(
        parsed: CudaLaunchFacts.Parsed,
        kernel: CudaLaunchFacts.Kernel,
        measured: PtxasResourceUsage.KernelUsage,
        device: OccupancyCalculator.DeviceSpec,
        archLabel: String?
    ): List<Finding> {
        val limit = minOf(STATIC_SHARED_MEMORY_LIMIT_BYTES, device.maxSharedMemPerBlockBytes.toLong())
        val staticBytes = measured.staticSharedBytes
        if (staticBytes > limit) {
            val declaration = parsed.sharedMemory(kernel).firstDeclarationOffset
            val start = declaration ?: kernel.signatureStart
            val end = start + if (declaration != null) "__shared__".length else "__global__".length
            return listOf(
                Finding(
                    startOffset = start,
                    endOffset = end,
                    message = "Kernel '${kernel.name}' uses $staticBytes B of static shared memory (ptxas), " +
                        "over the ${limitName(limit)}${archSuffix(archLabel)}",
                    severity = Severity.WARNING
                )
            )
        }
        val dynamic = dynamicSharedBytes(parsed, kernel.name) ?: return emptyList()
        val total = staticBytes + dynamic
        if (total <= device.maxSharedMemPerBlockBytes) return emptyList()
        return listOf(
            Finding(
                startOffset = kernel.signatureStart,
                endOffset = kernel.signatureStart + "__global__".length,
                message = "Kernel '${kernel.name}' uses $total B of shared memory per block " +
                    "(ptxas static + launch dynamic), over the ${archTarget(archLabel)} limit " +
                    "(${device.maxSharedMemPerBlockBytes} B)",
                severity = Severity.WARNING
            )
        )
    }

    /** Largest constant dynamic launch argument of [kernelName]; `null` when one is unknown. */
    private fun dynamicSharedBytes(parsed: CudaLaunchFacts.Parsed, kernelName: String): Long? {
        var largest = 0L
        for (launch in parsed.launches) {
            if (launch.kernelName != kernelName || !launch.hasDynamicArgument) continue
            val bytes = launch.dynamicSharedBytes ?: return null
            if (bytes < 0) return null
            if (bytes > largest) largest = bytes
        }
        return largest
    }

    private fun limitName(limit: Long): String = if (limit < STATIC_SHARED_MEMORY_LIMIT_BYTES) {
        "$limit B per-block device limit"
    } else {
        "48 KiB static shared-memory limit"
    }

    private fun archSuffix(archLabel: String?): String =
        archLabel?.takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""

    private fun archTarget(archLabel: String?): String =
        archLabel?.takeIf { it.isNotBlank() } ?: "the device"
}
