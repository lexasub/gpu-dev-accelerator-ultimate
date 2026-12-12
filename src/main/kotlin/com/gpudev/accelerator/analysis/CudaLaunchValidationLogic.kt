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
     * Static `__shared__` allocations per `__global__` kernel above the per-block limit. The hard
     * ceiling is 48 KiB of *static* shared memory on every current architecture; a lower
     * per-block device limit (if a preset ever has one) wins.
     */
    @Suppress("LoopWithTooManyJumpStatements")
    fun sharedMemoryFindings(
        parsed: CudaLaunchFacts.Parsed,
        device: OccupancyCalculator.DeviceSpec,
        archLabel: String?
    ): List<Finding> {
        val limit = minOf(STATIC_SHARED_MEMORY_LIMIT_BYTES, device.maxSharedMemPerBlockBytes.toLong())
        val findings = mutableListOf<Finding>()
        for (kernel in parsed.kernels) {
            val usage = parsed.sharedMemory(kernel)
            if (!usage.complete || usage.bytes == 0L) continue
            val offset = usage.firstDeclarationOffset ?: continue
            if (usage.bytes <= limit) continue
            val limitText = if (limit < STATIC_SHARED_MEMORY_LIMIT_BYTES) {
                "${limit} B per-block device limit"
            } else {
                "48 KiB static shared-memory limit"
            }
            val suffix = archLabel?.takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""
            findings.add(
                Finding(
                    startOffset = offset,
                    endOffset = offset + "__shared__".length,
                    message = "Kernel '${kernel.name}' declares ${usage.bytes} B of static shared memory, " +
                        "over the $limitText$suffix",
                    severity = Severity.WARNING
                )
            )
        }
        return findings
    }

    private fun archTarget(archLabel: String?): String =
        archLabel?.takeIf { it.isNotBlank() } ?: "the device"
}
